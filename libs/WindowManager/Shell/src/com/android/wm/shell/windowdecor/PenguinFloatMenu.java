/*
 * Copyright (C) 2026 The PenguinOS Project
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
 * limitations under the License.
 */

package com.android.wm.shell.windowdecor;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewRootImpl;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import com.android.internal.graphics.drawable.BackgroundBlurDrawable;
import com.android.wm.shell.R;

final class PenguinFloatMenu {

    static final int ACTION_FULLSCREEN = 0;
    static final int ACTION_SPLIT = 1;
    static final int ACTION_MINIMIZE = 2;
    static final int ACTION_CLOSE = 3;
    static final int ACTION_SWAP = 4;

    interface Listener {
        void onAction(int taskId, int action);

        void onAlpha(int taskId, float alpha);

        void onDismissed();
    }

    private static final int MIN_ALPHA_PERCENT = 30;

    private final Context mContext;
    private final WindowManager mWindowManager;
    private final int mTaskId;
    private final boolean mCanSwap;
    private final float mAlpha;
    private final Listener mListener;
    private final float mDensity;

    private FrameLayout mRoot;
    private LinearLayout mCard;
    private boolean mDismissed;

    PenguinFloatMenu(Context context, int taskId, boolean canSwap, float alpha,
            Listener listener) {
        mContext = context;
        mWindowManager = context.getSystemService(WindowManager.class);
        mTaskId = taskId;
        mCanSwap = canSwap;
        mAlpha = alpha;
        mListener = listener;
        mDensity = context.getResources().getDisplayMetrics().density;
    }

    int getTaskId() {
        return mTaskId;
    }

    private int dp(float v) {
        return Math.round(v * mDensity);
    }

    void show(Rect taskBounds, int displayWidth, int displayHeight) {
        mRoot = new FrameLayout(mContext);
        mCard = new LinearLayout(mContext);
        mCard.setOrientation(LinearLayout.VERTICAL);
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF2242628);
        bg.setCornerRadius(dp(22));
        mCard.setBackground(bg);
        mCard.setPadding(0, dp(8), 0, dp(8));
        mCard.setElevation(dp(8));
        mCard.setClipToOutline(true);

        addRow(R.drawable.penguin_float_ic_fullscreen, R.string.penguin_float_fullscreen,
                ACTION_FULLSCREEN);
        addRow(R.drawable.penguin_float_ic_split, R.string.penguin_float_split, ACTION_SPLIT);
        addRow(R.drawable.penguin_float_ic_minimize, R.string.penguin_float_minimize,
                ACTION_MINIMIZE);
        addRow(R.drawable.penguin_float_ic_close, R.string.penguin_float_close, ACTION_CLOSE);
        addDivider();
        if (mCanSwap) {
            addRow(R.drawable.penguin_float_ic_swap, R.string.penguin_float_swap, ACTION_SWAP);
        }
        final View transparency = makeRow(R.drawable.penguin_float_ic_transparency,
                R.string.penguin_float_transparency);
        transparency.setOnClickListener(v -> showTransparency());
        mCard.addView(transparency);

        final int width = Math.max(dp(218), Math.min(dp(260), taskBounds.width() + dp(12)));
        final FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(width,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        final int pad = dp(12);
        cardLp.setMargins(pad, pad, pad, pad);
        mRoot.addView(mCard, cardLp);

        int x = taskBounds.left - pad;
        x = Math.max(-pad, Math.min(x, displayWidth - width - pad));
        int y = taskBounds.top - pad + dp(4);
        y = Math.max(0, Math.min(y, displayHeight - dp(360)));

        final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                x, y, WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.LEFT | Gravity.TOP;
        lp.setTitle("PenguinFloatMenu");
        lp.setTrustedOverlay();
        lp.windowAnimations = 0;

        mRoot.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                dismiss();
                return true;
            }
            return false;
        });
        mWindowManager.addView(mRoot, lp);
        final ViewRootImpl vri = mRoot.getViewRootImpl();
        if (vri != null) {
            final BackgroundBlurDrawable blur = vri.createBackgroundBlurDrawable();
            blur.setBlurRadius(dp(28));
            blur.setCornerRadius(dp(22));
            blur.setColor(0xB31C1D1F);
            mCard.setBackground(blur);
        }

        mCard.setPivotX(Math.min(width, taskBounds.width()) / 2f);
        mCard.setPivotY(0f);
        mCard.setScaleX(0.2f);
        mCard.setScaleY(0.05f);
        mCard.setAlpha(0f);
        spring(mCard, DynamicAnimation.SCALE_X, 1f);
        spring(mCard, DynamicAnimation.SCALE_Y, 1f);
        mCard.animate().alpha(1f).setDuration(140).start();
    }

    static void spring(View v, DynamicAnimation.ViewProperty property, float to) {
        final SpringAnimation anim = new SpringAnimation(v, property, to);
        anim.getSpring().setDampingRatio(0.72f).setStiffness(SpringForce.STIFFNESS_MEDIUM);
        anim.start();
    }

    private void addRow(int icon, int label, int action) {
        final View row = makeRow(icon, label);
        row.setOnClickListener(v -> {
            dismiss();
            mListener.onAction(mTaskId, action);
        });
        mCard.addView(row);
    }

    private View makeRow(int icon, int label) {
        final LinearLayout row = new LinearLayout(mContext);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), 0, dp(16), 0);
        row.setMinimumHeight(dp(42));
        final TypedValue ripple = new TypedValue();
        mContext.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple,
                true);
        if (ripple.resourceId != 0) row.setBackgroundResource(ripple.resourceId);

        final ImageView iv = new ImageView(mContext);
        iv.setImageResource(icon);
        iv.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        row.addView(iv, new LinearLayout.LayoutParams(dp(18), dp(18)));

        final TextView tv = new TextView(mContext);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setSingleLine(true);
        final LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.setMarginStart(dp(14));
        row.addView(tv, tlp);
        return row;
    }

    private void addDivider() {
        final View d = new View(mContext);
        d.setBackgroundColor(0x24FFFFFF);
        final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.7f)));
        lp.setMargins(dp(18), dp(6), dp(18), dp(6));
        mCard.addView(d, lp);
    }

    private void showTransparency() {
        mCard.removeAllViews();
        mCard.setPadding(dp(18), dp(14), dp(18), dp(10));

        final TextView title = new TextView(mContext);
        title.setText(R.string.penguin_float_transparency);
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        mCard.addView(title);

        final SeekBar bar = new SeekBar(mContext);
        bar.setMax(100 - MIN_ALPHA_PERCENT);
        bar.setProgress(Math.round(mAlpha * 100) - MIN_ALPHA_PERCENT);
        bar.setProgressTintList(ColorStateList.valueOf(Color.WHITE));
        bar.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0x55FFFFFF));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                mListener.onAlpha(mTaskId, (progress + MIN_ALPHA_PERCENT) / 100f);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        lp.topMargin = dp(6);
        mCard.addView(bar, lp);

        mCard.setScaleX(0.92f);
        mCard.setScaleY(0.92f);
        spring(mCard, DynamicAnimation.SCALE_X, 1f);
        spring(mCard, DynamicAnimation.SCALE_Y, 1f);
    }

    void dismiss() {
        if (mDismissed) return;
        mDismissed = true;
        final View root = mRoot;
        if (root == null) return;
        mCard.animate().alpha(0f).scaleX(0.85f).scaleY(0.85f).setDuration(120)
                .withEndAction(() -> {
                    if (root.isAttachedToWindow()) {
                        mWindowManager.removeViewImmediate(root);
                    }
                }).start();
        mListener.onDismissed();
    }
}
