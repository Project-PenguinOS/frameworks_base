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

import android.app.ActivityManager.RunningTaskInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.os.UserHandle;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;

import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.FloatValueHolder;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

final class PenguinFloatMinimized {

    interface Restorer {
        void restore(int taskId);
    }

    private static final long REOPEN_GRACE_MS = 800;

    private final Context mContext;
    private final WindowManager mWindowManager;
    private final Restorer mRestorer;
    private final float mDensity;
    private final SparseArray<Bubble> mBubbles = new SparseArray<>();

    PenguinFloatMinimized(Context context, Restorer restorer) {
        mContext = context;
        mWindowManager = context.getSystemService(WindowManager.class);
        mRestorer = restorer;
        mDensity = context.getResources().getDisplayMetrics().density;
    }

    private int dp(float v) {
        return Math.round(v * mDensity);
    }

    int bubbleSize() {
        return dp(50);
    }

    android.graphics.Point peekCenter(Rect from, int displayWidth, int displayHeight) {
        final int size = bubbleSize();
        final boolean onRight = from == null || from.centerX() >= displayWidth / 2;
        final int x = onRight ? displayWidth - size - dp(4) : dp(4);
        final int y = Math.round(displayHeight * 0.3f) + mBubbles.size() * (size + dp(14));
        return new android.graphics.Point(x + size / 2, y + size / 2);
    }

    boolean has(int taskId) {
        return mBubbles.contains(taskId);
    }

    boolean reopened(int taskId) {
        final Bubble b = mBubbles.get(taskId);
        if (b == null) return false;
        if (SystemClock.uptimeMillis() - b.mAddedAt < REOPEN_GRACE_MS) return false;
        remove(taskId);
        return true;
    }

    void add(RunningTaskInfo taskInfo, Rect from, int displayWidth, int displayHeight) {
        remove(taskInfo.taskId);
        final Bubble b = new Bubble(taskInfo.taskId, displayWidth, displayHeight);
        b.show(loadIcon(taskInfo), from, mBubbles.size());
        mBubbles.put(taskInfo.taskId, b);
    }

    void remove(int taskId) {
        final Bubble b = mBubbles.get(taskId);
        if (b == null) return;
        mBubbles.remove(taskId);
        b.hide(false);
    }

    private Drawable loadIcon(RunningTaskInfo taskInfo) {
        final ComponentName component = taskInfo.topActivity != null
                ? taskInfo.topActivity : taskInfo.baseActivity;
        try {
            final PackageManager pm = mContext.createContextAsUser(
                    UserHandle.of(taskInfo.userId), 0).getPackageManager();
            if (component != null) {
                return pm.getActivityIcon(component);
            }
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        return mContext.getPackageManager().getDefaultActivityIcon();
    }

    private final class Bubble {
        final int mTaskId;
        final int mDisplayWidth;
        final int mDisplayHeight;
        final int mSize = bubbleSize();
        final int mEdge = dp(4);
        final long mAddedAt = SystemClock.uptimeMillis();
        FrameLayout mRoot;
        ImageView mIcon;
        WindowManager.LayoutParams mLp;
        boolean mOnRight = true;

        Bubble(int taskId, int displayWidth, int displayHeight) {
            mTaskId = taskId;
            mDisplayWidth = displayWidth;
            mDisplayHeight = displayHeight;
        }

        void show(Drawable icon, Rect from, int index) {
            mRoot = new FrameLayout(mContext);
            mIcon = new ImageView(mContext);
            mIcon.setImageDrawable(icon);
            mIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            mIcon.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setOval(0, 0, view.getWidth(), view.getHeight());
                }
            });
            mIcon.setClipToOutline(true);
            final android.graphics.drawable.GradientDrawable ring =
                    new android.graphics.drawable.GradientDrawable();
            ring.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            ring.setColor(0x66FFFFFF);
            ring.setStroke(dp(1), 0xB3FFFFFF);
            mRoot.setBackground(ring);
            final int inset = dp(4);
            final FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                    mSize - 2 * inset, mSize - 2 * inset);
            ilp.setMargins(inset, inset, inset, inset);
            mRoot.addView(mIcon, ilp);

            mOnRight = from == null || from.centerX() >= mDisplayWidth / 2;
            final int y = Math.round(mDisplayHeight * 0.3f) + index * (mSize + dp(14));
            mLp = new WindowManager.LayoutParams(mSize, mSize, restX(), y,
                    WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            mLp.gravity = Gravity.LEFT | Gravity.TOP;
            mLp.setTitle("PenguinFloatMinimized");
            mLp.setTrustedOverlay();
            mLp.windowAnimations = 0;
            mRoot.setOnTouchListener(new DragTouch());
            mWindowManager.addView(mRoot, mLp);

            mRoot.setScaleX(0.4f);
            mRoot.setScaleY(0.4f);
            PenguinFloatMenu.spring(mRoot, DynamicAnimation.SCALE_X, 1f);
            PenguinFloatMenu.spring(mRoot, DynamicAnimation.SCALE_Y, 1f);
        }

        int restX() {
            return mOnRight ? mDisplayWidth - mSize - mEdge : mEdge;
        }

        void moveTo(int x, int y) {
            if (mRoot == null || !mRoot.isAttachedToWindow()) return;
            mLp.x = x;
            mLp.y = y;
            mWindowManager.updateViewLayout(mRoot, mLp);
        }

        void snap() {
            mOnRight = mLp.x + mSize / 2 >= mDisplayWidth / 2;
            final int y = Math.max(dp(48), Math.min(mLp.y, mDisplayHeight - mSize - dp(96)));
            final FloatValueHolder holder = new FloatValueHolder(mLp.x);
            final SpringAnimation anim = new SpringAnimation(holder);
            anim.setSpring(new SpringForce(restX())
                    .setDampingRatio(0.68f).setStiffness(SpringForce.STIFFNESS_LOW));
            anim.addUpdateListener((a, value, velocity) -> moveTo(Math.round(value), y));
            anim.start();
        }

        void hide(boolean restore) {
            final View root = mRoot;
            if (root == null) return;
            mRoot = null;
            root.animate().scaleX(restore ? 1.4f : 0f).scaleY(restore ? 1.4f : 0f).alpha(0f)
                    .setDuration(160).withEndAction(() -> {
                        if (root.isAttachedToWindow()) {
                            mWindowManager.removeViewImmediate(root);
                        }
                    }).start();
        }

        private final class DragTouch implements View.OnTouchListener {
            final int mSlop = ViewConfiguration.get(mContext).getScaledTouchSlop();
            float mDownX;
            float mDownY;
            int mStartX;
            int mStartY;
            boolean mDragging;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        mDownX = e.getRawX();
                        mDownY = e.getRawY();
                        mStartX = mLp.x;
                        mStartY = mLp.y;
                        mDragging = false;
                        mRoot.animate().scaleX(0.9f).scaleY(0.9f).setDuration(80).start();
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        final float dx = e.getRawX() - mDownX;
                        final float dy = e.getRawY() - mDownY;
                        if (!mDragging && Math.hypot(dx, dy) > mSlop) mDragging = true;
                        if (mDragging) moveTo(mStartX + Math.round(dx), mStartY + Math.round(dy));
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (mDragging || e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                            PenguinFloatMenu.spring(mRoot, DynamicAnimation.SCALE_X, 1f);
                            PenguinFloatMenu.spring(mRoot, DynamicAnimation.SCALE_Y, 1f);
                            if (mDragging) snap();
                        } else {
                            mBubbles.remove(mTaskId);
                            hide(true);
                            mRestorer.restore(mTaskId);
                        }
                        return true;
                }
                return false;
            }
        }
    }
}
