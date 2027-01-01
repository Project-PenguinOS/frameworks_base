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

package com.android.wm.shell.splitscreen;

import static android.app.ActivityTaskManager.INVALID_TASK_ID;
import static android.app.WindowConfiguration.ACTIVITY_TYPE_STANDARD;
import static android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
import static android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
import static android.view.WindowManager.LayoutParams.PRIVATE_FLAG_NO_MOVE_ANIMATION;
import static android.view.WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY;
import static android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;

import static com.android.wm.shell.shared.split.SplitScreenConstants.SPLIT_INDEX_UNDEFINED;
import static com.android.wm.shell.shared.split.SplitScreenConstants.SPLIT_POSITION_BOTTOM_OR_RIGHT;
import static com.android.wm.shell.shared.split.SplitScreenConstants.SPLIT_POSITION_TOP_OR_LEFT;
import static com.android.wm.shell.splitscreen.SplitScreenController.EXIT_REASON_FULLSCREEN_REQUEST;

import android.app.ActivityManager;
import android.app.ActivityManager.RunningTaskInfo;
import android.app.ActivityTaskManager;
import android.app.PendingIntent;
import android.app.TaskInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.icu.text.Collator;
import android.os.AsyncTask;
import android.os.Binder;
import android.os.IBinder;
import android.os.UserHandle;
import android.os.UserManager;
import android.util.ArrayMap;
import android.util.Log;
import android.view.IWindow;
import android.view.SurfaceControl;
import android.view.SurfaceControlViewHost;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowlessWindowManager;
import android.widget.Toast;
import android.window.WindowContainerTransaction;

import com.android.internal.annotations.VisibleForTesting;
import com.android.wm.shell.R;
import com.android.wm.shell.ShellTaskOrganizer;
import com.android.wm.shell.common.DisplayController;
import com.android.wm.shell.common.DisplayLayout;
import com.android.wm.shell.common.ShellExecutor;
import com.android.wm.shell.shared.desktopmode.DesktopState;
import com.android.wm.shell.windowdecor.PenguinFloatLayout;
import com.android.wm.shell.windowdecor.PenguinFloatMenu;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * ColorOS style split screen panes: each app gets a "..." handle at its top, in space kept
 * free above the app, which opens the app's menu.
 */
final class PenguinSplitPanes {

    private static final String TAG = "PenguinSplitPanes";

    /** Asks the launcher to save the two split apps as an app group on the home screen. */
    static final String ACTION_SAVE_APP_PAIR = "com.android.launcher3.action.SAVE_APP_PAIR";
    static final String EXTRA_COMPONENTS = "components";
    static final String EXTRA_USERS = "users";
    static final String EXTRA_SNAP_POSITION = "snap_position";
    static final String EXTRA_THIRD_LAYOUT = "third_layout";
    /** Sent by the launcher once the group's two apps are in split. */
    static final String ACTION_ADD_THIRD_APP = "com.android.wm.shell.action.ADD_THIRD_APP";
    static final String EXTRA_COMPONENT = "component";
    static final String EXTRA_USER = "user";
    static final String EXTRA_TASK_ID = "task_id";
    private static final String SENDER_PERMISSION = "android.permission.MANAGE_ACTIVITY_TASKS";
    private static final long THIRD_APP_RETRY_MS = 150;
    private static final int THIRD_APP_TRIES = 40;

    private static final float HANDLE_WIDTH_DP = 72f;

    private final Context mContext;
    private final StageCoordinator mCoordinator;
    private final ShellTaskOrganizer mTaskOrganizer;
    private final DisplayController mDisplayController;
    private final ShellExecutor mMainExecutor;
    private final IBinder mInsetsOwner = new Binder();
    private final ArrayMap<StageTaskListener, Handle> mHandles = new ArrayMap<>();
    /** Whether apps have the system's app handle at their top, which the "..." goes below. */
    private final boolean mHasAppHandles;
    private PenguinFloatMenu mMenu;

    PenguinSplitPanes(Context context, StageCoordinator coordinator,
            ShellTaskOrganizer taskOrganizer, DisplayController displayController,
            ShellExecutor mainExecutor) {
        mContext = context;
        mMainExecutor = mainExecutor;
        mCoordinator = coordinator;
        mTaskOrganizer = taskOrganizer;
        mDisplayController = displayController;
        mHasAppHandles = DesktopState.fromContext(context).canEnterDesktopModeOrShowAppHandle();
    }

    private int captionHeight() {
        return mContext.getResources().getDimensionPixelSize(R.dimen.penguin_split_caption_height);
    }

    private int topInset(int displayId, Rect pane) {
        final DisplayLayout layout = mDisplayController.getDisplayLayout(displayId);
        return topInset(layout != null ? layout.stableInsets().top : 0, pane.top);
    }

    /** The status bar's share of a pane: all of it for a pane at the top of the screen. */
    @VisibleForTesting
    static int topInset(int statusBarBottom, int paneTop) {
        return Math.max(0, statusBarBottom - paneTop);
    }

    private int handleTop(int displayId, Rect pane) {
        final DisplayLayout layout = mDisplayController.getDisplayLayout(displayId);
        return handleTop(layout != null ? layout.stableInsets().top : 0, pane.top,
                mHasAppHandles ? mContext.getResources().getDimensionPixelSize(
                        R.dimen.desktop_mode_fullscreen_decor_caption_height) : 0);
    }

    /** Below the status bar and the app handle, which sits at the top of lower panes. */
    @VisibleForTesting
    static int handleTop(int statusBarBottom, int paneTop, int appHandleHeight) {
        return Math.max(topInset(statusBarBottom, paneTop), appHandleHeight);
    }

    /** Keeps room for the handle above the app in {@code stage}. */
    void applyInsets(WindowContainerTransaction wct, StageTaskListener stage, Rect pane) {
        if (stage == null || stage.mRootTaskInfo == null) return;
        final int top = handleTop(stage.mRootTaskInfo.displayId, pane) + captionHeight();
        wct.addInsetsSource(stage.mRootTaskInfo.token, mInsetsOwner, 0 /* index */,
                WindowInsets.Type.captionBar(), Insets.of(0, top, 0, 0), (Rect[]) null,
                0 /* flags */);
    }

    /** Puts the handle at the top centre of {@code stage}, which fills {@code pane}. */
    void position(SurfaceControl.Transaction t, StageTaskListener stage, Rect pane) {
        if (stage == null || stage.mRootLeash == null || stage.mRootTaskInfo == null) return;
        Handle handle = mHandles.get(stage);
        final float density = mContext.getResources().getDisplayMetrics().density;
        if (handle != null && (handle.mHostLeash != stage.mRootLeash
                || handle.mDensity != density)) {
            handle.release(t);
            handle = null;
        }
        if (handle == null) {
            handle = new Handle(stage);
            handle.inflate(density);
            mHandles.put(stage, handle);
        }
        handle.mPane.set(pane);
        handle.mTop = handleTop(stage.mRootTaskInfo.displayId, pane);
        if (handle.mLeash != null) {
            t.setPosition(handle.mLeash, (pane.width() - handle.mWidth) / 2f, handle.mTop);
            t.setLayer(handle.mLeash, Integer.MAX_VALUE - 1);
            t.show(handle.mLeash);
        }
    }

    void hide(SurfaceControl.Transaction t, StageTaskListener stage) {
        final Handle handle = mHandles.get(stage);
        if (handle != null && handle.mLeash != null) t.hide(handle.mLeash);
    }

    /** Sends the split apps to the launcher to save as an app group. */
    void saveAppGroup(StageTaskListener topLeft, StageTaskListener bottomRight,
            int snapPosition, StageTaskListener third,
            int thirdLayout) {
        final RunningTaskInfo first = topTask(topLeft);
        final RunningTaskInfo second = topTask(bottomRight);
        final RunningTaskInfo extra = third != null ? topTask(third) : null;
        final ComponentName a = first != null ? component(first) : null;
        final ComponentName b = second != null ? component(second) : null;
        final ComponentName c = extra != null ? component(extra) : null;
        final ComponentName recents = ComponentName.unflattenFromString(mContext.getString(
                com.android.internal.R.string.config_recentsComponentName));
        if (a == null || b == null || recents == null) {
            Log.w(TAG, "saveAppGroup: nothing to save");
            return;
        }
        final Intent intent = new Intent(ACTION_SAVE_APP_PAIR)
                .setPackage(recents.getPackageName())
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra(EXTRA_SNAP_POSITION, snapPosition);
        if (c != null) {
            intent.putExtra(EXTRA_COMPONENTS, new String[] {
                            a.flattenToString(), b.flattenToString(), c.flattenToString()})
                    .putExtra(EXTRA_USERS, new int[] {first.userId, second.userId, extra.userId})
                    .putExtra(EXTRA_THIRD_LAYOUT, thirdLayout);
        } else {
            intent.putExtra(EXTRA_COMPONENTS,
                            new String[] {a.flattenToString(), b.flattenToString()})
                    .putExtra(EXTRA_USERS, new int[] {first.userId, second.userId});
        }
        mContext.sendBroadcastAsUser(intent, UserHandle.CURRENT);
    }

    void registerAddThirdApp() {
        mContext.registerReceiverForAllUsers(new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                final String name = intent.getStringExtra(EXTRA_COMPONENT);
                final ComponentName cn =
                        name != null ? ComponentName.unflattenFromString(name) : null;
                final int user = intent.getIntExtra(EXTRA_USER, UserHandle.USER_NULL);
                final int taskId = intent.getIntExtra(EXTRA_TASK_ID, INVALID_TASK_ID);
                final int layout = intent.getIntExtra(EXTRA_THIRD_LAYOUT,
                        PenguinThirdPane.LAYOUT_ONE_TWO);
                if (taskId == INVALID_TASK_ID && (cn == null || user == UserHandle.USER_NULL)) {
                    return;
                }
                mMainExecutor.execute(() -> addThirdWhenReady(cn, user, taskId, layout, 0));
            }
        }, new android.content.IntentFilter(ACTION_ADD_THIRD_APP), SENDER_PERMISSION,
                null /* scheduler */, Context.RECEIVER_EXPORTED);
    }

    private void addThirdWhenReady(ComponentName cn, int user, int taskId, int layout,
            int tries) {
        final PenguinThirdPane third = mCoordinator.getThirdPane();
        if (taskId != INVALID_TASK_ID && mCoordinator.hasThirdPane() && third != null
                && third.getTopTaskId() == taskId) {
            // The pair comes back from recents at its default split.
            applyLayoutWhenShown(layout, 0);
            return;
        }
        if (!mCoordinator.canAddThirdPane()) {
            if (tries < THIRD_APP_TRIES) {
                mMainExecutor.executeDelayed(
                        () -> addThirdWhenReady(cn, user, taskId, layout, tries + 1),
                        THIRD_APP_RETRY_MS);
            } else {
                Log.w(TAG, "addThirdApp: split screen never took a third app for "
                        + (cn != null ? cn : taskId));
            }
            return;
        }
        if (taskId != INVALID_TASK_ID) {
            if (mCoordinator.addThirdPaneApp(taskId, null /* intent */, null /* base */)) {
                applyLayoutWhenShown(layout, 0);
            }
            return;
        }
        final PendingIntent intent = PendingIntent.getActivityAsUser(mContext,
                0 /* requestCode */,
                Intent.makeMainActivity(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT,
                null /* options */, UserHandle.of(user));
        if (mCoordinator.addThirdPaneApp(INVALID_TASK_ID, intent, null /* base */)) {
            applyLayoutWhenShown(layout, 0);
        }
    }

    private void applyLayoutWhenShown(int layout, int tries) {
        if (mCoordinator.hasThirdPane()) {
            mCoordinator.setThirdPaneLayout(layout);
        } else if (tries < THIRD_APP_TRIES) {
            mMainExecutor.executeDelayed(() -> applyLayoutWhenShown(layout, tries + 1),
                    THIRD_APP_RETRY_MS);
        }
    }

    private RunningTaskInfo topTask(StageTaskListener stage) {
        final int taskId = stage != null ? stage.getTopVisibleChildTaskId() : INVALID_TASK_ID;
        return taskId == INVALID_TASK_ID ? null : mTaskOrganizer.getRunningTaskInfo(taskId);
    }

    private static ComponentName component(TaskInfo task) {
        if (task.baseIntent != null && task.baseIntent.getComponent() != null) {
            return task.baseIntent.getComponent();
        }
        return task.realActivity;
    }

    /** Closes an open pane menu, e.g. when split screen goes away under it. */
    void dismissMenu() {
        mMainExecutor.execute(this::closeMenu);
    }

    private void closeMenu() {
        if (mMenu != null) {
            mMenu.close();
            mMenu = null;
        }
    }

    private Rect stable(Handle handle) {
        final Rect stable = new Rect();
        final DisplayLayout layout =
                mDisplayController.getDisplayLayout(handle.mStage.mRootTaskInfo.displayId);
        if (layout != null) {
            layout.getStableBounds(stable);
        } else {
            stable.set(handle.mPane);
        }
        return stable;
    }

    private void showMenu(Handle handle, List<PenguinFloatMenu.Item> items) {
        closeMenu();
        mMenu = PenguinFloatMenu.forItems(mContext, items);
        mMenu.showBelow(handle.mPane.centerX(),
                handle.mPane.top + handle.mTop + captionHeight(), stable(handle));
    }

    private void showAppMenu(Handle handle) {
        if (handle.mStage.mRootTaskInfo == null) return;
        final int taskId = handle.mStage.getTopVisibleChildTaskId();
        if (taskId == INVALID_TASK_ID) return;
        final PenguinThirdPane third = mCoordinator.getThirdPane();
        if (third != null && handle.mStage == third.mStage) {
            showThirdMenu(handle, taskId);
            return;
        }
        final boolean topLeft = mCoordinator.getTopLeftStage() == handle.mStage;
        final StageTaskListener other = topLeft
                ? mCoordinator.getBottomRightStage() : mCoordinator.getTopLeftStage();
        final DisplayLayout display =
                mDisplayController.getDisplayLayout(handle.mStage.mRootTaskInfo.displayId);
        final boolean expanded = display != null && other != null && other.mRootTaskInfo != null
                && isExpanded(
                handle.mStage.mRootTaskInfo.configuration.windowConfiguration.getBounds(),
                other.mRootTaskInfo.configuration.windowConfiguration.getBounds(),
                new Rect(0, 0, display.width(), display.height()),
                Math.round(24 * mContext.getResources().getDisplayMetrics().density));
        final boolean threeApps = mCoordinator.hasThirdPane();
        final List<PenguinFloatMenu.Item> items = new ArrayList<>();
        items.add(new PenguinFloatMenu.Item(R.drawable.penguin_float_ic_fullscreen,
                mContext.getText(R.string.penguin_float_fullscreen),
                () -> mCoordinator.dismissSplitScreen(taskId, EXIT_REASON_FULLSCREEN_REQUEST)));
        items.add(new PenguinFloatMenu.Item(R.drawable.penguin_split_ic_float,
                mContext.getText(R.string.penguin_split_float),
                () -> toFloat(handle, taskId)));
        if (!threeApps) {
            items.add(new PenguinFloatMenu.Item(expanded ? R.drawable.penguin_split_ic_shrink
                    : R.drawable.penguin_split_ic_expand,
                    mContext.getText(expanded ? R.string.penguin_split_shrink
                            : R.string.penguin_split_expand),
                    () -> mCoordinator.setSplitSideExpanded(topLeft, !expanded)));
        }
        items.add(new PenguinFloatMenu.Item(R.drawable.penguin_split_ic_switch,
                mContext.getText(R.string.penguin_split_switch),
                () -> showSwitchMenu(handle, taskId, topLeft)));
        items.add(new PenguinFloatMenu.Item(R.drawable.penguin_split_ic_swap,
                mContext.getText(R.string.penguin_split_swap_with),
                () -> showSwapMenu(handle, taskId)));
        if (mCoordinator.canAddThirdPane()) {
            items.add(new PenguinFloatMenu.Item(R.drawable.penguin_split_ic_add,
                    mContext.getText(R.string.penguin_split_add_app),
                    () -> showAddMenu(handle)));
        }
        if (threeApps) {
            items.add(new PenguinFloatMenu.Item(R.drawable.penguin_split_ic_layout,
                    mContext.getText(R.string.penguin_split_layout),
                    () -> showLayoutMenu(handle)));
        }
        items.add(new PenguinFloatMenu.Item(R.drawable.penguin_float_ic_close,
                mContext.getText(R.string.penguin_float_close),
                () -> mCoordinator.closeTask(taskId)));
        showMenu(handle, items);
    }

    private void showThirdMenu(Handle handle, int taskId) {
        final List<PenguinFloatMenu.Item> items = new ArrayList<>();
        items.add(new PenguinFloatMenu.Item(R.drawable.penguin_float_ic_fullscreen,
                mContext.getText(R.string.penguin_float_fullscreen), () -> {
                    final RunningTaskInfo task = mTaskOrganizer.getRunningTaskInfo(taskId);
                    if (task != null) mCoordinator.moveThirdPaneTaskOut(task, null);
                }));
        items.add(new PenguinFloatMenu.Item(R.drawable.penguin_split_ic_float,
                mContext.getText(R.string.penguin_split_float),
                () -> toFloat(handle, taskId)));
        items.add(new PenguinFloatMenu.Item(R.drawable.penguin_split_ic_switch,
                mContext.getText(R.string.penguin_split_switch),
                () -> showAppGrid(handle, taskId, app -> addThird(app))));
        items.add(new PenguinFloatMenu.Item(R.drawable.penguin_split_ic_swap,
                mContext.getText(R.string.penguin_split_swap_with),
                () -> showSwapMenu(handle, taskId)));
        items.add(new PenguinFloatMenu.Item(R.drawable.penguin_split_ic_layout,
                mContext.getText(R.string.penguin_split_layout),
                () -> showLayoutMenu(handle)));
        items.add(new PenguinFloatMenu.Item(R.drawable.penguin_float_ic_close,
                mContext.getText(R.string.penguin_float_close),
                () -> mCoordinator.closeTask(taskId)));
        showMenu(handle, items);
    }

    private void showSwapMenu(Handle handle, int taskId) {
        final List<RunningTaskInfo> others = new ArrayList<>();
        for (int id : splitTaskIds()) {
            if (id == taskId) continue;
            final RunningTaskInfo task = mTaskOrganizer.getRunningTaskInfo(id);
            if (task != null) others.add(task);
        }
        if (others.isEmpty()) return;
        final PackageManager pm = mContext.getPackageManager();
        AsyncTask.THREAD_POOL_EXECUTOR.execute(() -> {
            final List<PenguinFloatMenu.Item> items = new ArrayList<>();
            for (RunningTaskInfo task : others) {
                final ComponentName cn = component(task);
                if (cn == null) continue;
                CharSequence label = cn.getPackageName();
                Drawable icon = null;
                try {
                    final ApplicationInfo info = pm.getApplicationInfoAsUser(
                            cn.getPackageName(), 0 /* flags */, task.userId);
                    label = pm.getApplicationLabel(info);
                    icon = pm.getApplicationIcon(info);
                } catch (PackageManager.NameNotFoundException e) {
                    Log.w(TAG, "showSwapMenu: no app info for " + cn);
                }
                final int otherId = task.taskId;
                final Runnable swap = () -> mCoordinator.swapSplitTasks(taskId, otherId);
                items.add(icon != null ? new PenguinFloatMenu.Item(icon, label, swap)
                        : new PenguinFloatMenu.Item(R.drawable.penguin_split_ic_swap, label,
                                swap));
            }
            mMainExecutor.execute(() -> {
                if (!items.isEmpty()) showMenu(handle, items);
            });
        });
    }

    private List<Integer> splitTaskIds() {
        final List<Integer> ids = new ArrayList<>();
        for (StageTaskListener stage : new StageTaskListener[] {mCoordinator.getTopLeftStage(),
                mCoordinator.getBottomRightStage(), mCoordinator.getThirdPane() != null
                        ? mCoordinator.getThirdPane().mStage : null}) {
            final int id = stage != null ? stage.getTopVisibleChildTaskId() : INVALID_TASK_ID;
            if (id != INVALID_TASK_ID) ids.add(id);
        }
        return ids;
    }

    private void showAddMenu(Handle handle) {
        showAppGrid(handle, INVALID_TASK_ID, this::addThird);
    }

    private void addThird(AppEntry app) {
        PendingIntent intent = null;
        if (app.mTaskId == INVALID_TASK_ID) {
            intent = PendingIntent.getActivityAsUser(mContext, 0 /* requestCode */,
                    Intent.makeMainActivity(app.mComponent).addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK
                                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT,
                    null /* options */, app.mUser);
        }
        mCoordinator.addThirdPaneApp(app.mTaskId, intent, null /* base */);
    }

    private void showLayoutMenu(Handle handle) {
        final DisplayLayout display =
                mDisplayController.getDisplayLayout(handle.mStage.mRootTaskInfo.displayId);
        final boolean landscape = display != null && display.width() > display.height();
        final List<PenguinFloatMenu.Item> items = new ArrayList<>();
        items.add(layoutItem(PenguinThirdPane.LAYOUT_ROW, landscape
                ? R.drawable.penguin_split_ic_layout_columns
                : R.drawable.penguin_split_ic_layout_rows,
                R.string.penguin_split_layout_row));
        items.add(layoutItem(PenguinThirdPane.LAYOUT_ONE_TWO, landscape
                ? R.drawable.penguin_split_ic_layout_left_one
                : R.drawable.penguin_split_ic_layout_top_one,
                landscape ? R.string.penguin_split_layout_left_one
                        : R.string.penguin_split_layout_top_one));
        items.add(layoutItem(PenguinThirdPane.LAYOUT_TWO_ONE, landscape
                ? R.drawable.penguin_split_ic_layout_right_one
                : R.drawable.penguin_split_ic_layout_bottom_one,
                landscape ? R.string.penguin_split_layout_right_one
                        : R.string.penguin_split_layout_bottom_one));
        showMenu(handle, items);
    }

    private PenguinFloatMenu.Item layoutItem(int layout, int icon, int label) {
        return new PenguinFloatMenu.Item(icon, mContext.getText(label),
                () -> mCoordinator.setThirdPaneLayout(layout));
    }

    /**
     * Whether the pane {@code mine} has the larger share of {@code screen} than {@code other}.
     * An expanded split keeps the shrunk stage at full size, partly off screen, so only the
     * on-screen parts are compared.
     */
    @VisibleForTesting
    static boolean isExpanded(Rect mine, Rect other, Rect screen, int slack) {
        final Rect a = new Rect(mine);
        final Rect b = new Rect(other);
        if (!a.intersect(screen)) a.setEmpty();
        if (!b.intersect(screen)) b.setEmpty();
        final boolean leftRight = mine.top == other.top;
        final int sa = leftRight ? a.width() : a.height();
        final int sb = leftRight ? b.width() : b.height();
        return sa - sb > slack;
    }

    /** The app leaves split screen as a floating window over the other one. */
    private void toFloat(Handle handle, int taskId) {
        final DisplayLayout layout =
                mDisplayController.getDisplayLayout(handle.mStage.mRootTaskInfo.displayId);
        if (layout == null) return;
        mCoordinator.moveSplitTaskToFloat(taskId,
                PenguinFloatLayout.floatFromSplit(layout, handle.mPane));
    }

    /** Offers every app to put in place of the app in this pane, loaded off this thread. */
    private void showSwitchMenu(Handle handle, int taskId, boolean topLeft) {
        final int position = topLeft ? SPLIT_POSITION_TOP_OR_LEFT
                : SPLIT_POSITION_BOTTOM_OR_RIGHT;
        final int displayId = handle.mStage.mRootTaskInfo.displayId;
        showAppGrid(handle, taskId, app -> switchTo(app, position, displayId));
    }

    /** Shows the apps not in split screen yet. */
    private void showAppGrid(Handle handle, int taskId, Consumer<AppEntry> onPick) {
        final List<Integer> shown = splitTaskIds();
        final List<String> shownApps = new ArrayList<>();
        for (int id : shown) {
            final RunningTaskInfo task = mTaskOrganizer.getRunningTaskInfo(id);
            final ComponentName cn = task != null ? component(task) : null;
            if (cn != null) shownApps.add(cn.getPackageName());
        }
        final float density = mContext.getResources().getDisplayMetrics().density;
        AsyncTask.THREAD_POOL_EXECUTOR.execute(() -> {
            final List<AppEntry> apps = loadApps(shownApps, shown, density);
            mMainExecutor.execute(() -> {
                if (apps.isEmpty()) {
                    Toast.makeText(mContext, R.string.penguin_split_no_apps,
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                final List<PenguinFloatMenu.Item> items = new ArrayList<>();
                for (AppEntry app : apps) {
                    items.add(new PenguinFloatMenu.Item(app.mIcon, app.mLabel,
                            () -> onPick.accept(app)));
                }
                closeMenu();
                mMenu = PenguinFloatMenu.forGrid(mContext, items);
                mMenu.showBelow(handle.mPane.centerX(),
                        handle.mPane.top + handle.mTop + captionHeight(), stable(handle));
            });
        });
    }

    /** An app to switch to: its running task if it has one, else its launcher activity. */
    private static final class AppEntry {
        final ComponentName mComponent;
        final UserHandle mUser;
        final CharSequence mLabel;
        final Drawable mIcon;
        int mTaskId = INVALID_TASK_ID;

        AppEntry(ComponentName component, UserHandle user, CharSequence label, Drawable icon) {
            mComponent = component;
            mUser = user;
            mLabel = label;
            mIcon = icon;
        }
    }

    private List<AppEntry> loadApps(List<String> shownApps, List<Integer> shown,
            float density) {
        final LauncherApps launcherApps = mContext.getSystemService(LauncherApps.class);
        final UserManager userManager = mContext.getSystemService(UserManager.class);
        final List<AppEntry> out = new ArrayList<>();
        final int dpi = Math.round(density * 160);
        for (UserHandle user : userManager.getUserProfiles()) {
            for (LauncherActivityInfo info : launcherApps.getActivityList(null, user)) {
                final ComponentName cn = info.getComponentName();
                if (user.getIdentifier() == ActivityManager.getCurrentUser()
                        && shownApps.contains(cn.getPackageName())) {
                    continue;
                }
                out.add(new AppEntry(cn, user, info.getLabel(), info.getBadgedIcon(dpi)));
            }
        }
        final Collator collator = Collator.getInstance();
        out.sort((a, b) -> collator.compare(String.valueOf(a.mLabel), String.valueOf(b.mLabel)));
        // Apps already running come back as they were instead of starting again.
        final List<ActivityManager.RecentTaskInfo> recents = ActivityTaskManager.getInstance()
                .getRecentTasks(64, ActivityManager.RECENT_IGNORE_UNAVAILABLE,
                        ActivityManager.getCurrentUser());
        for (ActivityManager.RecentTaskInfo task : recents) {
            if (shown.contains(task.taskId)) continue;
            if (task.getActivityType() != ACTIVITY_TYPE_STANDARD || !task.supportsMultiWindow) {
                continue;
            }
            final ComponentName cn = component(task);
            if (cn == null) continue;
            for (AppEntry app : out) {
                if (app.mTaskId == INVALID_TASK_ID && app.mUser.getIdentifier() == task.userId
                        && app.mComponent.getPackageName().equals(cn.getPackageName())) {
                    app.mTaskId = task.taskId;
                    break;
                }
            }
        }
        return out;
    }

    private void switchTo(AppEntry app, int position, int displayId) {
        if (app.mTaskId != INVALID_TASK_ID) {
            mCoordinator.startTask(app.mTaskId, position, null /* options */,
                    null /* hideTaskToken */, SPLIT_INDEX_UNDEFINED);
            return;
        }
        final Intent intent = Intent.makeMainActivity(app.mComponent)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        final PendingIntent pi = PendingIntent.getActivityAsUser(mContext, 0 /* requestCode */,
                intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT,
                null /* options */, app.mUser);
        mCoordinator.startIntent(pi, null /* fillInIntent */, position, null /* options */,
                null /* hideTaskToken */, null /* transaction */, SPLIT_INDEX_UNDEFINED,
                displayId);
    }

    /** The "..." handle of one pane, in a window on top of the pane's apps. */
    private final class Handle extends WindowlessWindowManager {
        final StageTaskListener mStage;
        final Rect mPane = new Rect();
        int mTop;
        int mWidth;
        float mDensity;
        SurfaceControl mHostLeash;
        SurfaceControl mLeash;
        SurfaceControlViewHost mViewHost;

        Handle(StageTaskListener stage) {
            super(mContext.getResources().getConfiguration(), null /* rootSurface */,
                    null /* hostInputToken */);
            mStage = stage;
        }

        @Override
        protected SurfaceControl getParentSurface(IWindow window,
                WindowManager.LayoutParams attrs) {
            mLeash = new SurfaceControl.Builder()
                    .setContainerLayer()
                    .setName(TAG)
                    .setHidden(true)
                    .setParent(mHostLeash)
                    .setCallsite("PenguinSplitPanes.Handle")
                    .build();
            return mLeash;
        }

        void inflate(float density) {
            mHostLeash = mStage.mRootLeash;
            mDensity = density;
            final Context context = mContext.createWindowContext(mContext.getDisplay(),
                    TYPE_APPLICATION_OVERLAY, null /* options */);
            mViewHost = new SurfaceControlViewHost(context, context.getDisplay(), this, TAG);
            mWidth = Math.round(HANDLE_WIDTH_DP * density);
            final DotsView dots = new DotsView(context, density);
            dots.setContentDescription(context.getString(R.string.penguin_split_menu));
            dots.setOnClickListener(v -> showAppMenu(this));
            final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(mWidth,
                    captionHeight(), TYPE_APPLICATION_OVERLAY,
                    FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT);
            lp.token = new Binder();
            lp.setTitle(TAG);
            lp.privateFlags |= PRIVATE_FLAG_NO_MOVE_ANIMATION | PRIVATE_FLAG_TRUSTED_OVERLAY;
            mViewHost.setView(dots, lp);
        }

        void release(SurfaceControl.Transaction t) {
            if (mViewHost != null) {
                mViewHost.release();
                mViewHost = null;
            }
            if (mLeash != null) {
                t.remove(mLeash);
                mLeash = null;
            }
            mHostLeash = null;
        }
    }

    /** Three grey dots, dimmed while pressed. */
    private static final class DotsView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float mRadius;
        private final float mGap;

        DotsView(Context context, float density) {
            super(context);
            mRadius = 2f * density;
            mGap = 7f * density;
            mPaint.setColor(0xFF9A9A9A);
            setClickable(true);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            final float cx = getWidth() / 2f;
            final float cy = getHeight() / 2f;
            for (int i = -1; i <= 1; i++) {
                canvas.drawCircle(cx + i * mGap, cy, mRadius, mPaint);
            }
        }

        @Override
        protected void drawableStateChanged() {
            super.drawableStateChanged();
            setAlpha(isPressed() ? 0.5f : 1f);
        }
    }
}
