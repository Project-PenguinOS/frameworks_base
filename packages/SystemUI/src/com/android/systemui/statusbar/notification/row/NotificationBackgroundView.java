/*
 * Copyright (C) 2014 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License
 */

package com.android.systemui.statusbar.notification.row;

import static com.android.systemui.Flags.lockscreenBlurForNotifications;
import static com.android.systemui.Flags.notificationRowTransparency;
import static com.android.systemui.util.ColorUtilKt.hexColorString;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.UiThread;
import androidx.annotation.VisibleForTesting;

import com.android.internal.graphics.drawable.BackgroundBlurDrawable;
import com.android.internal.util.ContrastColorUtil;
import com.android.systemui.penguin.LockscreenStack;
import com.android.systemui.Dumpable;
import com.android.systemui.common.shared.colors.SurfaceEffectColors;
import com.android.systemui.penguin.BackdropBlur;
import com.android.systemui.penguin.CosFeature;
import com.android.systemui.penguin.CosFeatures;
import com.android.systemui.qs.shared.style.LiquidGlass;
import com.android.systemui.qs.shared.style.LiquidGlassTune;
import com.android.systemui.res.R;
import com.android.systemui.statusbar.notification.shared.NotificationAddXOnHoverToDismiss;
import com.android.systemui.util.Assert;
import com.android.systemui.util.DrawableDumpKt;

import java.io.PrintWriter;
import java.util.Arrays;

/**
 * A view that can be used for both the dimmed and normal background of an notification.
 */
public class NotificationBackgroundView extends View implements Dumpable,
        ExpandableNotificationRow.DismissButtonTargetVisibilityListener {

    private final boolean mDontModifyCorners;
    private Drawable mBackground;
    private int mClipTopAmount;
    private int mTopOverlap;
    private int mBottomOverlap;
    private int mClipBottomAmount;
    private int mTintColor;
    @Nullable private Integer mRippleColor;
    private final float[] mCornerRadii = new float[8];
    private final float[] mFocusOverlayCornerRadii = new float[8];
    private float mFocusOverlayStroke = 0;
    private boolean mBottomIsRounded;
    private boolean mBottomAmountClips = true;
    private int mActualHeight = -1;
    private int mActualWidth = -1;
    private boolean mExpandAnimationRunning;
    private int mExpandAnimationWidth = -1;
    private int mExpandAnimationHeight = -1;
    private int mDrawableAlpha = 255;
    private final ColorStateList mLightColoredStatefulColors;
    private final ColorStateList mDarkColoredStatefulColors;
    private int mNormalColor;
    private final int convexR = 9;
    private final int concaveR = 22;
    private BackgroundBlurDrawable mBackgroundBlurDrawable;
    // When true, the blur region is forced to alpha 0 (dropped from the aggregator) but kept around.
    private boolean mBlurRegionSuppressed;
    private float mBlurRegionFade = 1f;
    private float mBlurViewAlpha = 1f;
    private float mGlassAppearAlpha = 1f;
    private boolean mBlurAttached;
    // The part of the card inside the stack's clip. A window blur region ignores the clips of the
    // views around it, so without this the frost shows past the stack's edges as it scrolls.
    private int mBlurClipTop = Integer.MIN_VALUE;
    private int mBlurClipBottom = Integer.MAX_VALUE;
    private boolean mBlurCutTop;
    private boolean mBlurCutBottom;
    /** Re-tints the card when the media artwork or the ambient display hides its window blur. */
    private final Runnable mArtListener = () -> {
        // The ambient display drops the window blur, so the radius follows the doze state.
        updateCosMaterial();
        // A background not set up yet takes the art state when it is.
        if (mBackground != null) setTint(mTintColor != 0 ? mTintColor : mNormalColor);
    };
    @VisibleForTesting
    protected View.OnAttachStateChangeListener mOnAttachStateChangeListener;

    // True only if the dismiss button is visible.
    private boolean mDrawDismissButtonCutout = false;
    private boolean mOnKeyguard = true;

    public NotificationBackgroundView(Context context, AttributeSet attrs) {
        super(context, attrs);
        mDontModifyCorners = getResources().getBoolean(R.bool.config_clipNotificationsToOutline);
        mLightColoredStatefulColors = getResources().getColorStateList(
                R.color.notification_state_color_light);
        mDarkColoredStatefulColors = getResources().getColorStateList(
                R.color.notification_state_color_dark);
        if (notificationRowTransparency()) {
            mNormalColor = SurfaceEffectColors.surfaceEffect1(getContext());
        } else  {
            mNormalColor = mContext.getColor(
                    com.android.internal.R.color.materialColorSurfaceContainerHigh);
        }
        mFocusOverlayStroke = getResources().getDimension(R.dimen.notification_focus_stroke_width);
    }

    @Override
    public void onTargetVisibilityChanged(boolean targetVisible) {
        if (NotificationAddXOnHoverToDismiss.isUnexpectedlyInLegacyMode()) {
            return;
        }

        if (mDrawDismissButtonCutout != targetVisible) {
            mDrawDismissButtonCutout = targetVisible;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float clipTop = Math.max(mClipTopAmount, mTopOverlap);
        int clipBottomAmount = Math.max(mClipBottomAmount, mBottomOverlap);
        if (clipTop + clipBottomAmount < getActualHeight() || mExpandAnimationRunning) {
            canvas.save();
            if (!mExpandAnimationRunning) {
                canvas.clipRect(0, clipTop, getWidth(),
                        getActualHeight() - clipBottomAmount);
            }

            if (!NotificationAddXOnHoverToDismiss.isEnabled()) {
                if (mBackgroundBlurDrawable != null) {
                    draw(canvas, mBackgroundBlurDrawable);
                } else {
                    draw(canvas, mBackground);
                }
                canvas.restore();
                return;
            }

            Rect backgroundBounds = null;
            if (mBackground != null || mBackgroundBlurDrawable != null
                    || mDrawDismissButtonCutout) {
                backgroundBounds = calculateBackgroundBounds();
            }

            if (mDrawDismissButtonCutout) {
                canvas.clipPath(calculateDismissButtonCutoutPath(backgroundBounds));
            }
            if (mBackgroundBlurDrawable != null) {
                drawBlur(canvas, backgroundBounds);
            } else if (mBackground != null) {
                mBackground.setBounds(backgroundBounds);
                mBackground.draw(canvas);
            }
            drawGlassRim(canvas, backgroundBounds);

            canvas.restore();
        }
    }

    private Path calculateDismissButtonCutoutPath(Rect backgroundBounds) {
        // TODO(b/365585705): Adapt to RTL after the UX design is finalized.

        NotificationAddXOnHoverToDismiss.isUnexpectedlyInLegacyMode();

        Path path = new Path();

        final int left = backgroundBounds.left;
        final int right = backgroundBounds.right;
        final int top = backgroundBounds.top;
        final int bottom = backgroundBounds.bottom;

        // Generate the path clockwise from the left-top corner.
        path.moveTo(left, top);
        path.lineTo(right - 2 * convexR - concaveR, top);
        path.quadTo(right - convexR - concaveR, top, right - convexR - concaveR,
                top + convexR);
        path.quadTo(right - convexR - concaveR, top + convexR + concaveR, right - convexR,
                top + convexR + concaveR);
        path.quadTo(right, top + convexR + concaveR, right, top + 2 * convexR + concaveR);
        path.lineTo(right, bottom);
        path.lineTo(left, bottom);
        path.lineTo(left, top);

        return path;
    }

    private Rect calculateBackgroundBounds() {
        NotificationAddXOnHoverToDismiss.isUnexpectedlyInLegacyMode();

        int top = 0;
        int bottom = getActualHeight();
        if (mBottomIsRounded
                && mBottomAmountClips
                && !mExpandAnimationRunning) {
            bottom -= Math.max(mClipBottomAmount, mBottomOverlap);
        }
        final boolean alignedToRight = isAlignedToRight();
        final int width = getWidth();
        final int actualWidth = getActualWidth();

        int left = alignedToRight ? width - actualWidth : 0;
        int right = alignedToRight ? width : actualWidth;

        if (mExpandAnimationRunning) {
            // Horizontally center this background view inside of the container
            left = (int) ((width - actualWidth) / 2.0f);
            right = (int) (left + actualWidth);
        }

        return new Rect(left, top, right, bottom);
    }

    /**
     * @return Whether the background view should be right-aligned. This only matters if the
     * actualWidth is different than the full (measured) width. In other words, this is used to
     * define the short-shelf alignment.
     */
    protected boolean isAlignedToRight() {
        return isLayoutRtl();
    }

    private void draw(Canvas canvas, Drawable drawable) {
        NotificationAddXOnHoverToDismiss.assertInLegacyMode();

        if (drawable != null) {
            int top = 0;
            int bottom = getActualHeight();
            if (mBottomIsRounded
                    && mBottomAmountClips
                    && !mExpandAnimationRunning) {
                bottom -= Math.max(mClipBottomAmount, mBottomOverlap);
            }

            final boolean alignedToRight = isAlignedToRight();
            final int width = getWidth();
            final int actualWidth = getActualWidth();

            int left = alignedToRight ? width - actualWidth : 0;
            int right = alignedToRight ? width : actualWidth;

            if (mExpandAnimationRunning) {
                // Horizontally center this background view inside of the container
                left = (int) ((width - actualWidth) / 2.0f);
                right = (int) (left + actualWidth);
            }
            mDrawBounds.set(left, top, right, bottom);
            if (drawable == mBackgroundBlurDrawable) {
                drawBlur(canvas, mDrawBounds);
            } else {
                drawable.setBounds(mDrawBounds);
                drawable.draw(canvas);
            }
            drawGlassRim(canvas, mDrawBounds);
        }
    }

    /** Draws the blur drawable, its region cut to {@link #setBlurClip}. */
    private void drawBlur(Canvas canvas, Rect bounds) {
        // Set once: flipping bounds every frame re-sends the blur region.
        // The region ignores the view's clip, which the appear animation grows with the card.
        final Rect appearClip = getClipBounds();
        final int fullTop = appearClip == null
                ? bounds.top : Math.max(bounds.top, appearClip.top);
        final int fullBottom = appearClip == null
                ? bounds.bottom : Math.min(bounds.bottom, appearClip.bottom);
        final int top = Math.max(fullTop, mBlurClipTop);
        final int bottom = Math.max(top, Math.min(fullBottom, mBlurClipBottom));
        // Also for unchanged bounds: it rebuilds an outline that was dropped while hidden.
        mBackgroundBlurDrawable.setBounds(bounds.left, top, bounds.right, bottom);
        final boolean cutTop = top > fullTop;
        final boolean cutBottom = bottom < fullBottom;
        if (cutTop != mBlurCutTop || cutBottom != mBlurCutBottom) {
            mBlurCutTop = cutTop;
            mBlurCutBottom = cutBottom;
            updateBlurRadii();
        }
        mBackgroundBlurDrawable.draw(canvas);
    }

    @Override
    public void setClipBounds(Rect clipBounds) {
        super.setClipBounds(clipBounds);
        // A new clip alone does not redraw the view, and drawBlur() cuts the region to it.
        if (mBackgroundBlurDrawable != null) {
            invalidate();
        }
    }

    /** Sets the part of this card the stack shows; the blur region is cut to it. */
    public void setBlurClip(int top, int bottom) {
        if (mBlurClipTop == top && mBlurClipBottom == bottom) {
            return;
        }
        mBlurClipTop = top;
        mBlurClipBottom = bottom;
        if (mBackgroundBlurDrawable != null) {
            invalidate();
        }
    }

    private int mBlurDepth;

    /** How far behind the other cards this one is: the glass of the cards in front covers it. */
    public void setBlurDepth(int depth) {
        mBlurDepth = depth;
        if (mBackgroundBlurDrawable != null) {
            com.android.systemui.penguin.BlurDepth.set(mBackgroundBlurDrawable, depth);
        }
    }

    private void updateBlurRadii() {
        if (mBackgroundBlurDrawable == null || mDontModifyCorners) {
            return;
        }
        // Cut at the top by the stack, whose clip is rounded where it meets a card.
        final float top = mCornerRadii[0];
        final float bottom = mBlurCutBottom ? 0f : mCornerRadii[4];
        mBackgroundBlurDrawable.setCornerRadius(top, top, top, top, bottom, bottom, bottom, bottom);
    }

    private final RectF mGlassBounds = new RectF();
    private final Rect mDrawBounds = new Rect();

    private void drawGlassRim(Canvas canvas, Rect bounds) {
        if (bounds == null || !LiquidGlass.isEnabled(getContext())
                || (mCosMaterial != 0 && mBackgroundBlurDrawable != null && !artCoversBlur())) {
            return;
        }
        mGlassBounds.set(bounds);
        LiquidGlass.drawRim(canvas, mGlassBounds, mCornerRadii,
                getResources().getDisplayMetrics().density);
    }

    @Override
    protected boolean verifyDrawable(Drawable who) {
        return super.verifyDrawable(who) || who == mBackground;
    }

    @Override
    protected void drawableStateChanged() {
        setState(getDrawableState());
    }

    @Override
    public void drawableHotspotChanged(float x, float y) {
        if (mBackground != null) {
            mBackground.setHotspot(x, y);
        }
    }

    /**
     * Update the view on whether the device is currently on the keyguard.
     */
    public void setOnKeyguard(boolean onKeyguard) {
        if (onKeyguard == mOnKeyguard) {
            return;
        }

        // TODO: (b/445495701) - Determine why this value is opposite of expected, then use in #draw
        // to restrict the blurred background to the keyguard only.
        mOnKeyguard = onKeyguard;
    }

    /**
     * Stateful colors are colors that will overlay on the notification original color when one of
     * hover states, pressed states or other similar states is activated.
     */
    private void setStatefulColors() {
        Drawable statefulLayer = getStatefulBackgroundLayer();
        if (statefulLayer == null) {
            return;
        }
        if (mTintColor != mNormalColor) {
            ColorStateList newColor = ContrastColorUtil.isColorDark(mTintColor)
                    ? mDarkColoredStatefulColors : mLightColoredStatefulColors;
            ((GradientDrawable) statefulLayer.mutate()).setColor(newColor);
        }
    }

    /**
     * Sets a background drawable. As we need to change our bounds independently of layout, we need
     * the notion of a background independently of the regular View background..
     */
    public void setCustomBackground(Drawable background) {
        if (mBackground != null) {
            mBackground.setCallback(null);
            unscheduleDrawable(mBackground);
        }
        mBackground = background;
        mRippleColor = null;
        mBackground.mutate();
        if (mBackground != null) {
            mBackground.setCallback(this);
            setTint(mTintColor);
        }
        if (mBackground instanceof RippleDrawable) {
            ((RippleDrawable) mBackground).setForceSoftware(true);
        }
        updateBackgroundRadii();
        invalidate();
    }

    public void setCustomBackground(int drawableResId) {
        final Drawable d = mContext.getDrawable(drawableResId);
        setCustomBackground(d);
    }

    /**
     * Update whether this view should allow a blurred background or not.
     *
     * @param enabled - If true, queues creation of a {BackgroundBlurDrawable}. If false, removes
     *     any reference to a blurred drawable.
     */
    @UiThread
    public void setBlurBackgroundEnabled(boolean enabled) {
        if (!lockscreenBlurForNotifications()) {
            return;
        }
        Assert.isMainThread();

        if (enabled && mBackgroundBlurDrawable == null) {
            if (mOnAttachStateChangeListener != null) {
                removeOnAttachStateChangeListener(mOnAttachStateChangeListener);
            }
            mOnAttachStateChangeListener =
                    new OnAttachStateChangeListener() {
                        @Override
                        public void onViewAttachedToWindow(View view) {
                            if (mBackgroundBlurDrawable == null) {
                                mBackgroundBlurDrawable =
                                        view.getViewRootImpl().createBackgroundBlurDrawable();
                                mBackgroundBlurDrawable.setBlurRadius(
                                        getResources().getDimensionPixelSize(
                                                R.dimen.notification_background_blur_radius));
                                mBackgroundBlurDrawable.setXfermode(null);
                                mBackgroundBlurDrawable.setCallback(
                                        NotificationBackgroundView.this);
                                updateCosMaterial();
                                setTint(mTintColor != 0 ? mTintColor : mNormalColor);
                                mBackgroundBlurDrawable.setAlpha(blurRegionAlpha());

                                updateBackgroundRadii();
                                invalidate();
                            }
                            NotificationBackgroundView.this.removeOnAttachStateChangeListener(this);
                            mOnAttachStateChangeListener = null;
                        }

                        @Override
                        public void onViewDetachedFromWindow(View view) {}
                    };
            addOnAttachStateChangeListener(mOnAttachStateChangeListener);

            if (isAttachedToWindow()) {
                mOnAttachStateChangeListener.onViewAttachedToWindow(this);
            }
        } else if (!enabled) {
            if (mOnAttachStateChangeListener != null) {
                removeOnAttachStateChangeListener(mOnAttachStateChangeListener);
                mOnAttachStateChangeListener = null;
            }
            if (mBackgroundBlurDrawable != null) {
                mBackgroundBlurDrawable.setCallback(null);
                // Only an invisible drawable leaves the window's list of blur regions.
                mBackgroundBlurDrawable.setAlpha(0);
            }
            mBackgroundBlurDrawable = null;
            mCosMaterial = 0;
            if (mBackground != null) {
                setTint(mTintColor != 0 ? mTintColor : mNormalColor);
            }
            invalidate();
        }
    }

    public Drawable getBaseBackgroundLayer() {
        return ((LayerDrawable) mBackground).getDrawable(0);
    }

    private Drawable getStatefulBackgroundLayer() {
        return ((LayerDrawable) mBackground).getDrawable(1);
    }

    private int surfaceFor(int tintColor) {
        if (tintColor != mNormalColor || !LiquidGlass.isEnabled(getContext())) return tintColor;
        // A heads-up over an app gets a dark frost so its white text stays readable.
        final float clearFrost = LiquidGlass.clearGlassFrost(getContext());
        if (clearFrost >= 0f) {
            return mHeadsUpGlass ? LiquidGlass.clearHeadsUpSurface()
                    : LiquidGlass.clearGlassSurface(clearFrost);
        }
        // Light theme text needs a light frost behind it.
        if (isLightTheme() && !mSmokyCard && !(mHeadsUpGlass && isCosShade())) {
            return LiquidGlassTune.axTinted(COS_LIGHT_CARD_FROST);
        }
        if (mHeadsUpGlass) return LiquidGlass.headsUpSurface();
        return LiquidGlass.viewSurface();
    }

    private boolean isCosShade() {
        return CosFeatures.isOn(getContext(), CosFeature.ShadeLook);
    }

    private boolean isLightTheme() {
        return (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES;
    }

    /** Whether the lock screen media artwork hides the window blur behind this card. */
    private boolean artCoversBlur() {
        return mBackgroundBlurDrawable != null && LockscreenStack.getArtShowing();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        mBlurAttached = true;
        if (mBackgroundBlurDrawable != null) {
            mBackgroundBlurDrawable.setAlpha(blurRegionAlpha());
        }
        BackdropBlur.addListener(mBackdropListener);
        applyGlassRadius();
        LockscreenStack.addArtListener(mArtListener);
    }

    @Override
    protected void onDetachedFromWindow() {
        LockscreenStack.removeArtListener(mArtListener);
        mBlurAttached = false;
        if (mBackgroundBlurDrawable != null) {
            mBackgroundBlurDrawable.setAlpha(0);
        }
        super.onDetachedFromWindow();
        BackdropBlur.removeListener(mBackdropListener);
    }

    private boolean glassOnBlur() {
        return mBackgroundBlurDrawable != null && LiquidGlass.isEnabled(getContext());
    }

    private boolean mHeadsUpGlass;

    private int mCosMaterial;
    private boolean mSmokyCard;

    public void setHeadsUpGlass(boolean headsUp) {
        if (mHeadsUpGlass == headsUp) return;
        mHeadsUpGlass = headsUp;
        updateCosMaterial();
        setTint(mTintColor);
    }

    private void updateCosMaterial() {
        mCosMaterial = 0;
        final float clearFrost = LiquidGlass.clearGlassFrost(getContext());
        mSmokyCard = clearFrost < 0f && LiquidGlass.smokyCards(getContext());
        if (mBackgroundBlurDrawable == null) return;
        if (clearFrost < 0f && CosFeatures.isOn(getContext(), CosFeature.ShadeLook)) {
            final boolean dark = (getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            mCosMaterial = mHeadsUpGlass ? (dark || mSmokyCard ? 9 : 10) : (dark ? 7 : 8);
        }
        mBackgroundBlurDrawable.setMaterial(mCosMaterial);
        final float density = getResources().getDisplayMetrics().density;
        final int radius = mCosMaterial >= 9
                ? Math.round(COS_HEADS_UP_BLUR_DP * density)
                : mCosMaterial != 0 && LiquidGlass.isEnabled(getContext())
                        ? Math.round(COS_CARD_BLUR_DP * density)
                        : getResources().getDimensionPixelSize(
                                R.dimen.notification_background_blur_radius);
        // Liquid Glass lets the user scale the card blur.
        // At 0 the card keeps its region and shows what is behind it clearly.
        final float clearBlur = clearFrost >= 0f && !mHeadsUpGlass ? clearFrost : 1f;
        // On the ambient display a blur region would show the wallpaper behind the black.
        if (LockscreenStack.getDozing()) {
            mGlassRadius = 0;
            applyGlassRadius();
            return;
        }
        mGlassRadius = LiquidGlass.isEnabled(getContext())
                ? Math.max(1, Math.round(radius * clearBlur * LiquidGlass.notifLook(getContext(),
                        mLockscreenGlass ? LiquidGlass.LOCK_BLUR : LiquidGlass.NOTIF_BLUR,
                        100) / 100f))
                : radius;
        applyGlassRadius();
    }

    private int mGlassRadius;
    private final Runnable mBackdropListener = this::applyGlassRadius;

    private void applyGlassRadius() {
        if (mBackgroundBlurDrawable == null) return;
        mBackgroundBlurDrawable.setBlurRadius(
                mGlassRadius > 0 && LiquidGlass.isEnabled(getContext())
                        ? Math.max(mGlassRadius, BackdropBlur.radius())
                        : mGlassRadius);
    }

    private boolean mLockscreenGlass;

    /** Whether the card is on the lock screen, whose blur has its own Liquid Glass slider. */
    public void setLockscreenGlass(boolean lockscreen) {
        if (mLockscreenGlass == lockscreen) return;
        mLockscreenGlass = lockscreen;
        if (mBackgroundBlurDrawable != null) {
            updateCosMaterial();
            invalidate();
        }
    }

    /** Re-reads the Liquid Glass notification blur and material, and the theme's card colour. */
    public void refreshGlassLook() {
        // The view outlives theme changes: the tint and glass checks compare against this colour.
        if (notificationRowTransparency()) {
            mNormalColor = SurfaceEffectColors.surfaceEffect1(getContext());
        } else {
            mNormalColor = mContext.getColor(
                    com.android.internal.R.color.materialColorSurfaceContainerHigh);
        }
        updateCosMaterial();
        if (mTintColor != 0 && mBackground != null) setTint(mTintColor);
    }

    private static final float COS_HEADS_UP_BLUR_DP = 14f;
    /** With Liquid Glass, a heavier frost than the stock card, as iOS blurs notifications. */
    private static final float COS_CARD_BLUR_DP = 36f;
    private static final int COS_LIGHT_CARD_MATERIAL = 8;
    private static final int COS_LIGHT_CARD_FROST = 0xA6F2F2F2;

    public void setTint(int tintColor) {
        Drawable baseLayer = getBaseBackgroundLayer();
        // The COS material is drawn by the window blur: a card that has lost its blur (moved
        // from the lock screen into the shade) needs its own fill again.
        final boolean cos = mCosMaterial != 0 && mBackgroundBlurDrawable != null
                && tintColor == mNormalColor;
        // A light frost keeps light theme text readable on the dark shade glass and on AOD.
        final boolean lightFrost = mCosMaterial == COS_LIGHT_CARD_MATERIAL && !mSmokyCard;
        final boolean frostHere = artCoversBlur() || (cos
                && lightFrost && LockscreenStack.getDozing());
        int surface = frostHere
                ? surfaceFor(tintColor)
                : cos
                        ? (lightFrost ? COS_LIGHT_CARD_FROST : Color.TRANSPARENT)
                        : glassOnBlur() && tintColor == mNormalColor
                                ? Color.TRANSPARENT : surfaceFor(tintColor);
        if (LiquidGlass.isEnabled(getContext()) && tintColor == mNormalColor) {
            surface = LiquidGlass.tintNotification(getContext(), surface);
        }
        // Clear glass has white text in both themes; on the ambient display it sits on black.
        final boolean ambientClear = mBackgroundBlurDrawable != null && tintColor == mNormalColor
                && LockscreenStack.getDozing() && LiquidGlass.clearGlass(getContext());
        if (ambientClear) surface = Color.BLACK;
        if (notificationRowTransparency()) {
            ((GradientDrawable) baseLayer.mutate()).setColor(surface);
        } else {
            baseLayer.mutate().setTintMode(PorterDuff.Mode.SRC_ATOP);
            baseLayer.setTint(surface);
        }
        if (mBackgroundBlurDrawable != null) {
            // Only the blur drawable is drawn while it exists; it carries the frost itself.
            final int blurColor = cos && !frostHere ? surface : surfaceFor(tintColor);
            mBackgroundBlurDrawable.setColor(ambientClear ? Color.BLACK
                    : LiquidGlass.isEnabled(getContext()) && tintColor == mNormalColor
                            && blurColor != surface
                            ? LiquidGlass.tintNotification(getContext(), blurColor)
                            : blurColor);
        }
        mTintColor = tintColor;
        setStatefulColors();
        invalidate();
    }

    public void setActualHeight(int actualHeight) {
        if (mExpandAnimationRunning) {
            return;
        }
        mActualHeight = actualHeight;
        invalidate();
    }

    private int getActualHeight() {
        if (mExpandAnimationRunning && mExpandAnimationHeight > -1) {
            return mExpandAnimationHeight;
        } else if (mActualHeight > -1) {
            return mActualHeight;
        }
        return getHeight();
    }

    public void setActualWidth(int actualWidth) {
        mActualWidth = actualWidth;
    }

    private int getActualWidth() {
        if (mExpandAnimationRunning && mExpandAnimationWidth > -1) {
            return mExpandAnimationWidth;
        } else if (mActualWidth > -1) {
            return mActualWidth;
        }
        return getWidth();
    }

    public void setClipTopAmount(int clipTopAmount) {
        mClipTopAmount = clipTopAmount;
        invalidate();
    }

    /**
     * Sets the overlap on the top of the view with other views. As a result we should clip the
     * background and content such that no overlap is visible anymore.
     * This is related to setClipTopAmount, however it is a separate way to clip which is usually
     * then combined with the clipTopAmount to take the maximum.
     */
    public void setTopOverlap(int topOverlap) {
        mTopOverlap = topOverlap;
        invalidate();
    }

    /**
     * Sets the overlap on the bottom of the view with other views. As a result we should clip the
     * background and content such that no overlap is visible anymore.
     * This is related to setClipBottomAmount, however it is a separate way to clip which is usually
     * then combined with the clipBottomAmount to take the maximum.
     */
    public void setBottomOverlap(int bottomOverlap) {
        mBottomOverlap = bottomOverlap;
        invalidate();
    }

    public void setClipBottomAmount(int clipBottomAmount) {
        mClipBottomAmount = clipBottomAmount;
        invalidate();
    }

    @Override
    public boolean hasOverlappingRendering() {

        // Prevents this view from creating a layer when alpha is animating.
        return false;
    }

    public void setState(int[] drawableState) {
        if (mBackground != null && mBackground.isStateful()) {
            mBackground.setState(drawableState);
        }
    }

    public void setRippleColor(int color) {
        if (mBackground instanceof RippleDrawable) {
            RippleDrawable ripple = (RippleDrawable) mBackground;
            ripple.setColor(ColorStateList.valueOf(color));
            mRippleColor = color;
        } else {
            mRippleColor = null;
        }
    }

    public void setDrawableAlpha(int drawableAlpha) {
        mDrawableAlpha = drawableAlpha;
        if (mExpandAnimationRunning) {
            return;
        }
        mBackground.setAlpha(drawableAlpha);
        if (mBackgroundBlurDrawable != null) {
            mBackgroundBlurDrawable.setAlpha(blurRegionAlpha());
        }
    }

    /** Drops the blur region without tearing down the drawable; blur regions ignore ancestor alpha. */
    public void setBlurRegionSuppressed(boolean suppressed) {
        if (mBlurRegionSuppressed == suppressed) {
            return;
        }
        mBlurRegionSuppressed = suppressed;
        if (mBackgroundBlurDrawable != null) {
            mBackgroundBlurDrawable.setAlpha(blurRegionAlpha());
            invalidate();
        }
    }

    public boolean isBlurRegionSuppressed() {
        return mBlurRegionSuppressed;
    }

    public float getBlurRegionFade() {
        return mBlurRegionFade;
    }

    /** Fades the blur region with the stack, which it cannot inherit. */
    public void setBlurRegionFade(float fade) {
        if (mBlurRegionFade == fade) {
            return;
        }
        mBlurRegionFade = fade;
        if (mBackgroundBlurDrawable != null) {
            mBackgroundBlurDrawable.setAlpha(blurRegionAlpha());
            invalidate();
        }
    }

    /** The card's own alpha, which its blur region does not inherit. */
    public void setBlurViewAlpha(float alpha) {
        if (mBlurViewAlpha == alpha) {
            return;
        }
        mBlurViewAlpha = alpha;
        if (mBackgroundBlurDrawable != null) {
            mBackgroundBlurDrawable.setAlpha(blurRegionAlpha());
            invalidate();
        }
    }

    /** The blur region ignores the clip that shrinks a card as it appears or disappears. */
    public void setGlassAppearAlpha(float alpha) {
        if (mBackgroundBlurDrawable == null) {
            alpha = 1f;
        }
        if (mGlassAppearAlpha == alpha) {
            return;
        }
        mGlassAppearAlpha = alpha;
        // The frost and the rim fade with the view; only the blur region needs its own alpha.
        setAlpha(alpha);
        if (mBackgroundBlurDrawable != null) {
            mBackgroundBlurDrawable.setAlpha(blurRegionAlpha());
        }
        invalidate();
    }

    private int blurRegionAlpha() {
        return mBlurRegionSuppressed || !mBlurAttached
                ? 0 : Math.round(mDrawableAlpha * mBlurRegionFade * mBlurViewAlpha
                        * mGlassAppearAlpha);
    }

    /**
     * Sets the current top and bottom radius for this background.
     */
    public void setRadius(float topRoundness, float bottomRoundness) {
        if (topRoundness == mCornerRadii[0] && bottomRoundness == mCornerRadii[4]) {
            return;
        }
        mBottomIsRounded = bottomRoundness != 0.0f;
        mCornerRadii[0] = topRoundness;
        mCornerRadii[1] = topRoundness;
        mCornerRadii[2] = topRoundness;
        mCornerRadii[3] = topRoundness;
        mCornerRadii[4] = bottomRoundness;
        mCornerRadii[5] = bottomRoundness;
        mCornerRadii[6] = bottomRoundness;
        mCornerRadii[7] = bottomRoundness;
        updateBackgroundRadii();
    }

    public void setBottomAmountClips(boolean clips) {
        if (clips != mBottomAmountClips) {
            mBottomAmountClips = clips;
            invalidate();
        }
    }

    @VisibleForTesting
    protected boolean isBlurEnabled() {
        return mBackgroundBlurDrawable != null;
    }

    private void updateBackgroundRadii() {
        if (mDontModifyCorners) {
            return;
        }
        if (mBackground instanceof LayerDrawable layerDrawable) {
            int numberOfLayers = layerDrawable.getNumberOfLayers();
            for (int i = 0; i < numberOfLayers; i++) {
                GradientDrawable gradientDrawable = (GradientDrawable) layerDrawable.getDrawable(i);
                gradientDrawable.setCornerRadii(mCornerRadii);
            }
            updateFocusOverlayRadii(layerDrawable);
        }
        updateBlurRadii();
    }

    private void updateFocusOverlayRadii(LayerDrawable background) {
        GradientDrawable overlay =
                (GradientDrawable) background.findDrawableByLayerId(
                        R.id.notification_focus_overlay);
        if (overlay == null) {
            return;
        }
        for (int i = 0; i < mCornerRadii.length; i++) {
            // in theory subtracting mFocusOverlayStroke/2 should be enough but notification
            // background is still peeking a bit from below - probably due to antialiasing or
            // overlay uneven scaling. So let's subtract full mFocusOverlayStroke to make sure the
            // radius is a bit smaller and covers background corners fully
            mFocusOverlayCornerRadii[i] = Math.max(0, mCornerRadii[i] - mFocusOverlayStroke);
        }
        overlay.setCornerRadii(mFocusOverlayCornerRadii);
    }

    /** Set the current expand animation size. */
    public void setExpandAnimationSize(int width, int height) {
        mExpandAnimationHeight = height;
        mExpandAnimationWidth = width;
        invalidate();
    }

    public void setExpandAnimationRunning(boolean running) {
        mExpandAnimationRunning = running;
        if (mBackground instanceof LayerDrawable) {
            GradientDrawable gradientDrawable =
                    (GradientDrawable) ((LayerDrawable) mBackground).getDrawable(0);
            // Speed optimization: disable AA if transfer mode is not SRC_OVER. AA is not easy to
            // spot during animation anyways.
            gradientDrawable.setAntiAlias(!running);
        }
        if (!mExpandAnimationRunning) {
            setDrawableAlpha(mDrawableAlpha);
        }
        invalidate();
    }

    /** One line of the card glass state, for the stack dump. */
    public String glassState() {
        return "blur=" + (mBackgroundBlurDrawable != null)
                + " material=" + mCosMaterial
                + " headsUpGlass=" + mHeadsUpGlass
                + " art=" + LockscreenStack.getArtShowing()
                + " suppressed=" + mBlurRegionSuppressed
                + " fade=" + mBlurRegionFade
                + " drawableAlpha=" + mDrawableAlpha
                + " tint=" + Integer.toHexString(mTintColor)
                + " viewAlpha=" + mBlurViewAlpha
                + " region=" + blurRegionAlpha()
                + " clip=" + mBlurClipTop + ".." + mBlurClipBottom;
    }

    @Override
    public void dump(PrintWriter pw, @NonNull String[] args) {
        pw.println("mDontModifyCorners: " + mDontModifyCorners);
        pw.println("mClipTopAmount: " + mClipTopAmount);
        pw.println("mClipBottomAmount: " + mClipBottomAmount);
        pw.println("mTopOverlap: " + mTopOverlap);
        pw.println("mBottomOverlap: " + mBottomOverlap);
        pw.println("mCornerRadii: " + Arrays.toString(mCornerRadii));
        pw.println("mBottomIsRounded: " + mBottomIsRounded);
        pw.println("mBottomAmountClips: " + mBottomAmountClips);
        pw.println("mActualWidth: " + mActualWidth);
        pw.println("mActualHeight: " + mActualHeight);
        pw.println("mTintColor: " + hexColorString(mTintColor));
        pw.println("mRippleColor: " + hexColorString(mRippleColor));
        pw.println("mBackground: " + DrawableDumpKt.dumpToString(mBackground));
        pw.println("mBackgroundBlurDrawable: "
                + DrawableDumpKt.dumpToString(mBackgroundBlurDrawable));
    }

    /** create a concise dump of this view's colors */
    public String toDumpString() {
        return "<NotificationBackgroundView"
                + " tintColor=" + hexColorString(mTintColor)
                + " rippleColor=" + hexColorString(mRippleColor)
                + " bgColor=" + DrawableDumpKt.getSolidColor(mBackground)
                + " blurEnabled=" + (mBackgroundBlurDrawable != null)
                + ">";

    }
}
