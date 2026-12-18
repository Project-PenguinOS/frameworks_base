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
import static android.view.WindowManager.TRANSIT_TO_FRONT;

import static com.android.wm.shell.windowdecor.DragPositioningCallbackUtility.getInputMethodFromMotionEvent;

import android.annotation.NonNull;
import android.app.ActivityManager.RunningTaskInfo;
import android.content.ContentResolver;
import android.content.Context;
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
import android.animation.ValueAnimator;
import android.graphics.Point;
import android.view.animation.PathInterpolator;
import java.util.ArrayList;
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
    private final Runnable mUnhideFloats = () -> setFloatTasksHidden(false);
    private boolean mFloatsHidden;
    private float mFloatShown = 1f;
    private ValueAnimator mFloatHideAnim;
    private final ArrayList<Integer> mFloatOrder = new ArrayList<>();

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
        mPenguinFloat = true;
        mFloatMinimized = new PenguinFloatMinimized(mContext, this::restoreFloatTask);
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

    private void settleFloatTask(RunningTaskInfo taskInfo) {
        final DisplayLayout layout = mDisplayController.getDisplayLayout(taskInfo.displayId);
        touchFloatOrder(taskInfo.taskId);
        final WindowContainerTransaction wct = new WindowContainerTransaction();
        wct.setAlwaysOnTop(taskInfo.token, true);
        final Rect from = new Rect(taskInfo.configuration.windowConfiguration.getBounds());
        Rect to = null;
        if (layout != null) {
            to = claimFloatSlot(taskInfo.taskId, layout);
            wct.setBounds(taskInfo.token, to);
        }
        mTransitions.startTransition(TRANSIT_CHANGE, wct, mInstantChange);
        if (to != null && !to.equals(from)) {
            springFloatLeash(taskInfo.taskId, from, to);
        }
    }

    private final Transitions.TransitionHandler mInstantChange =
            new Transitions.TransitionHandler() {
                @Override
                public boolean startAnimation(@NonNull IBinder transition,
                        @NonNull TransitionInfo info,
                        @NonNull SurfaceControl.Transaction startTransaction,
                        @NonNull SurfaceControl.Transaction finishTransaction,
                        @NonNull Transitions.TransitionFinishCallback finishCallback) {
                    for (TransitionInfo.Change change : info.getChanges()) {
                        if (change.getSnapshot() != null) {
                            startTransaction.hide(change.getSnapshot());
                        }
                    }
                    startTransaction.apply();
                    finishCallback.onTransitionFinished(null);
                    return true;
                }

                @Nullable
                @Override
                public WindowContainerTransaction handleRequest(@NonNull IBinder transition,
                        @NonNull TransitionRequestInfo request) {
                    return null;
                }
            };

    private Rect claimFloatSlot(int taskId, DisplayLayout layout) {
        final Rect stable = new Rect();
        layout.getStableBounds(stable);
        final ArrayList<RunningTaskInfo> others = visibleFloatTasks(taskId);
        if (others.isEmpty()) {
            return floatSlot(layout, true);
        }
        if (others.size() >= 2) {
            RunningTaskInfo oldest = others.get(0);
            for (RunningTaskInfo info : others) {
                if (mFloatOrder.indexOf(info.taskId) < mFloatOrder.indexOf(oldest.taskId)) {
                    oldest = info;
                }
            }
            final Rect slot = new Rect(oldest.configuration.windowConfiguration.getBounds());
            minimizeFloatTask(oldest);
            return slot;
        }
        final Rect otherBounds = others.get(0).configuration.windowConfiguration.getBounds();
        return floatSlot(layout, otherBounds.centerX() <= stable.centerX());
    }

    private Rect floatSlot(DisplayLayout layout, boolean right) {
        final Rect stable = new Rect();
        layout.getStableBounds(stable);
        final int margin = Math.round(10 * layout.densityDpi() / 160f);
        final int width = Math.round((stable.width() - 3 * margin) / 2f);
        final int height = Math.round(width * (float) layout.height() / layout.width());
        final int left = right ? stable.right - margin - width : stable.left + margin;
        return new Rect(left, stable.top + margin, left + width, stable.top + margin + height);
    }

    private void snapFloatTask(RunningTaskInfo taskInfo, Rect dropped) {
        final DisplayLayout layout = mDisplayController.getDisplayLayout(taskInfo.displayId);
        if (layout == null) return;
        final Rect stable = new Rect();
        layout.getStableBounds(stable);
        final boolean right = dropped.centerX() > stable.centerX();
        final Rect target = slotFor(layout, right, dropped.width(), dropped.height());
        final WindowContainerTransaction wct = new WindowContainerTransaction();
        wct.setBounds(taskInfo.token, target);
        springFloatLeash(taskInfo.taskId, dropped, target);
        for (RunningTaskInfo other : visibleFloatTasks(taskInfo.taskId)) {
            final Rect ob = new Rect(other.configuration.windowConfiguration.getBounds());
            if ((ob.centerX() > stable.centerX()) == right) {
                final Rect ot = slotFor(layout, !right, ob.width(), ob.height());
                wct.setBounds(other.token, ot);
                springFloatLeash(other.taskId, ob, ot);
            }
        }
        mTransitions.startTransition(TRANSIT_CHANGE, wct, null);
    }

    private Rect slotFor(DisplayLayout layout, boolean right, int width, int height) {
        final Rect slot = floatSlot(layout, right);
        final int left = right ? slot.right - width : slot.left;
        return new Rect(left, slot.top, left + width, slot.top + height);
    }

    private void springFloatLeash(int taskId, Rect from, Rect to) {
        final CaptionWindowDecoration decor = mFloatDecors.get(taskId);
        final SurfaceControl leash = decor != null ? decor.getLeash() : null;
        if (leash == null || !leash.isValid()) return;
        final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f).setDuration(380);
        anim.setInterpolator(new android.view.animation.OvershootInterpolator(0.9f));
        anim.addUpdateListener(a -> {
            final float f = (float) a.getAnimatedValue();
            if (!leash.isValid()) return;
            new SurfaceControl.Transaction()
                    .setPosition(leash, from.left + (to.left - from.left) * f,
                            from.top + (to.top - from.top) * f)
                    .apply();
        });
        anim.start();
    }

    public void setFloatTasksHidden(boolean hidden) {
        if (!mPenguinFloat || mFloatsHidden == hidden) return;
        mFloatsHidden = hidden;
        mMainHandler.removeCallbacks(mUnhideFloats);
        if (hidden) mMainHandler.postDelayed(mUnhideFloats, 15000);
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
        final Rect bounds = taskInfo.configuration.windowConfiguration.getBounds();
        final DisplayLayout layout = mDisplayController.getDisplayLayout(taskInfo.displayId);
        mFloatMenu = new PenguinFloatMenu(mContext, taskId, findOtherFloatTask(taskId) != null,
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
        mFloatMenu.show(bounds, layout != null ? layout.width() : bounds.right,
                layout != null ? layout.height() : bounds.bottom);
    }

    private void dismissFloatMenu() {
        if (mFloatMenu != null) {
            mFloatMenu.dismiss();
            mFloatMenu = null;
        }
    }

    private RunningTaskInfo findOtherFloatTask(int taskId) {
        for (int i = 0; i < mFloatDecors.size(); i++) {
            final int id = mFloatDecors.keyAt(i);
            if (id == taskId || mFloatMinimized.has(id)) continue;
            final RunningTaskInfo info = mTaskOrganizer.getRunningTaskInfo(id);
            if (info != null && info.isFreeform() && info.isVisible) return info;
        }
        return null;
    }

    private void onFloatMenuAction(int taskId, int action) {
        final RunningTaskInfo taskInfo = mTaskOrganizer.getRunningTaskInfo(taskId);
        if (taskInfo == null) return;
        final WindowContainerTransaction wct = new WindowContainerTransaction();
        switch (action) {
            case PenguinFloatMenu.ACTION_FULLSCREEN: {
                resetFloatAlpha(taskId);
                wct.setAlwaysOnTop(taskInfo.token, false);
                wct.setWindowingMode(taskInfo.token, WINDOWING_MODE_UNDEFINED);
                wct.setBounds(taskInfo.token, null);
                wct.reorder(taskInfo.token, true);
                mTransitionStarter.startWindowingModeTransition(WINDOWING_MODE_FULLSCREEN, wct);
                break;
            }
            case PenguinFloatMenu.ACTION_SPLIT: {
                if (mSplitScreenController == null) return;
                resetFloatAlpha(taskId);
                wct.setAlwaysOnTop(taskInfo.token, false);
                wct.setBounds(taskInfo.token, null);
                mSplitScreenController.enterSplitScreen(taskId, true, wct);
                break;
            }
            case PenguinFloatMenu.ACTION_MINIMIZE: {
                minimizeFloatTask(taskInfo);
                break;
            }
            case PenguinFloatMenu.ACTION_CLOSE: {
                mTaskOperations.closeTask(taskInfo.token);
                break;
            }
            case PenguinFloatMenu.ACTION_SWAP: {
                final RunningTaskInfo other = findOtherFloatTask(taskId);
                if (other == null) return;
                final Rect mine = new Rect(taskInfo.configuration.windowConfiguration.getBounds());
                final Rect theirs = new Rect(other.configuration.windowConfiguration.getBounds());
                wct.setBounds(taskInfo.token, theirs);
                wct.setBounds(other.token, mine);
                mTransitions.startTransition(TRANSIT_CHANGE, wct, null);
                break;
            }
        }
    }

    private void resetFloatAlpha(int taskId) {
        final CaptionWindowDecoration decor = mFloatDecors.get(taskId);
        if (decor != null) decor.setFloatAlpha(1f);
    }

    private void minimizeFloatTask(RunningTaskInfo taskInfo) {
        final DisplayLayout layout = mDisplayController.getDisplayLayout(taskInfo.displayId);
        final int dw = layout != null ? layout.width() : 0;
        final int dh = layout != null ? layout.height() : 0;
        final Rect bounds = new Rect(taskInfo.configuration.windowConfiguration.getBounds());
        final CaptionWindowDecoration decor = mFloatDecors.get(taskInfo.taskId);
        final SurfaceControl leash = decor != null ? decor.getLeash() : null;
        final Runnable finish = () -> {
            final WindowContainerTransaction wct = new WindowContainerTransaction();
            wct.setAlwaysOnTop(taskInfo.token, false);
            wct.reorder(taskInfo.token, false);
            mTransitionStarter.startMinimizedModeTransition(wct, taskInfo.taskId, false);
            mFloatMinimized.add(taskInfo, bounds, dw, dh);
        };
        if (leash == null || !leash.isValid() || bounds.isEmpty()) {
            finish.run();
            return;
        }
        final Point target = mFloatMinimized.peekCenter(bounds, dw, dh);
        final float endScale = mFloatMinimized.bubbleSize() / (float) bounds.width();
        final float startAlpha = decor.getFloatAlpha();
        final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f).setDuration(280);
        anim.setInterpolator(new PathInterpolator(0.3f, 0f, 0.1f, 1f));
        anim.addUpdateListener(a -> {
            final float f = (float) a.getAnimatedValue();
            final float scale = 1f + (endScale - 1f) * f;
            final float cx = bounds.centerX() + (target.x - bounds.centerX()) * f;
            final float cy = bounds.centerY() + (target.y - bounds.centerY()) * f;
            if (!leash.isValid()) return;
            new SurfaceControl.Transaction()
                    .setMatrix(leash, scale, 0, 0, scale)
                    .setPosition(leash, cx - bounds.width() * scale / 2f,
                            cy - bounds.height() * scale / 2f)
                    .setAlpha(leash, startAlpha * (1f - 0.8f * f))
                    .apply();
        });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                finish.run();
            }
        });
        anim.start();
    }

    private void restoreFloatTask(int taskId) {
        final RunningTaskInfo taskInfo = mTaskOrganizer.getRunningTaskInfo(taskId);
        if (taskInfo == null) return;
        final DisplayLayout layout = mDisplayController.getDisplayLayout(taskInfo.displayId);
        final WindowContainerTransaction wct = new WindowContainerTransaction();
        final Rect bounds = layout != null ? claimFloatSlot(taskId, layout)
                : new Rect(taskInfo.configuration.windowConfiguration.getBounds());
        touchFloatOrder(taskId);
        wct.setBounds(taskInfo.token, bounds);
        wct.setAlwaysOnTop(taskInfo.token, true);
        wct.reorder(taskInfo.token, true);
        final CaptionWindowDecoration decor = mFloatDecors.get(taskId);
        final SurfaceControl leash = decor != null ? decor.getLeash() : null;
        final float alpha = decor != null ? decor.getFloatAlpha() : 1f;
        if (leash != null && leash.isValid()) {
            new SurfaceControl.Transaction()
                    .setMatrix(leash, 1, 0, 0, 1)
                    .setPosition(leash, bounds.left, bounds.top)
                    .setAlpha(leash, alpha)
                    .apply();
        }
        mTransitions.startTransition(TRANSIT_TO_FRONT, wct, null);
        if (leash == null || !leash.isValid()) return;
        final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f).setDuration(340);
        anim.setInterpolator(new android.view.animation.OvershootInterpolator(1.1f));
        anim.addUpdateListener(a -> {
            final float f = (float) a.getAnimatedValue();
            final float scale = 0.6f + 0.4f * f;
            if (!leash.isValid()) return;
            new SurfaceControl.Transaction()
                    .setMatrix(leash, scale, 0, 0, scale)
                    .setPosition(leash, bounds.centerX() - bounds.width() * scale / 2f,
                            bounds.centerY() - bounds.height() * scale / 2f)
                    .apply();
        });
        anim.start();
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
            captionDecoration.setPenguinFloat(true);
            mFloatDecors.put(taskInfo.taskId, captionDecoration);
        }
        final WindowDecorationWrapper windowDecoration = mWindowDecorationWrapperFactory
                .fromCaptionDecoration(captionDecoration);
        mWindowDecorByTaskId.put(taskInfo.taskId, windowDecoration);

        final FluidResizeTaskPositioner fluidPositioner =
                new FluidResizeTaskPositioner(mTaskOrganizer, mTransitions, windowDecoration,
                        mDisplayController, mDesktopState, mInteractionJankMonitor, mMainHandler);
        final TaskPositioner taskPositioner = mPenguinFloat
                ? new FixedAspectRatioTaskPositionerDecorator(windowDecoration, fluidPositioner,
                        true)
                : fluidPositioner;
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
            if (v.getId() != R.id.caption && v.getId() != R.id.float_menu_button) {
                return false;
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
                    mDragPositioningCallback.onDragPositioningMove(
                            e.getDisplayId(),
                            e.getRawX(dragPointerIdx), e.getRawY(dragPointerIdx));
                    mIsDragging = true;
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (e.findPointerIndex(mDragPointerId) == -1) {
                        mDragPointerId = e.getPointerId(0);
                    }
                    final int dragPointerIdx = e.findPointerIndex(mDragPointerId);
                    final Rect newTaskBounds = mDragPositioningCallback.onDragPositioningEnd(
                            e.getDisplayId(),
                            e.getRawX(dragPointerIdx), e.getRawY(dragPointerIdx));
                    if (mPenguinFloat && mIsDragging) {
                        snapFloatTask(taskInfo, newTaskBounds);
                        mIsDragging = false;
                        if (v != null) v.setPressed(false);
                        return true;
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
