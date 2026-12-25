/*
 * Copyright (C) 2016 The ParanoidAndroid Project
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
package com.android.server.policy.pocket;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;

/**
 * This class provides a fullscreen overlays view, displaying itself
 * even on top of lock screen. While this view is displaying touch
 * inputs are not passed to the the views below.
 * @see android.view.WindowManager.LayoutParams.TYPE_POINTER
 * @author Carlo Savignano
 */
public class PocketLock {

    private static final long FADE_IN_MS = 500;

    private final Context mContext;
    private final WindowManager mWindowManager;
    private final Handler mHandler;
    private final View mView;
    private WindowManager.LayoutParams mLayoutParams;

    private boolean mAttached;
    private boolean mRevealed;

    public PocketLock(Context context) {
        mContext = context;
        mHandler = new Handler();
        mWindowManager = (WindowManager) mContext.getSystemService(Context.WINDOW_SERVICE);
        mLayoutParams = getLayoutParams();
        mView = LayoutInflater.from(mContext).inflate(
                com.android.internal.R.layout.pocket_lock_view, null);
        mView.setVisibility(View.VISIBLE);
        mView.setOnTouchListener((v, event) -> {
            reveal();
            return true;
        });
    }

    /** Blocks touch at once. Nothing is visible until {@link #reveal()}. */
    public void show() {
        mHandler.post(() -> {
            mView.animate().cancel();
            mView.setAlpha(0f);
            mView.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            mRevealed = false;
            if (!mAttached) {
                mWindowManager.addView(mView, mLayoutParams);
                mAttached = true;
            }
        });
    }

    /** Fades in the guide that explains how to leave pocket mode. */
    public void reveal() {
        mHandler.post(() -> {
            if (!mAttached || mRevealed) {
                return;
            }
            mRevealed = true;
            mView.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
            mView.animate().alpha(1f).setDuration(FADE_IN_MS);
        });
    }

    /** No fade-out: it would stall, and keep blocking touch, if the screen goes off meanwhile. */
    public void hide() {
        mHandler.post(() -> {
            if (mAttached) {
                mView.animate().cancel();
                mWindowManager.removeViewImmediate(mView);
                mAttached = false;
            }
        });
    }

    private WindowManager.LayoutParams getLayoutParams() {
        mLayoutParams = new WindowManager.LayoutParams();
        mLayoutParams.format = PixelFormat.TRANSLUCENT;
        mLayoutParams.height = WindowManager.LayoutParams.MATCH_PARENT;
        mLayoutParams.width = WindowManager.LayoutParams.MATCH_PARENT;
        mLayoutParams.gravity = Gravity.CENTER;
        // TYPE_SECURE_SYSTEM_OVERLAY is forced to FLAG_NOT_TOUCHABLE and would block nothing.
        mLayoutParams.type = WindowManager.LayoutParams.TYPE_POINTER;
        mLayoutParams.inputFeatures |=
                WindowManager.LayoutParams.INPUT_FEATURE_DISABLE_USER_ACTIVITY;
        mLayoutParams.setTitle("PocketLock");
        mLayoutParams.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        mLayoutParams.flags = WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        return mLayoutParams;
    }

}
