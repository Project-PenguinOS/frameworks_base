/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.internal.penguin.glass;

import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderNode;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.widget.Checkable;
import android.widget.ImageView;
import android.widget.TextView;

import com.android.internal.dynamicanimation.animation.FloatValueHolder;
import com.android.internal.dynamicanimation.animation.SpringAnimation;
import com.android.internal.dynamicanimation.animation.SpringForce;

final class LiquidTabBar implements ViewTreeObserver.OnPreDrawListener,
        View.OnLayoutChangeListener {

    private static final float SIDE_MARGIN_DP = 16f;
    private static final float INNER_PADDING_DP = 4f;
    private static final float HEIGHT_DP = 64f;
    private static final float BLUR_DP = 20f;
    private static final float LENS_DP = 24f;
    private static final float PRESSED_SCALE = 78f / 56f;

    final ViewGroup mBar;
    private final GlassStyle mStyle;
    // Containers that only frame the bar; their backgrounds would leave its old square behind.
    private final java.util.ArrayList<ViewGroup> mWrappers = new java.util.ArrayList<>();
    private final java.util.ArrayList<Drawable> mWrapperBackgrounds = new java.util.ArrayList<>();
    private final java.util.ArrayList<Float> mWrapperElevations = new java.util.ArrayList<>();
    private final float mDensity;
    private final LiquidGlass mGlass = new LiquidGlass();
    private final Pill mPill = new Pill();
    private Drawable mOriginalBackground;
    private final float mOriginalElevation;
    private final android.view.ViewOutlineProvider mOriginalOutline;

    private final LiquidMotion mMotion = new LiquidMotion(PRESSED_SCALE, this::onMotion);
    private final Lens mLens = new Lens();
    private final Drawable mOriginalForeground;
    // A detached bar hands out a different observer than the one it was found under.
    private final ViewTreeObserver mObserver;

    private final FloatValueHolder mOffset = new FloatValueHolder();
    private final SpringAnimation mOffsetSpring = new SpringAnimation(mOffset);
    private final float mTouchSlop;
    private boolean mDragging;
    private boolean mMoved;
    private float mDownX;
    private float mLastX;

    private final RectF mCapsule = new RectF();
    private final Rect mTmp = new Rect();
    private ViewGroup mItems;
    private int mSelected = -1;
    private int mItemCount;
    private boolean mDark;
    private int mAddedPadding;
    private int mLastGlassKey;
    private float mLabelLuminance = -1f;
    private final java.util.ArrayList<View[]> mTabParts = new java.util.ArrayList<>();

    LiquidTabBar(ViewGroup bar) {
        mBar = bar;
        mDensity = bar.getResources().getDisplayMetrics().density;
        mStyle = GlassStyle.read(bar.getContext());
        mOriginalBackground = bar.getBackground();
        mOriginalElevation = bar.getElevation();
        mOriginalOutline = bar.getOutlineProvider();
        mOriginalForeground = bar.getForeground();
        mTouchSlop = ViewConfiguration.get(bar.getContext()).getScaledTouchSlop();
        mOffsetSpring.setSpring(new SpringForce().setDampingRatio(1f).setStiffness(300f));
        mOffsetSpring.setMinimumVisibleChange(0.5f);
        mOffsetSpring.addUpdateListener((anim, value, velocity) -> onMotion());

        bar.setBackground(mPill);
        bar.setForeground(mLens);
        bar.setElevation(0f);
        bar.setOutlineProvider(null);
        bar.addOnLayoutChangeListener(this);
        mObserver = bar.getViewTreeObserver();
        mObserver.addOnPreDrawListener(this);
        restyleMaterialItems();
        clearWrappers();
        relayout();
    }

    private void clearWrappers() {
        ViewParent p = mBar.getParent();
        while (p instanceof ViewGroup parent && mWrappers.size() < 3
                && parent.getParent() instanceof ViewGroup
                && parent.getHeight() > 0
                && parent.getHeight() <= mBar.getHeight() + dp(24f)) {
            mWrappers.add(parent);
            mWrapperBackgrounds.add(parent.getBackground());
            mWrapperElevations.add(parent.getElevation());
            parent.setBackground(null);
            parent.setElevation(0f);
            p = parent.getParent();
        }
    }

    private void restoreWrappers() {
        for (int i = 0; i < mWrappers.size(); i++) {
            mWrappers.get(i).setBackground(mWrapperBackgrounds.get(i));
            mWrappers.get(i).setElevation(mWrapperElevations.get(i));
        }
        mWrappers.clear();
        mWrapperBackgrounds.clear();
        mWrapperElevations.clear();
    }

    void remove() {
        mMotion.cancel();
        mOffsetSpring.cancel();
        mBar.setScaleX(1f);
        mBar.setScaleY(1f);
        mBar.setTranslationX(0f);
        mBar.setForeground(mOriginalForeground);
        mBar.removeOnLayoutChangeListener(this);
        if (mObserver.isAlive()) mObserver.removeOnPreDrawListener(this);
        LiquidGlass.removeFrom(mBar);
        setAddedPadding(0);
        restoreItemsInset();
        restoreWrappers();
        mBar.setBackground(mOriginalBackground);
        mBar.setElevation(mOriginalElevation);
        mBar.setOutlineProvider(mOriginalOutline);
    }

    private float dp(float v) {
        return v * mDensity;
    }

    private void setAddedPadding(int added) {
        if (added == mAddedPadding) return;
        int delta = added - mAddedPadding;
        mAddedPadding = added;
        mBar.setPaddingRelative(mBar.getPaddingStart() + delta, mBar.getPaddingTop(),
                mBar.getPaddingEnd() + delta, mBar.getPaddingBottom());
    }

    @Override
    public void onLayoutChange(View v, int left, int top, int right, int bottom, int oldLeft,
            int oldTop, int oldRight, int oldBottom) {
        relayout();
    }

    private void relayout() {
        int w = mBar.getWidth();
        int h = mBar.getHeight();
        if (w == 0 || h == 0) return;
        float contentTop = mBar.getPaddingTop();
        float contentBottom = h - mBar.getPaddingBottom();
        // Apps that draw edge to edge often extend the bar under the navigation bar without
        // padding it; keep the capsule above the gesture area.
        contentBottom = Math.min(contentBottom, h - navigationOverlap(h));
        if (contentBottom - contentTop < dp(40f)) {
            contentTop = mBar.getPaddingTop();
            contentBottom = h - mBar.getPaddingBottom();
        }
        float height = Math.min(dp(HEIGHT_DP), contentBottom - contentTop);
        // Centre on the icons and labels, not on the bar, which may hold spacers or insets.
        mItems = findItems(mBar);
        float cy = (contentTop + contentBottom) / 2f;
        if (mItems != null && tabContentSpan(mItems, mSpan)) {
            cy = Math.max(contentTop + height / 2f,
                    Math.min(contentBottom - height / 2f, mSpan.centerY()));
        }
        float side = dp(SIDE_MARGIN_DP);
        mCapsule.set(side, cy - height / 2f, w - side, cy + height / 2f);

        mDark = isDark();
        int key = (int) mCapsule.left * 31 + (int) mCapsule.top * 17 + (int) mCapsule.right * 7
                + (int) mCapsule.bottom + (mDark ? 1 : 0);
        if (key != mLastGlassKey) {
            mLastGlassKey = key;
            mGlass.setShape(mCapsule.left, mCapsule.top, mCapsule.right, mCapsule.bottom,
                            height / 2f)
                    .setLens(mStyle.lensDepth(mDensity), mStyle.lensDepth(mDensity), 0f)
                    .setLook(mStyle.blurRadius(mDensity), 1.2f, mStyle.rim(mDark),
                            mStyle.wash(mDark))
                    .applyTo(mBar);
        }
        int inset = Math.round(dp(SIDE_MARGIN_DP + INNER_PADDING_DP));
        if (mItems == mBar) {
            if (mBar.getPaddingStart() < inset) mAddedPadding = 0;
            setAddedPadding(inset);
        } else {
            insetItems(inset);
        }
        collectTabParts();
        updateSelection(mSelected >= 0);
        recolorTabs();
    }

    private final RectF mSpan = new RectF();
    private boolean mSpanFound;
    private final int[] mWindowLocation = new int[2];

    /** How far the bar reaches into the navigation bar or gesture area at the bottom. */
    private int navigationOverlap(int height) {
        WindowInsets insets = mBar.getRootWindowInsets();
        View root = mBar.getRootView();
        if (insets == null || root == null || root.getHeight() == 0) return 0;
        int bottom = insets.getInsets(WindowInsets.Type.navigationBars()
                | WindowInsets.Type.mandatorySystemGestures()).bottom;
        if (bottom <= 0) return 0;
        mBar.getLocationInWindow(mWindowLocation);
        int overlap = mWindowLocation[1] + height - (root.getHeight() - bottom);
        return Math.max(0, Math.min(overlap, height));
    }

    /** The vertical span of the visible icons and labels in the tabs, in bar coordinates. */
    private boolean tabContentSpan(ViewGroup items, RectF out) {
        out.setEmpty();
        mSpanFound = false;
        for (int i = 0; i < items.getChildCount(); i++) {
            View child = items.getChildAt(i);
            if (child.getVisibility() == View.VISIBLE) addContent(child, out, 0);
        }
        return mSpanFound;
    }

    private void addContent(View v, RectF out, int depth) {
        if (v.getVisibility() != View.VISIBLE || v.getWidth() == 0 || v.getHeight() == 0) return;
        boolean leaf = v instanceof ImageView
                || (v instanceof TextView t && t.getText() != null && t.length() > 0);
        if (leaf) {
            mTmp.set(0, 0, v.getWidth(), v.getHeight());
            try {
                mBar.offsetDescendantRectToMyCoords(v, mTmp);
            } catch (IllegalArgumentException e) {
                return;
            }
            if (!mSpanFound) {
                mSpanFound = true;
                out.set(mTmp);
            } else {
                out.union(mTmp.left, mTmp.top, mTmp.right, mTmp.bottom);
            }
            return;
        }
        if (depth < 6 && v instanceof ViewGroup g) {
            for (int i = 0; i < g.getChildCount(); i++) addContent(g.getChildAt(i), out, depth + 1);
        }
    }

    private void collectTabParts() {
        mTabParts.clear();
        if (mItems == null) return;
        for (int i = 0; i < mItems.getChildCount(); i++) {
            View child = mItems.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE || child.getWidth() == 0) continue;
            View[] parts = new View[6];
            parts[5] = child;
            collect(child, parts);
            mTabParts.add(parts);
        }
    }

    private void collect(View v, View[] parts) {
        String name = entryName(v);
        if (name != null) {
            if (name.endsWith("active_indicator_view")) parts[0] = v;
            else if (name.endsWith("item_icon_view") && v instanceof ImageView) parts[1] = v;
            else if (name.endsWith("large_label_view") && v instanceof TextView) parts[2] = v;
            else if (name.endsWith("small_label_view") && v instanceof TextView) parts[3] = v;
            else if (name.endsWith("item_icon_container")) parts[4] = v;
        }
        if (v instanceof ViewGroup g) {
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), parts);
        }
    }

    private static String entryName(View v) {
        int id = v.getId();
        if (id == View.NO_ID || (id >>> 24) == 0) return null;
        try {
            return v.getResources().getResourceEntryName(id);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void recolorTabs() {
        int accent = mStyle.accent(isDark());
        int label = mStyle.label(isDark());
        for (int i = 0; i < mTabParts.size(); i++) {
            View[] parts = mTabParts.get(i);
            int color = i == mSelected ? accent : label;
            if (parts[0] != null && parts[0].getBackground() != null) parts[0].setBackground(null);
            for (int j = 4; j < 6; j++) {
                if (parts[j] != null
                        && parts[j].getBackground() instanceof android.graphics.drawable.RippleDrawable) {
                    parts[j].setBackground(null);
                }
            }
            if (parts[1] instanceof ImageView icon) {
                ColorStateList tint = icon.getImageTintList();
                if (tint == null || tint.getDefaultColor() != color || tint.isStateful()) {
                    icon.setImageTintList(ColorStateList.valueOf(color));
                }
            }
            for (int j = 2; j < 4; j++) {
                if (parts[j] instanceof TextView text && text.getCurrentTextColor() != color) {
                    text.setTextColor(color);
                }
            }
        }
    }

    private ViewGroup mInsetItems;
    private int mItemsMarginStart;
    private int mItemsMarginEnd;

    private void insetItems(int inset) {
        if (mItems == null || mItems == mBar || mItems == mInsetItems) return;
        if (!(mItems.getLayoutParams() instanceof ViewGroup.MarginLayoutParams lp)) return;
        restoreItemsInset();
        mInsetItems = mItems;
        mItemsMarginStart = lp.getMarginStart();
        mItemsMarginEnd = lp.getMarginEnd();
        lp.setMarginStart(mItemsMarginStart + inset);
        lp.setMarginEnd(mItemsMarginEnd + inset);
        mItems.setLayoutParams(lp);
    }

    private void restoreItemsInset() {
        if (mInsetItems != null
                && mInsetItems.getLayoutParams() instanceof ViewGroup.MarginLayoutParams lp) {
            lp.setMarginStart(mItemsMarginStart);
            lp.setMarginEnd(mItemsMarginEnd);
            mInsetItems.setLayoutParams(lp);
        }
        mInsetItems = null;
    }

    private ViewGroup findItems(ViewGroup group) {
        int visible = 0;
        int lastRight = Integer.MIN_VALUE / 2;
        boolean row = true;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE || child.getWidth() == 0) continue;
            if (child.getLeft() < lastRight - 2) row = false;
            lastRight = child.getRight();
            visible++;
        }
        if (row && visible >= 2 && visible <= 6) return group;
        for (int i = 0; i < group.getChildCount(); i++) {
            if (group.getChildAt(i) instanceof ViewGroup child) {
                ViewGroup found = findItems(child);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean isSelected(View v, int depth) {
        if (v.isSelected() || v.isActivated()) return true;
        if (v instanceof Checkable c && c.isChecked()) return true;
        for (int state : v.getDrawableState()) {
            if (state == android.R.attr.state_checked || state == android.R.attr.state_selected) {
                return true;
            }
        }
        if (depth > 0 && v instanceof ViewGroup g) {
            for (int i = 0; i < g.getChildCount(); i++) {
                if (isSelected(g.getChildAt(i), depth - 1)) return true;
            }
        }
        return false;
    }

    private void updateSelection(boolean animate) {
        if (mItems == null) {
            mSelected = -1;
            return;
        }
        int count = 0;
        int selected = -1;
        for (int i = 0; i < mItems.getChildCount(); i++) {
            View child = mItems.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE || child.getWidth() == 0) continue;
            if (selected < 0 && isSelected(child, 2)) selected = count;
            count++;
        }
        mItemCount = count;
        mMotion.setMax(count - 1);
        if (selected < 0 || selected == mSelected) return;
        if (mSelected < 0 || !animate || Float.isNaN(mMotion.value())) {
            mMotion.snapTo(selected);
        } else if (!mDragging) {
            mMotion.animateToValue(selected);
        }
        mSelected = selected;
        mPill.invalidateSelf();
    }

    @Override
    public boolean onPreDraw() {
        if (mBar.getBackground() != mPill) {
            mOriginalBackground = mBar.getBackground();
            mBar.setBackground(mPill);
            mLastGlassKey = 0;
            relayout();
        }
        if (mBar.getElevation() != 0f) mBar.setElevation(0f);
        if (mItems != null && !mDragging) updateSelection(true);
        recolorTabs();
        return true;
    }

    void onObserveTouch(MotionEvent ev) {
        float x = ev.getX();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!mCapsule.contains(x, ev.getY()) || mSelected < 0 || mItemCount < 2) return;
                mDragging = true;
                mMoved = false;
                mDownX = x;
                mLastX = x;
                mOffsetSpring.cancel();
                mOffset.setValue(0f);
                mMotion.pressDown();
                mMotion.updateValue(indexAt(x));
                break;
            case MotionEvent.ACTION_MOVE:
                if (!mDragging) return;
                float dx = x - mLastX;
                mLastX = x;
                if (Math.abs(x - mDownX) > mTouchSlop) mMoved = true;
                if (dx != 0f && mMoved) {
                    float rtl = mBar.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? -1f : 1f;
                    mMotion.updateValue(mMotion.target() + rtl * dx / tabWidth());
                    mOffset.setValue(mOffset.getValue() + dx);
                    onMotion();
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (!mDragging) return;
                mDragging = false;
                int target = Math.round(mMotion.target());
                boolean up = ev.getActionMasked() == MotionEvent.ACTION_UP;
                if (up && mMoved && target != mSelected) {
                    View tab = tabAt(target);
                    if (tab != null) tab.performClick();
                } else if (!up || mMoved) {
                    target = mSelected;
                }
                mMotion.updateValue(target);
                mMotion.release();
                mOffsetSpring.animateToFinalPosition(0f);
                mBar.postOnAnimation(() -> updateSelection(true));
                break;
        }
    }

    private float tabWidth() {
        return pillWidth();
    }

    private float pillWidth() {
        int count = Math.max(mItemCount, 1);
        return (mCapsule.width() - 2f * dp(INNER_PADDING_DP)) / count;
    }

    private float indexAt(float x) {
        float inner = dp(INNER_PADDING_DP);
        float index = (float) Math.floor((x - mCapsule.left - inner) / tabWidth());
        if (mBar.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) index = mItemCount - 1 - index;
        return Math.max(0, Math.min(mItemCount - 1, index));
    }

    private View tabAt(int index) {
        if (mItems == null) return null;
        int seen = 0;
        for (int i = 0; i < mItems.getChildCount(); i++) {
            View child = mItems.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE || child.getWidth() == 0) continue;
            if (seen++ == index) return child;
        }
        return null;
    }

    private float pillCenterX() {
        float v = mMotion.value();
        if (mBar.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) v = mItemCount - 1 - v;
        return mCapsule.left + dp(INNER_PADDING_DP) + (v + 0.5f) * tabWidth();
    }

    private void onMotion() {
        // As the Lab's bar: only the navigator moves; the capsule stays put.
        mPill.invalidateSelf();
        mLens.invalidateSelf();
    }

    private boolean pillRect(RectF out) {
        if (mSelected < 0 || Float.isNaN(mMotion.value()) || mCapsule.isEmpty()) return false;
        float v = mMotion.velocity() / 10f;
        float w = pillWidth() * mMotion.scaleX()
                / (1f - Math.max(-0.2f, Math.min(0.2f, v * 0.75f)));
        float h = (mCapsule.height() - 2f * dp(INNER_PADDING_DP)) * mMotion.scaleY()
                * (1f - Math.max(-0.2f, Math.min(0.2f, v * 0.25f)));
        float cx = pillCenterX();
        float cy = mCapsule.centerY();
        out.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f);
        return true;
    }

    private void restyleMaterialItems() {
        int accent = mStyle.accent(isDark());
        int label = mStyle.label(isDark());
        ColorStateList colors = new ColorStateList(
                new int[][] {{android.R.attr.state_checked}, {android.R.attr.state_selected}, {}},
                new int[] {accent, accent, label});
        invoke("setItemActiveIndicatorEnabled", boolean.class, false);
        invoke("setItemIconTintList", ColorStateList.class, colors);
        invoke("setItemTextColor", ColorStateList.class, colors);
        invoke("setItemRippleColor", ColorStateList.class, null);
    }

    private boolean isDark() {
        if (mLabelLuminance < 0f) {
            TextView label = findLabel(mBar);
            if (label != null) {
                mLabelLuminance = android.graphics.Color.luminance(label.getCurrentTextColor());
            }
        }
        if (mLabelLuminance >= 0f) return mLabelLuminance > 0.25f;
        return (mBar.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private static TextView findLabel(View v) {
        if (v instanceof TextView text && text.getVisibility() == View.VISIBLE
                && text.length() > 0) {
            return text;
        }
        if (v instanceof ViewGroup g) {
            for (int i = 0; i < g.getChildCount(); i++) {
                TextView found = findLabel(g.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private void invoke(String name, Class<?> type, Object arg) {
        try {
            mBar.getClass().getMethod(name, type).invoke(mBar, arg);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    private final class Pill extends Drawable {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mRect = new RectF();
        private android.graphics.Bitmap mShadowBitmap;
        private float mShadowW;
        private float mShadowH;
        private boolean mShadowDark;

        private void drawShadow(Canvas canvas) {
            float pad = dp(10f) * 2f;
            if (mShadowBitmap == null || mShadowW != mCapsule.width()
                    || mShadowH != mCapsule.height() || mShadowDark != mDark) {
                mShadowW = mCapsule.width();
                mShadowH = mCapsule.height();
                mShadowDark = mDark;
                int bw = Math.max(1, Math.round(mShadowW + 2 * pad));
                int bh = Math.max(1, Math.round(mShadowH + 2 * pad));
                mShadowBitmap = android.graphics.Bitmap.createBitmap(bw, bh,
                        android.graphics.Bitmap.Config.ALPHA_8);
                Canvas c = new Canvas(mShadowBitmap);
                mShadow.setMaskFilter(new BlurMaskFilter(dp(10f), BlurMaskFilter.Blur.OUTER));
                mShadow.setColor(0xFF000000);
                float r = mShadowH / 2f;
                c.drawRoundRect(pad, pad, pad + mShadowW, pad + mShadowH, r, r, mShadow);
                mShadow.setMaskFilter(null);
            }
            mShadow.setColor(mDark ? 0x33000000 : 0x1A000000);
            canvas.drawBitmap(mShadowBitmap, mCapsule.left - pad, mCapsule.top - pad, mShadow);
        }

        @Override
        public void draw(Canvas canvas) {
            if (mCapsule.isEmpty()) return;
            drawShadow(canvas);

            if (!pillRect(mRect)) return;
            mStyle.drawNavigator(canvas, mRect, mMotion.press(), mDark, mDensity);
        }

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(ColorFilter colorFilter) {}

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private final class Lens extends Drawable {
        private final RenderNode mNode = new RenderNode("LiquidTabBarLens");
        private final LiquidGlass mGlass = new LiquidGlass();
        private final Paint mFill = new Paint();
        private final RectF mRect = new RectF();

        @Override
        public void draw(Canvas canvas) {
            if (!mCapsule.isEmpty()) mStyle.drawRim(canvas, mCapsule, mDark, mDensity);
            float press = mMotion.press();
            if (press < 0.01f || !canvas.isHardwareAccelerated() || !pillRect(mRect)) return;
            int w = Math.max(1, Math.round(mRect.width()));
            int h = Math.max(1, Math.round(mRect.height()));
            int left = Math.round(mRect.left);
            int top = Math.round(mRect.top);
            mNode.setPosition(left, top, left + w, top + h);
            mGlass.setShape(0f, 0f, w, h, h / 2f)
                    .setLens(dp(10f) * press, dp(14f) * press, dp(1.5f) * press)
                    .setLook(0f, 1f, press, 0)
                    .setInnerShadow(dp(8f), 0.15f * press);
            mNode.setBackdropRenderEffect(mGlass.build());
            Canvas c = mNode.beginRecording(w, h);
            mFill.setColor(0x01000000);
            c.drawRect(0f, 0f, 1f, 1f, mFill);
            mNode.endRecording();
            canvas.drawRenderNode(mNode);
        }

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(ColorFilter colorFilter) {}

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
