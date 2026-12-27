/*
 * Copyright (C) 2023 The Android Open Source Project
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

import static android.app.WindowConfiguration.ACTIVITY_TYPE_STANDARD;
import static android.app.WindowConfiguration.WINDOWING_MODE_FREEFORM;
import static android.app.WindowConfiguration.WINDOWING_MODE_FULLSCREEN;
import static android.app.WindowConfiguration.WINDOWING_MODE_PINNED;
import static android.app.WindowConfiguration.WINDOWING_MODE_UNDEFINED;
import static android.content.pm.PackageManager.FEATURE_PC;
import static android.provider.Settings.Global.DEVELOPMENT_FORCE_DESKTOP_MODE_ON_EXTERNAL_DISPLAYS;
import static android.view.WindowManager.TRANSIT_CHANGE;
import static android.view.WindowManager.TRANSIT_CLOSE;
import static android.view.WindowManager.TRANSIT_TO_BACK;
import static android.view.WindowManager.TRANSIT_TO_FRONT;

import static com.android.wm.shell.windowdecor.DragPositioningCallbackUtility.getInputMethodFromMotionEvent;

import android.annotation.NonNull;
import android.app.ActivityManager.RunningTaskInfo;
import android.content.ContentResolver;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Region;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.RemoteException;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Log;
import android.util.SparseArray;
import android.util.SparseIntArray;
import android.animation.ValueAnimator;
import android.graphics.RectF;
import java.util.ArrayList;
import java.util.List;
import android.view.Choreographer;
import android.view.Display;
import android.view.ISystemGestureExclusionListener;
import android.view.IWindowManager;
import android.view.MotionEvent;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.os.IBinder;
import android.window.DisplayAreaInfo;
import android.window.TransitionInfo;
import android.window.TransitionRequestInfo;
import android.window.WindowContainerToken;
import android.window.WindowContainerTransaction;

import androidx.annotation.Nullable;

import com.android.internal.jank.InteractionJankMonitor;
import com.android.internal.policy.ScreenDecorationsUtils;
import com.android.wm.shell.R;
import com.android.wm.shell.RootTaskDisplayAreaOrganizer;
import com.android.wm.shell.ShellTaskOrganizer;
import com.android.wm.shell.common.DisplayController;
import com.android.wm.shell.common.DisplayLayout;
import com.android.wm.shell.common.ShellExecutor;
import com.android.wm.shell.common.SyncTransactionQueue;
import com.android.wm.shell.freeform.FreeformTaskTransitionStarter;
import com.android.wm.shell.shared.FocusTransitionListener;
import com.android.wm.shell.shared.annotations.ShellBackgroundThread;
import com.android.wm.shell.shared.annotations.ShellMainThread;
import com.android.wm.shell.shared.desktopmode.DesktopConfig;
import com.android.wm.shell.shared.desktopmode.DesktopState;
import com.android.wm.shell.splitscreen.SplitScreenController;
import com.android.wm.shell.sysui.ShellInit;
import com.android.wm.shell.transition.FocusTransitionObserver;
import com.android.wm.shell.transition.Transitions;
import com.android.wm.shell.windowdecor.common.viewhost.WindowDecorViewHost;
import com.android.wm.shell.windowdecor.common.viewhost.WindowDecorViewHostSupplier;
import com.android.wm.shell.windowdecor.extension.TaskInfoKt;

/**
 * View model for the window decoration with a caption and shadows. Works with
 * {@link CaptionWindowDecoration}.
 */
public class CaptionWindowDecorViewModel implements WindowDecorViewModel, FocusTransitionListener {
    private static final String TAG = "CaptionWindowDecorViewModel";

    private final ShellTaskOrganizer mTaskOrganizer;
    private final IWindowManager mWindowManager;
    private final Context mContext;
    private final Handler mMainHandler;
    private final @ShellBackgroundThread ShellExecutor mBgExecutor;
    private final ShellExecutor mMainExecutor;
    private final Choreographer mMainChoreographer;
    private final DisplayController mDisplayController;
    private final RootTaskDisplayAreaOrganizer mRootTaskDisplayAreaOrganizer;
    private final SyncTransactionQueue mSyncQueue;
    private final Transitions mTransitions;
    private final Region mExclusionRegion = Region.obtain();
    private final InputManager mInputManager;
    private final WindowDecorViewHostSupplier<WindowDecorViewHost> mWindowDecorViewHostSupplier;
    private final DesktopConfig mDesktopConfig;
    private final DesktopState mDesktopState;
    private TaskOperations mTaskOperations;
    private FocusTransitionObserver mFocusTransitionObserver;

    private boolean mPenguinFloat;
    private FreeformTaskTransitionStarter mTransitionStarter;
    private SplitScreenController mSplitScreenController;
    private PenguinFloatMenu mFloatMenu;
    private PenguinFloatMinimized mFloatMinimized;
    private final SparseArray<CaptionWindowDecoration> mFloatDecors = new SparseArray<>();
    // The rotation of each display, to lay floating windows out again when it turns.
    private final SparseIntArray mDisplayRotation = new SparseIntArray();
    private final DisplayController.OnDisplaysChangedListener mFloatDisplayListener =
            new DisplayController.OnDisplaysChangedListener() {
                @Override
                public void onDisplayAdded(int displayId) {
                    // Known displays are reported on registering: start from their rotation.
                    final DisplayLayout layout = mDisplayController.getDisplayLayout(displayId);
                    if (layout != null) mDisplayRotation.put(displayId, layout.rotation());
                }

                @Override
                public void onDisplayConfigurationChanged(int displayId,
                        Configuration newConfig) {
                    final int rotation = newConfig.windowConfiguration.getDisplayRotation();
                    final int old = mDisplayRotation.get(displayId, rotation);
                    mDisplayRotation.put(displayId, rotation);
                    if (old == rotation) return;
                    Log.d(TAG, "display " + displayId + " turned " + old + " -> " + rotation
                            + ": refit floating windows");
                    final ArrayList<Rect> placed = new ArrayList<>();
                    for (int i = 0; i < mFloatDecors.size(); i++) {
                        final int taskId = mFloatDecors.keyAt(i);
                        final RunningTaskInfo info = mTaskOrganizer.getRunningTaskInfo(taskId);
                        if (info != null && info.displayId == displayId) {
                            refitFloatTask(taskId, placed, old);
                        }
                    }
                }
            };
    private final Runnable mUnhideFloats = () -> setFloatTasksHidden(false);
    private boolean mFloatsHidden;
    private float mFloatShown = 1f;
    private final Runnable mReapplyFloatShown = () -> {
        for (int i = 0; i < mFloatDecors.size(); i++) {
            mFloatDecors.valueAt(i).setFloatShown(mFloatShown);
        }
    };
    private ValueAnimator mFloatHideAnim;
    private final ArrayList<Integer> mFloatOrder = new ArrayList<>();
    private PenguinFloatMotion mFloatMotion;
    // Tasks swapped into floating with their place already set: settling leaves them be.
    private final ArrayList<Integer> mSkipSettle = new ArrayList<>();

    /**
     * Whether to pilfer the next motion event to send cancellations to the windows below.
     * Useful when the caption window is spy and the gesture should be handled by the system
     * instead of by the app for their custom header content.
     */
    private boolean mShouldPilferCaptionEvents;

    private final SparseArray<WindowDecorationWrapper> mWindowDecorByTaskId = new SparseArray<>();

    private final ISystemGestureExclusionListener mGestureExclusionListener =
            new ISystemGestureExclusionListener.Stub() {
                @Override
                public void onSystemGestureExclusionChanged(int displayId,
                        Region systemGestureExclusion, Region systemGestureExclusionUnrestricted) {
                    if (mContext.getDisplayId() != displayId) {
                        return;
                    }
                    mMainExecutor.execute(() -> {
                        mExclusionRegion.set(systemGestureExclusion);
                        onExclusionRegionChanged(displayId, mExclusionRegion);
                    });
                }
            };

    private final WindowDecorationWrapper.Factory mWindowDecorationWrapperFactory =
            new WindowDecorationWrapper.Factory();
    private final InteractionJankMonitor mInteractionJankMonitor;

    public CaptionWindowDecorViewModel(
            Context context,
            Handler mainHandler,
            @ShellMainThread ShellExecutor shellExecutor,
            @ShellBackgroundThread ShellExecutor bgExecutor,
            Choreographer mainChoreographer,
            IWindowManager windowManager,
            ShellInit shellInit,
            ShellTaskOrganizer taskOrganizer,
            DisplayController displayController,
            RootTaskDisplayAreaOrganizer rootTaskDisplayAreaOrganizer,
            SyncTransactionQueue syncQueue,
            Transitions transitions,
            FocusTransitionObserver focusTransitionObserver,
            WindowDecorViewHostSupplier<WindowDecorViewHost> windowDecorViewHostSupplier,
            DesktopState desktopState,
            DesktopConfig desktopConfig,
            InteractionJankMonitor interactionJankMonitor) {
        mContext = context;
        mMainExecutor = shellExecutor;
        mMainHandler = mainHandler;
        mBgExecutor = bgExecutor;
        mWindowManager = windowManager;
        mMainChoreographer = mainChoreographer;
        mTaskOrganizer = taskOrganizer;
        mDisplayController = displayController;
        mRootTaskDisplayAreaOrganizer = rootTaskDisplayAreaOrganizer;
        mSyncQueue = syncQueue;
        mTransitions = transitions;
        mFocusTransitionObserver = focusTransitionObserver;
        mWindowDecorViewHostSupplier = windowDecorViewHostSupplier;
        mInputManager = mContext.getSystemService(InputManager.class);
        mDesktopState = desktopState;
        mDesktopConfig = desktopConfig;
        mInteractionJankMonitor = interactionJankMonitor;

        shellInit.addInitCallback(this::onInit, this);
    }

    private void onInit() {
        try {
            mWindowManager.registerSystemGestureExclusionListener(mGestureExclusionListener,
                    mContext.getDisplayId());
        } catch (RemoteException e) {
            Log.e(TAG, "Failed to register window manager callbacks", e);
        }
        mFocusTransitionObserver.setLocalFocusTransitionListener(this, mMainExecutor);
    }

    @Override
    public void onFocusedTaskChanged(RunningTaskInfo taskInfo, boolean isFocusedOnDisplay,
            boolean isFocusedGlobally) {
        final WindowDecorationWrapper decor = mWindowDecorByTaskId.get(taskInfo.taskId);
        if (decor != null) {
            decor.relayout(decor.getTaskInfo(), isFocusedGlobally, decor.getExclusionRegion());
        }
        if (mPenguinFloat && isFocusedGlobally && mFloatDecors.contains(taskInfo.taskId)) {
            touchFloatOrder(taskInfo.taskId);
        }
    }

    @Override
    public void setFreeformTaskTransitionStarter(FreeformTaskTransitionStarter transitionStarter) {
        mTaskOperations = new TaskOperations(transitionStarter, mContext);
        mTransitionStarter = transitionStarter;
    }

    @Override
    public void setSplitScreenController(SplitScreenController splitScreenController) {
        mSplitScreenController = splitScreenController;
    }

    public void setPenguinFloat() {
        mDisplayController.addDisplayWindowListener(mFloatDisplayListener);
        mPenguinFloat = true;
        mFloatMinimized = new PenguinFloatMinimized(mContext, this::restoreFloatTask);
        mFloatMotion = new PenguinFloatMotion(mTransitions, mFloatDecors::get);
        // A finished transition (such as Overview's) resets the windows' alpha: hide them again.
        mTransitions.registerObserver(new Transitions.TransitionObserver() {
            @Override
            public void onTransitionFinished(@NonNull IBinder transition, boolean aborted) {
                if (mFloatShown < 1f) mMainHandler.post(mReapplyFloatShown);
            }
        });
    }

    boolean hasDecoration(int taskId) {
        return mWindowDecorByTaskId.contains(taskId);
    }

    @Override
    public boolean onTaskOpening(
            RunningTaskInfo taskInfo,
            SurfaceControl taskSurface,
            SurfaceControl.Transaction startT,
            SurfaceControl.Transaction finishT) {
        if (!shouldShowWindowDecor(taskInfo)) return false;
        createWindowDecoration(taskInfo, taskSurface, startT, finishT);
        if (mPenguinFloat && taskInfo.isFreeform()) {
            mMainExecutor.execute(() -> settleFloatTask(taskInfo));
        }
        return true;
    }

    private void settleFloatTask(RunningTaskInfo requested) {
        settleFloatTask(requested, 10);
    }

    private void settleFloatTask(RunningTaskInfo requested, int tries) {
        // Queued: the task may have left floating mode or closed meanwhile. A new task may
        // open before the organizer hears of it: wait a little for it.
        final RunningTaskInfo taskInfo = mTaskOrganizer.getRunningTaskInfo(requested.taskId);
        if (taskInfo == null) {
            Log.d(TAG, "settleFloatTask: task " + requested.taskId + " not known yet, tries="
                    + tries);
            if (tries > 0 && mFloatDecors.get(requested.taskId) != null) {
                mMainHandler.postDelayed(() -> settleFloatTask(requested, tries - 1), 50);
            }
            return;
        }
        if (taskInfo.getWindowingMode() != WINDOWING_MODE_FREEFORM) return;
        final DisplayLayout layout = mDisplayController.getDisplayLayout(taskInfo.displayId);
        touchFloatOrder(taskInfo.taskId);
        if (mSkipSettle.remove(Integer.valueOf(taskInfo.taskId))) return;
        final WindowContainerTransaction wct = new WindowContainerTransaction();
        wct.setAlwaysOnTop(taskInfo.token, true);
        final Rect from = new Rect(taskInfo.configuration.windowConfiguration.getBounds());
        if (layout != null) {
            wct.setBounds(taskInfo.token, claimFloatSlot(taskInfo.taskId, layout));
        }
        mFloatMotion.start(TRANSIT_CHANGE, wct,
                List.of(new PenguinFloatMotion.Spec(taskInfo.taskId, from)),
                () -> showFloatHints(taskInfo.taskId));
    }

    private void showFloatHints(int taskId) {
        final CaptionWindowDecoration decor = mFloatDecors.get(taskId);
        if (decor != null) decor.showFloatHints(false);
    }

    /**
     * The small window spot in the top right corner for a window arriving; past the limit of
     * open windows the oldest one goes to the edge bubble first.
     */
    private Rect claimFloatSlot(int taskId, DisplayLayout layout) {
        final ArrayList<RunningTaskInfo> others = visibleFloatTasks(taskId);
        final ArrayList<Integer> ids = new ArrayList<>();
        for (RunningTaskInfo info : others) ids.add(info.taskId);
        for (int id : PenguinFloatLayout.toMinimize(ids, mFloatOrder,
                PenguinFloatLayout.maxActive(mContext))) {
            for (int i = others.size() - 1; i >= 0; i--) {
                if (others.get(i).taskId == id) minimizeFloatTask(others.remove(i));
            }
        }
        return PenguinFloatLayout.freeMiniSlot(layout, floatBounds(others));
    }

    private ArrayList<Rect> floatBounds(List<RunningTaskInfo> tasks) {
        final ArrayList<Rect> out = new ArrayList<>();
        for (RunningTaskInfo info : tasks) {
            final CaptionWindowDecoration decor = mFloatDecors.get(info.taskId);
            out.add(decor != null ? decor.getFloatVisualBounds()
                    : new Rect(info.configuration.windowConfiguration.getBounds()));
        }
        return out;
    }

    /** Grows a small window to the normal size, level with where it is. */
    private void expandFloatTask(int taskId) {
        final RunningTaskInfo taskInfo = mTaskOrganizer.getRunningTaskInfo(taskId);
        final CaptionWindowDecoration decor = mFloatDecors.get(taskId);
        if (taskInfo == null || decor == null || !taskInfo.isFreeform()) return;
        final DisplayLayout layout = mDisplayController.getDisplayLayout(taskInfo.displayId);
        if (layout == null) return;
        dismissFloatMenu();
        final Rect from = decor.takeFloatSurface();
        touchFloatOrder(taskId);
        final WindowContainerTransaction wct = new WindowContainerTransaction();
        wct.setBounds(taskInfo.token, PenguinFloatLayout.normalRect(layout, from));
        wct.reorder(taskInfo.token, true);
        mFloatMotion.start(TRANSIT_CHANGE, wct, List.of(
                new PenguinFloatMotion.Spec(taskId, from).spring(322.27f, 0.9f)),
                () -> showFloatHints(taskId));
    }

    /**
     * After the screen turns, a small window parks again in the corner; a larger one is kept
     * on screen, shrinking if it no longer fits.
     */
    private void refitFloatTask(int taskId, List<Rect> placed, int oldRotation) {
        final RunningTaskInfo taskInfo = mTaskOrganizer.getRunningTaskInfo(taskId);
        final CaptionWindowDecoration decor = mFloatDecors.get(taskId);
        if (taskInfo == null || decor == null || !taskInfo.isFreeform()
                || mFloatMinimized.has(taskId)) {
            return;
        }
        final DisplayLayout layout = mDisplayController.getDisplayLayout(taskInfo.displayId);
        if (layout == null) return;
        final Rect from = decor.takeFloatSurface();
        final Rect bounds = new Rect(taskInfo.configuration.windowConfiguration.getBounds());
        final Rect to;
        // Its size was chosen for the display as it was before turning.
        final DisplayLayout before = new DisplayLayout(layout);
        before.rotateTo(mContext.getResources(), oldRotation);
        if (PenguinFloatLayout.isMini(bounds, before)) {
            // Windows laid out before this one have their new places already.
            to = PenguinFloatLayout.freeMiniSlot(layout, placed);
        } else {
            to = new Rect(bounds);
            keepInside(to, layout);
        }
        placed.add(to);
        if (to.equals(bounds)) return;
        final WindowContainerTransaction wct = new WindowContainerTransaction();
        wct.setBounds(taskInfo.token, to);
        mFloatMotion.start(TRANSIT_CHANGE, wct, List.of(
                new PenguinFloatMotion.Spec(taskId, from)
                        .spring(PenguinFloatMotion.SETTLE_STIFFNESS,
                                PenguinFloatMotion.SETTLE_DAMPING)), null);
    }

    /** A window shrunk past the small size flies to a free spot in the top right corner. */
    private void parkFloatTask(int taskId, Rect visual) {
        final RunningTaskInfo taskInfo = mTaskOrganizer.getRunningTaskInfo(taskId);
        final CaptionWindowDecoration decor = mFloatDecors.get(taskId);
        if (taskInfo == null || decor == null) return;
        final DisplayLayout layout = mDisplayController.getDisplayLayout(taskInfo.displayId);
        if (layout == null) return;
        decor.takeFloatSurface();
        decor.suppressFloatHints();
        final Rect slot = PenguinFloatLayout.freeMiniSlot(layout,
                floatBounds(visibleFloatTasks(taskId)));
        final WindowContainerTransaction wct = new WindowContainerTransaction();
        wct.setBounds(taskInfo.token, slot);
        mFloatMotion.start(TRANSIT_CHANGE, wct, List.of(
                new PenguinFloatMotion.Spec(taskId, visual)
                        .spring(PenguinFloatMotion.SETTLE_STIFFNESS,
                                PenguinFloatMotion.SETTLE_DAMPING)), null);
    }

    /** Moves {@code r} so it sits inside the stable area, keeping its size. */
    private static void keepInside(Rect r, DisplayLayout layout) {
        final Rect stable = new Rect();
        layout.getStableBounds(stable);
        final int margin = Math.round(8 * layout.densityDpi() / 160f);
        final float fit = Math.min(1f, Math.min(
                (stable.width() - 2f * margin) / Math.max(1, r.width()),
                (stable.height() - 2f * margin) / Math.max(1, r.height())));
        if (fit < 1f) {
            // Too big for the screen now (rotated since): shrink, keeping the aspect.
            r.set(r.left, r.top, r.left + Math.round(r.width() * fit),
                    r.top + Math.round(r.height() * fit));
        }
        final int dx = Math.max(stable.left + margin - r.left,
                Math.min(0, stable.right - margin - r.right));
        final int dy = Math.max(stable.top + margin - r.top,
                Math.min(0, stable.bottom - margin - r.bottom));
        r.offset(dx, dy);
    }

    public void setFloatTasksHidden(boolean hidden) {
        if (!mPenguinFloat || mFloatsHidden == hidden) return;
        Log.d(TAG, "setFloatTasksHidden " + hidden);
        mFloatsHidden = hidden;
        mMainHandler.removeCallbacks(mUnhideFloats);
        if (hidden) mMainHandler.postDelayed(mUnhideFloats, 60000);
        if (mFloatHideAnim != null) mFloatHideAnim.cancel();
        final ValueAnimator anim = ValueAnimator.ofFloat(mFloatShown, hidden ? 0f : 1f);
        anim.setDuration(hidden ? 150 : 220);
        anim.addUpdateListener(a -> {
            mFloatShown = (float) a.getAnimatedValue();
            for (int i = 0; i < mFloatDecors.size(); i++) {
                mFloatDecors.valueAt(i).setFloatShown(mFloatShown);
            }
        });
        mFloatHideAnim = anim;
        anim.start();
    }

    private ArrayList<RunningTaskInfo> visibleFloatTasks(int exceptTaskId) {
        final ArrayList<RunningTaskInfo> out = new ArrayList<>();
        for (int i = 0; i < mFloatDecors.size(); i++) {
            final int id = mFloatDecors.keyAt(i);
            if (id == exceptTaskId || mFloatMinimized.has(id)) continue;
            final RunningTaskInfo info = mTaskOrganizer.getRunningTaskInfo(id);
            if (info != null && info.isFreeform() && info.isVisibleRequested) {
                out.add(info);
            }
        }
        return out;
    }

    private void touchFloatOrder(int taskId) {
        mFloatOrder.remove(Integer.valueOf(taskId));
        mFloatOrder.add(taskId);
    }

    private void showFloatMenu(int taskId) {
        dismissFloatMenu();
        final RunningTaskInfo taskInfo = mTaskOrganizer.getRunningTaskInfo(taskId);
        final CaptionWindowDecoration decor = mFloatDecors.get(taskId);
        if (taskInfo == null || decor == null) return;
        final Rect bounds = decor.getFloatVisualBounds();
        final DisplayLayout layout = mDisplayController.getDisplayLayout(taskInfo.displayId);
        final Rect stable = new Rect();
        if (layout != null) {
            layout.getStableBounds(stable);
        } else {
            stable.set(bounds);
        }
        // Swap trades places with the full screen app behind; other floating windows don't count.
        final boolean canSwap = findFullscreenTask(taskInfo.displayId) != null;
        mFloatMenu = new PenguinFloatMenu(mContext, taskId, canSwap,
                decor.getFloatAlpha(), new PenguinFloatMenu.Listener() {
                    @Override
                    public void onAction(int id, int action) {
                        onFloatMenuAction(id, action);
                    }

                    @Override
                    public void onAlpha(int id, float alpha) {
                        final CaptionWindowDecoration d = mFloatDecors.get(id);
                        if (d != null) d.setFloatAlpha(alpha);
                    }

                    @Override
                    public void onDismissed() {
                        mFloatMenu = null;
                    }
                });
        mFloatMenu.show(bounds, stable);
    }

    private void dismissFloatMenu() {
        if (mFloatMenu != null) {
            mFloatMenu.dismiss();
            mFloatMenu = null;
        }
    }

    /** The full screen app under the floating windows, if there is one. */
    private RunningTaskInfo findFullscreenTask(int displayId) {
        for (RunningTaskInfo info : mTaskOrganizer.getRunningTasks(displayId)) {
            if (info.getWindowingMode() == WINDOWING_MODE_FULLSCREEN
                    && info.getActivityType() == ACTIVITY_TYPE_STANDARD
                    && info.isVisible && info.isVisibleRequested) {
                return info;
            }
        }
        return null;
    }

    /** The floating app goes full screen and the full screen app floats in its place. */
    private void swapWithFullscreen(RunningTaskInfo taskInfo, RunningTaskInfo full) {
        final CaptionWindowDecoration decor = mFloatDecors.get(taskInfo.taskId);
        final float alpha = decor != null ? decor.getFloatAlpha() * mFloatShown : 1f;
        resetFloatAlpha(taskInfo.taskId);
        final Rect bounds = new Rect(taskInfo.configuration.windowConfiguration.getBounds());
        final Rect from = decor != null ? decor.takeFloatSurface() : bounds;
        final Rect fullFrom = new Rect(full.configuration.windowConfiguration.getBounds());
        final float radius = mContext.getResources()
                .getDimension(R.dimen.penguin_float_corner_radius);
        final float screenRadius = ScreenDecorationsUtils.getWindowCornerRadius(mContext);
        final WindowContainerTransaction wct = new WindowContainerTransaction();
        wct.setAlwaysOnTop(taskInfo.token, false);
        wct.setWindowingMode(taskInfo.token, WINDOWING_MODE_UNDEFINED);
        wct.setBounds(taskInfo.token, null);
        wct.reorder(taskInfo.token, true);
        wct.setWindowingMode(full.token, WINDOWING_MODE_FREEFORM);
        wct.setBounds(full.token, bounds);
        wct.setAlwaysOnTop(full.token, true);
        wct.reorder(full.token, true);
        mSkipSettle.add(full.taskId);
        touchFloatOrder(full.taskId);
        mFloatMotion.start(TRANSIT_CHANGE, wct, List.of(
                new PenguinFloatMotion.Spec(taskInfo.taskId, from)
                        .radius(radius, screenRadius, 0f)
                        .alpha(alpha, 1f)
                        .spring(PenguinFloatMotion.SETTLE_STIFFNESS,
                                PenguinFloatMotion.SETTLE_DAMPING),
                new PenguinFloatMotion.Spec(full.taskId, fullFrom)
                        .radius(screenRadius, radius, radius)
                        .spring(PenguinFloatMotion.SETTLE_STIFFNESS,
                                PenguinFloatMotion.SETTLE_DAMPING)),
                () -> showFloatHints(full.taskId));
    }

    private void onFloatMenuAction(int taskId, int action) {
        final RunningTaskInfo taskInfo = mTaskOrganizer.getRunningTaskInfo(taskId);
        if (taskInfo == null) return;
        final WindowContainerTransaction wct = new WindowContainerTransaction();
        switch (action) {
            case PenguinFloatMenu.ACTION_FULLSCREEN: {
                maximizeFloatTask(taskInfo);
                break;
            }
            case PenguinFloatMenu.ACTION_SPLIT: {
                if (mSplitScreenController == null) return;
                resetFloatAlpha(taskId);
                wct.setAlwaysOnTop(taskInfo.token, false);
                wct.setBounds(taskInfo.token, null);
                if (mSplitScreenController.addThirdApp(taskId, wct)) break;
                mSplitScreenController.enterSplitScreen(taskId, true, wct);
                break;
            }
            case PenguinFloatMenu.ACTION_MINIMIZE: {
                minimizeFloatTask(taskInfo);
                break;
            }
            case PenguinFloatMenu.ACTION_CLOSE: {
                closeFloatTask(taskInfo);
                break;
            }
            case PenguinFloatMenu.ACTION_SWAP: {
                final RunningTaskInfo full = findFullscreenTask(taskInfo.displayId);
                if (full != null) swapWithFullscreen(taskInfo, full);
                break;
            }
        }
    }

    private void resetFloatAlpha(int taskId) {
        final CaptionWindowDecoration decor = mFloatDecors.get(taskId);
        if (decor != null) decor.setFloatAlpha(1f);
    }

    /** Grows the window to full screen from where it floats; the app keeps its layout. */
    private void maximizeFloatTask(RunningTaskInfo taskInfo) {
        final CaptionWindowDecoration decor = mFloatDecors.get(taskInfo.taskId);
        final float alpha = decor != null ? decor.getFloatAlpha() * mFloatShown : 1f;
        resetFloatAlpha(taskInfo.taskId);
        final Rect from = decor != null ? decor.takeFloatSurface()
                : new Rect(taskInfo.configuration.windowConfiguration.getBounds());
        final float radius = mContext.getResources()
                .getDimension(R.dimen.penguin_float_corner_radius);
        final WindowContainerTransaction wct = new WindowContainerTransaction();
        wct.setAlwaysOnTop(taskInfo.token, false);
        wct.setWindowingMode(taskInfo.token, WINDOWING_MODE_UNDEFINED);
        wct.setBounds(taskInfo.token, null);
        wct.reorder(taskInfo.token, true);
        mFloatMotion.start(TRANSIT_CHANGE, wct, List.of(
                new PenguinFloatMotion.Spec(taskInfo.taskId, from)
                        .radius(radius, ScreenDecorationsUtils.getWindowCornerRadius(mContext),
                                0f)
                        .alpha(alpha, 1f)
                        .spring(PenguinFloatMotion.SETTLE_STIFFNESS,
                                PenguinFloatMotion.SETTLE_DAMPING)), null);
    }

    private void closeFloatTask(RunningTaskInfo taskInfo) {
        closeFloatTask(taskInfo, false);
    }

    /** Shrinks and fades the window away while the task is removed; up when swiped away. */
    private void closeFloatTask(RunningTaskInfo taskInfo, boolean flyUp) {
        final CaptionWindowDecoration decor = mFloatDecors.get(taskInfo.taskId);
        final Rect bounds = decor != null ? decor.takeFloatSurface()
                : new Rect(taskInfo.configuration.windowConfiguration.getBounds());
        if (decor == null || bounds.isEmpty()) {
            mTaskOperations.closeTask(taskInfo.token);
            return;
        }
        decor.suppressFloatHints();
        final RectF small = new RectF(bounds);
        scaleAboutCenter(small, flyUp ? 0.6f : 0.3f);
        if (flyUp) small.offset(0f, -0.5f * bounds.height());
        final WindowContainerTransaction wct = new WindowContainerTransaction();
        wct.removeTask(taskInfo.token);
        // Response 0.4, no bounce (COS close).
        mFloatMotion.start(TRANSIT_CLOSE, wct, List.of(
                new PenguinFloatMotion.Spec(taskInfo.taskId, bounds)
                        .target(small)
                        .alpha(decor.getFloatAlpha() * mFloatShown, 0f)
                        .spring(246.74f, 1f)), null);
    }

    private static void scaleAboutCenter(RectF r, float scale) {
        final float cx = r.centerX();
        final float cy = r.centerY();
        final float hw = r.width() * scale / 2f;
        final float hh = r.height() * scale / 2f;
        r.set(cx - hw, cy - hh, cx + hw, cy + hh);
    }

    /** The window's rectangle when shrunk onto a minimized bubble centred at (cx, cy). */
    private RectF bubbleRect(Rect bounds, float cx, float cy) {
        final float w = mFloatMinimized.bubbleSize();
        final float h = w * bounds.height() / (float) Math.max(1, bounds.width());
        return new RectF(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f);
    }

    private void minimizeFloatTask(RunningTaskInfo taskInfo) {
        final CaptionWindowDecoration decor = mFloatDecors.get(taskInfo.taskId);
        minimizeFloatTask(taskInfo, decor != null ? decor.takeFloatSurface()
                : new Rect(taskInfo.configuration.windowConfiguration.getBounds()));
    }

    /** Shrinks the window from where it is drawn, {@code bounds}, onto its edge bubble. */
    private void minimizeFloatTask(RunningTaskInfo taskInfo, Rect bounds) {
        dismissFloatMenu();
        final DisplayLayout layout = mDisplayController.getDisplayLayout(taskInfo.displayId);
        final int dw = layout != null ? layout.width() : 0;
        final int dh = layout != null ? layout.height() : 0;
        final CaptionWindowDecoration decor = mFloatDecors.get(taskInfo.taskId);
        final WindowContainerTransaction wct = new WindowContainerTransaction();
        wct.setAlwaysOnTop(taskInfo.token, false);
        wct.reorder(taskInfo.token, false);
        if (decor == null || bounds.isEmpty()) {
            mTransitionStarter.startMinimizedModeTransition(wct, taskInfo.taskId, false);
            mFloatMinimized.add(taskInfo, bounds, dw, dh);
            return;
        }
        decor.suppressFloatHints();
        final Point target = mFloatMinimized.peekCenter(bounds, dw, dh);
        // The window shrinks onto the bubble, which grows in underneath it.
        mFloatMotion.start(TRANSIT_TO_BACK, wct, List.of(
                new PenguinFloatMotion.Spec(taskInfo.taskId, bounds)
                        .target(bubbleRect(bounds, target.x, target.y))
                        .alpha(decor.getFloatAlpha() * mFloatShown, 0f)
                        .spring(PenguinFloatMotion.SETTLE_STIFFNESS,
                                PenguinFloatMotion.SETTLE_DAMPING)), null);
        mFloatMinimized.add(taskInfo, bounds, dw, dh);
    }

    private void restoreFloatTask(int taskId, Rect bubble) {
        final RunningTaskInfo taskInfo = mTaskOrganizer.getRunningTaskInfo(taskId);
        if (taskInfo == null) return;
        final DisplayLayout layout = mDisplayController.getDisplayLayout(taskInfo.displayId);
        final WindowContainerTransaction wct = new WindowContainerTransaction();
        // Come back where it was minimized from; only a third window still needs a slot.
        Rect bounds = new Rect(taskInfo.configuration.windowConfiguration.getBounds());
        if (layout != null) {
            final Rect slot = claimFloatSlot(taskId, layout);
            if (bounds.isEmpty()) bounds = slot;
            keepInside(bounds, layout);
        }
        touchFloatOrder(taskId);
        wct.setBounds(taskInfo.token, bounds);
        wct.setAlwaysOnTop(taskInfo.token, true);
        wct.reorder(taskInfo.token, true);
        final CaptionWindowDecoration decor = mFloatDecors.get(taskId);
        final float alpha = (decor != null ? decor.getFloatAlpha() : 1f) * mFloatShown;
        // Response 0.35 with a light bounce: grow out of the bubble.
        mFloatMotion.start(TRANSIT_TO_FRONT, wct, List.of(
                new PenguinFloatMotion.Spec(taskId,
                        bubbleRect(bounds, bubble.exactCenterX(), bubble.exactCenterY()))
                        .alpha(0.2f * alpha, alpha)
                        .spring(322.27f, 0.9f)
                        .show()), () -> showFloatHints(taskId));
    }

    @Override
    public void onTaskInfoChanged(RunningTaskInfo taskInfo) {
        final WindowDecorationWrapper decoration = mWindowDecorByTaskId.get(taskInfo.taskId);

        if (decoration == null) return;

        if (!shouldShowWindowDecor(taskInfo)) {
            destroyWindowDecoration(taskInfo);
            return;
        }
        if (mPenguinFloat && taskInfo.isVisibleRequested
                && mFloatMinimized.reopened(taskInfo.taskId)) {
            final WindowContainerTransaction wct = new WindowContainerTransaction();
            wct.setAlwaysOnTop(taskInfo.token, true);
            mSyncQueue.queue(wct);
        }

        // Pass the current global focus status to avoid updates outside of a ShellTransition.
        decoration.relayout(
                taskInfo, decoration.getHasGlobalFocus(), decoration.getExclusionRegion());
    }

    @Override
    public void onTaskVanished(RunningTaskInfo taskInfo) {
        // A task vanishing doesn't necessarily mean the task was closed, it could also mean its
        // windowing mode changed. We're only interested in closing tasks so checking whether
        // its info still exists in the task organizer is one way to disambiguate.
        final boolean closed = mTaskOrganizer.getRunningTaskInfo(taskInfo.taskId) == null;
        if (closed) {
            // Destroying the window decoration is usually handled when a TRANSIT_CLOSE transition
            // changes happen, but there are certain cases in which closing tasks aren't included
            // in transitions, such as when a non-visible task is closed. See b/296921167.
            // Destroy the decoration here in case the lack of transition missed it.
            destroyWindowDecoration(taskInfo);
        }
    }

    @Override
    public void onTaskChanging(
            RunningTaskInfo taskInfo,
            SurfaceControl taskSurface,
            SurfaceControl.Transaction startT,
            SurfaceControl.Transaction finishT) {
        final WindowDecorationWrapper decoration = mWindowDecorByTaskId.get(taskInfo.taskId);

        if (!shouldShowWindowDecor(taskInfo)) {
            if (decoration != null) {
                destroyWindowDecoration(taskInfo);
            }
            return;
        }

        if (decoration == null) {
            createWindowDecoration(taskInfo, taskSurface, startT, finishT);
            if (mPenguinFloat && taskInfo.isFreeform()) {
                mMainExecutor.execute(() -> settleFloatTask(taskInfo));
            }
        } else {
            decoration.relayout(taskInfo, startT, finishT, false /* applyStartTransactionOnDraw */,
                    false /* setTaskCropAndPosition */,
                    mFocusTransitionObserver.hasGlobalFocus(taskInfo), mExclusionRegion,
                    /* inSyncWithTransition= */ true, taskSurface);
        }
    }

    @Override
    public void onTaskClosing(
            RunningTaskInfo taskInfo,
            SurfaceControl.Transaction startT,
            SurfaceControl.Transaction finishT) {
        final WindowDecorationWrapper decoration = mWindowDecorByTaskId.get(taskInfo.taskId);
        if (decoration == null) return;

        decoration.relayout(taskInfo, startT, finishT, false /* applyStartTransactionOnDraw */,
                false /* setTaskCropAndPosition */,
                mFocusTransitionObserver.hasGlobalFocus(taskInfo), mExclusionRegion,
                /* inSyncWithTransition= */ true, /* taskSurface */ null);
    }

    @Override
    public void destroyWindowDecoration(RunningTaskInfo taskInfo) {
        final WindowDecorationWrapper decoration =
                mWindowDecorByTaskId.removeReturnOld(taskInfo.taskId);
        if (decoration == null) return;

        decoration.close();
        mFloatDecors.remove(taskInfo.taskId);
        mFloatOrder.remove(Integer.valueOf(taskInfo.taskId));
        mSkipSettle.remove(Integer.valueOf(taskInfo.taskId));
        if (mPenguinFloat) {
            mFloatMinimized.remove(taskInfo.taskId);
            if (mFloatMenu != null && mFloatMenu.getTaskId() == taskInfo.taskId) {
                dismissFloatMenu();
            }
        }
    }

    private void onExclusionRegionChanged(int displayId, @NonNull Region exclusionRegion) {
        final int decorCount = mWindowDecorByTaskId.size();
        for (int i = 0; i < decorCount; i++) {
            final WindowDecorationWrapper decoration = mWindowDecorByTaskId.valueAt(i);
            if (decoration.getTaskInfo().displayId != displayId) continue;
            decoration.onExclusionRegionChanged(exclusionRegion);
        }
    }

    private boolean shouldShowWindowDecor(RunningTaskInfo taskInfo) {
        if (mDisplayController.getDisplay(taskInfo.displayId) == null) {
            // If DisplayController doesn't have it tracked, it could be a private/managed display.
            return false;
        }
        if (taskInfo.getWindowingMode() == WINDOWING_MODE_FREEFORM) {
            return true;
        }
        if (taskInfo.getWindowingMode() == WINDOWING_MODE_PINNED) {
            return false;
        }
        if (taskInfo.getActivityType() != ACTIVITY_TYPE_STANDARD) {
            return false;
        }
        final DisplayAreaInfo rootDisplayAreaInfo =
                mRootTaskDisplayAreaOrganizer.getDisplayAreaInfo(taskInfo.displayId);
        if (rootDisplayAreaInfo != null) {
            return rootDisplayAreaInfo.configuration.windowConfiguration.getWindowingMode()
                    == WINDOWING_MODE_FREEFORM;
        }

        // It is possible that the rootDisplayAreaInfo is null when a task appears soon enough after
        // a new display shows up, because TDA may appear after task appears in WM shell. Instead of
        // fixing the synchronization issues, let's use other signals to "guess" the answer. It is
        // OK in this context because no other captions other than the legacy developer option
        // freeform and Kingyo/CF PC may use this class. WM shell should have full control over the
        // condition where captions should show up in all new cases such as desktop mode, for which
        // we should use different window decor view models. Ultimately Kingyo/CF PC may need to
        // spin up their own window decor view model when they start to care about multiple
        // displays.
        if (isPc()) {
            return true;
        }
        return taskInfo.displayId != Display.DEFAULT_DISPLAY
                && forcesDesktopModeOnExternalDisplays();
    }

    private void createWindowDecoration(
            RunningTaskInfo taskInfo,
            SurfaceControl taskSurface,
            SurfaceControl.Transaction startT,
            SurfaceControl.Transaction finishT) {
        final WindowDecorationWrapper oldDecoration = mWindowDecorByTaskId.get(taskInfo.taskId);
        if (oldDecoration != null) {
            // close the old decoration if it exists to avoid two window decorations being added
            oldDecoration.close();
        }
        final CaptionWindowDecoration captionDecoration = new CaptionWindowDecoration(
                        mContext,
                        mContext.createContextAsUser(UserHandle.of(taskInfo.userId),
                                0 /* flags */),
                        mDisplayController,
                        mTaskOrganizer,
                        taskInfo,
                        taskSurface,
                        mMainHandler,
                        mTransitions,
                        mMainExecutor,
                        mBgExecutor,
                        mMainChoreographer,
                        mSyncQueue,
                        mWindowDecorViewHostSupplier,
                        mDesktopConfig);
        if (mPenguinFloat) {
            captionDecoration.setPenguinFloat(mRootTaskDisplayAreaOrganizer);
            mFloatDecors.put(taskInfo.taskId, captionDecoration);
        }
        final WindowDecorationWrapper windowDecoration = mWindowDecorationWrapperFactory
                .fromCaptionDecoration(captionDecoration);
        mWindowDecorByTaskId.put(taskInfo.taskId, windowDecoration);

        final FluidResizeTaskPositioner fluidPositioner =
                new FluidResizeTaskPositioner(mTaskOrganizer, mTransitions, windowDecoration,
                        mDisplayController, mDesktopState, mInteractionJankMonitor, mMainHandler);
        final TaskPositioner taskPositioner;
        if (mPenguinFloat) {
            final PenguinFloatPositioner floatPositioner = new PenguinFloatPositioner(
                    mTransitions, captionDecoration, mDisplayController);
            captionDecoration.setFloatPositioner(floatPositioner);
            floatPositioner.setEdgeListener((id, visual) -> {
                final RunningTaskInfo info = mTaskOrganizer.getRunningTaskInfo(id);
                if (info != null) minimizeFloatTask(info, visual);
            });
            floatPositioner.setMiniListener(this::parkFloatTask);
            taskPositioner = floatPositioner;
        } else {
            taskPositioner = fluidPositioner;
        }
        final CaptionTouchEventListener touchEventListener =
                new CaptionTouchEventListener(taskInfo, taskPositioner);
        windowDecoration.setCaptionListeners(touchEventListener, touchEventListener,
                /* onLongClickListener= */ null, /* onGenericMotionListener= */ null);
        windowDecoration.setDragPositioningCallback(taskPositioner);
        windowDecoration.setTaskDragResizer(taskPositioner);
        windowDecoration.relayout(taskInfo, startT, finishT,
                false /* applyStartTransactionOnDraw */, false /* setTaskCropAndPosition */,
                mFocusTransitionObserver.hasGlobalFocus(taskInfo), mExclusionRegion,
                /* inSyncWithTransition= */ true, taskSurface);
    }

    private class CaptionTouchEventListener implements
            View.OnClickListener,
            WindowDecorLinearLayout.GestureInterceptor,
            DragDetector.MotionEventHandler {

        private final int mTaskId;
        private final WindowContainerToken mTaskToken;
        private final DragPositioningCallback mDragPositioningCallback;
        private final DragDetector mDragDetector;
        private final int mDisplayId;

        private int mDragPointerId = -1;
        private boolean mIsDragging;

        private CaptionTouchEventListener(
                RunningTaskInfo taskInfo,
                DragPositioningCallback dragPositioningCallback) {
            mTaskId = taskInfo.taskId;
            mTaskToken = taskInfo.token;
            mDragPositioningCallback = dragPositioningCallback;
            mDragDetector = new DragDetector(this, 0 /* holdToDragMinDurationMs */,
                    ViewConfiguration.get(mContext).getScaledTouchSlop());
            mDisplayId = taskInfo.displayId;
        }

        @Override
        public void onClick(View v) {
            final int id = v.getId();
            if (id == R.id.float_menu_button) {
                showFloatMenu(mTaskId);
            } else if (id == R.id.close_window) {
                mTaskOperations.closeTask(mTaskToken);
            } else if (id == R.id.back_button) {
                mTaskOperations.injectBackKey(mDisplayId);
            } else if (id == R.id.minimize_window) {
                // This minimize button uses the same effect for any minimization. The last argument
                // doesn't matter.
                mTaskOperations.minimizeTask(mTaskToken, mTaskId, /* isLastTask= */ false);
            } else if (id == R.id.maximize_window) {
                RunningTaskInfo taskInfo = mTaskOrganizer.getRunningTaskInfo(mTaskId);
                final DisplayAreaInfo rootDisplayAreaInfo =
                        mRootTaskDisplayAreaOrganizer.getDisplayAreaInfo(taskInfo.displayId);
                mTaskOperations.maximizeTask(taskInfo,
                        rootDisplayAreaInfo.configuration.windowConfiguration.getWindowingMode());
            }
        }

        @Override
        public boolean onInterceptTouchEvent(ViewGroup v, MotionEvent e) {
            return false;
        }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            if (v.getId() == R.id.float_swipe_bar) {
                return onSwipeBarTouch(v, e);
            }
            if (v.getId() != R.id.caption && v.getId() != R.id.float_menu_button) {
                return false;
            }
            if (e.getAction() == MotionEvent.ACTION_DOWN && mPenguinFloat) {
                mFloatMotion.finishNow(mTaskId);
                showFloatHints(mTaskId);
            }
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                final RunningTaskInfo taskInfo = mTaskOrganizer.getRunningTaskInfo(mTaskId);
                if (!mFocusTransitionObserver.hasGlobalFocus(taskInfo)) {
                    final WindowContainerTransaction wct = new WindowContainerTransaction();
                    wct.reorder(mTaskToken, true /* onTop */, true /* includingParents */);
                    mSyncQueue.queue(wct);
                }
            }
            final WindowDecorationWrapper decoration = mWindowDecorByTaskId.get(mTaskId);

            final int actionMasked = e.getActionMasked();
            final boolean isDown = actionMasked == MotionEvent.ACTION_DOWN;
            final boolean isUpOrCancel = actionMasked == MotionEvent.ACTION_CANCEL
                    || actionMasked == MotionEvent.ACTION_UP;
            if (isDown) {
                final boolean downInCustomizableCaptionRegion =
                        decoration.checkTouchEventInCustomizableRegion(e);
                final boolean downInExclusionRegion = mExclusionRegion.contains(
                        (int) e.getRawX(), (int) e.getRawY());
                final boolean isTransparentCaption =
                        TaskInfoKt.isTransparentCaptionBarAppearance(decoration.getTaskInfo());
                // MotionEvent's coordinates are relative to view, we want location in window
                // to offset position relative to caption as a whole.
                int[] viewLocation = new int[2];
                v.getLocationInWindow(viewLocation);
                final boolean isResizeEvent = decoration.shouldResizeListenerHandleEvent(e,
                        new Point(viewLocation[0], viewLocation[1]));
                // The caption window may be a spy window when the caption background is
                // transparent, which means events will fall through to the app window. Make
                // sure to cancel these events if they do not happen in the intersection of the
                // customizable region and what the app reported as exclusion areas, because
                // the drag-move or other caption gestures should take priority outside those
                // regions.
                mShouldPilferCaptionEvents = !(downInCustomizableCaptionRegion
                        && downInExclusionRegion && isTransparentCaption) && !isResizeEvent;
            }

            if (!mShouldPilferCaptionEvents) {
                // The event will be handled by a window below or pilfered by resize handler.
                return false;
            }
            // Otherwise pilfer so that windows below receive cancellations for this gesture, and
            // continue normal handling as a caption gesture.
            if (mInputManager != null) {
                // TODO(b/352127475): Only pilfer once per gesture
                mInputManager.pilferPointers(v.getViewRootImpl().getInputToken());
            }
            if (isUpOrCancel) {
                // Gesture is finished, reset state.
                mShouldPilferCaptionEvents = false;
            }
            return mDragDetector.onMotionEvent(e);
        }

        /** Swiping up on the bar at the bottom closes the window. */
        private boolean onSwipeBarTouch(View v, MotionEvent e) {
            if (!mPenguinFloat
                    || !(mDragPositioningCallback instanceof PenguinFloatPositioner)) {
                return false;
            }
            final PenguinFloatPositioner positioner =
                    (PenguinFloatPositioner) mDragPositioningCallback;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    if (mInputManager != null) {
                        mInputManager.pilferPointers(v.getViewRootImpl().getInputToken());
                    }
                    mFloatMotion.finishNow(mTaskId);
                    dismissFloatMenu();
                    touchFloatOrder(mTaskId);
                    positioner.startSwipe(e.getRawX(), e.getRawY());
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    positioner.swipeMove(e.getRawX(), e.getRawY());
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                        positioner.markCanceled();
                    }
                    if (positioner.swipeEnd(e.getRawX(), e.getRawY())) {
                        final RunningTaskInfo info = mTaskOrganizer.getRunningTaskInfo(mTaskId);
                        if (info != null) closeFloatTask(info, true);
                    }
                    return true;
                }
            }
            return true;
        }

        /**
         * @param e {@link MotionEvent} to process
         * @return {@code true} if a drag is happening; or {@code false} if it is not
         */
        @Override
        public boolean handleMotionEvent(@Nullable View v, MotionEvent e) {
            final RunningTaskInfo taskInfo = mTaskOrganizer.getRunningTaskInfo(mTaskId);
            if (taskInfo.getWindowingMode() == WINDOWING_MODE_FULLSCREEN) {
                return false;
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    mDragPointerId = e.getPointerId(0);
                    mDragPositioningCallback.onDragPositioningStart(
                            0 /* ctrlType */, e.getDisplayId(), e.getRawX(0), e.getRawY(0),
                            getInputMethodFromMotionEvent(e));
                    mIsDragging = false;
                    return false;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (e.findPointerIndex(mDragPointerId) == -1) {
                        mDragPointerId = e.getPointerId(0);
                    }
                    final WindowDecorationWrapper decoration = mWindowDecorByTaskId.get(mTaskId);
                    // If a decor's resize drag zone is active, don't also try to reposition it.
                    if (decoration.isHandlingDragResize()) break;
                    final int dragPointerIdx = e.findPointerIndex(mDragPointerId);
                    if (mPenguinFloat && !mIsDragging) dismissFloatMenu();
                    mDragPositioningCallback.onDragPositioningMove(
                            e.getDisplayId(),
                            e.getRawX(dragPointerIdx), e.getRawY(dragPointerIdx));
                    mIsDragging = true;
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (e.getActionMasked() == MotionEvent.ACTION_CANCEL
                            && mDragPositioningCallback instanceof PenguinFloatPositioner) {
                        ((PenguinFloatPositioner) mDragPositioningCallback).markCanceled();
                    }
                    if (e.findPointerIndex(mDragPointerId) == -1) {
                        mDragPointerId = e.getPointerId(0);
                    }
                    final int dragPointerIdx = e.findPointerIndex(mDragPointerId);
                    final Rect newTaskBounds = mDragPositioningCallback.onDragPositioningEnd(
                            e.getDisplayId(),
                            e.getRawX(dragPointerIdx), e.getRawY(dragPointerIdx));
                    if (mPenguinFloat) {
                        // The positioner lands the window where it was dropped.
                        final boolean wasDragging = mIsDragging;
                        mIsDragging = false;
                        if (wasDragging && v != null) v.setPressed(false);
                        final CaptionWindowDecoration decor = mFloatDecors.get(mTaskId);
                        if (!wasDragging && e.getActionMasked() == MotionEvent.ACTION_UP
                                && decor != null && decor.isFloatMini()) {
                            // A tap on a small window opens it up.
                            expandFloatTask(mTaskId);
                        }
                        return wasDragging;
                    }
                    DragPositioningCallbackUtility.snapTaskBoundsIfNecessary(newTaskBounds,
                            mWindowDecorByTaskId.get(mTaskId).getValidDragArea());
                    if (newTaskBounds != taskInfo.configuration.windowConfiguration.getBounds()) {
                        final WindowContainerTransaction wct = new WindowContainerTransaction();
                        wct.setBounds(taskInfo.token, newTaskBounds);
                        mTransitions.startTransition(TRANSIT_CHANGE, wct, null);
                    }
                    final boolean wasDragging = mIsDragging;
                    mIsDragging = false;
                    if (wasDragging && v != null) {
                        v.setPressed(false);
                    }
                    return wasDragging;
                }
            }
            return true;
        }
    }

    /**
     * Returns if this device is a PC.
     */
    private boolean isPc() {
        return mContext.getPackageManager().hasSystemFeature(FEATURE_PC);
    }

    private boolean forcesDesktopModeOnExternalDisplays() {
        final ContentResolver resolver = mContext.getContentResolver();
        return Settings.Global.getInt(resolver,
                DEVELOPMENT_FORCE_DESKTOP_MODE_ON_EXTERNAL_DISPLAYS, 0) != 0;
    }
}
