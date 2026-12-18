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
import android.view.SurfaceControl;

import com.android.wm.shell.freeform.FreeformTaskTransitionStarter;
import com.android.wm.shell.shared.desktopmode.DesktopState;
import com.android.wm.shell.splitscreen.SplitScreenController;

public class PenguinFloatDecorViewModel implements WindowDecorViewModel {

    private final WindowDecorViewModel mDesktop;
    private final CaptionWindowDecorViewModel mFloat;
    private final DesktopState mDesktopState;

    public PenguinFloatDecorViewModel(WindowDecorViewModel desktop,
            CaptionWindowDecorViewModel floating, DesktopState desktopState) {
        mDesktop = desktop;
        mFloat = floating;
        mDesktopState = desktopState;
    }

    private boolean isFloating(RunningTaskInfo taskInfo) {
        return taskInfo.isFreeform()
                && !mDesktopState.isDesktopModeSupportedOnDisplay(taskInfo.displayId);
    }

    private boolean ownedByFloat(RunningTaskInfo taskInfo) {
        return isFloating(taskInfo) || mFloat.hasDecoration(taskInfo.taskId);
    }

    @Override
    public void setFreeformTaskTransitionStarter(FreeformTaskTransitionStarter starter) {
        mDesktop.setFreeformTaskTransitionStarter(starter);
        mFloat.setFreeformTaskTransitionStarter(starter);
    }

    @Override
    public void setSplitScreenController(SplitScreenController splitScreenController) {
        mDesktop.setSplitScreenController(splitScreenController);
        mFloat.setSplitScreenController(splitScreenController);
    }

    @Override
    public boolean onTaskOpening(RunningTaskInfo taskInfo, SurfaceControl taskSurface,
            SurfaceControl.Transaction startT, SurfaceControl.Transaction finishT) {
        if (isFloating(taskInfo)) {
            mDesktop.destroyWindowDecoration(taskInfo);
            return mFloat.onTaskOpening(taskInfo, taskSurface, startT, finishT);
        }
        return mDesktop.onTaskOpening(taskInfo, taskSurface, startT, finishT);
    }

    @Override
    public void onTaskInfoChanged(RunningTaskInfo taskInfo) {
        if (ownedByFloat(taskInfo)) {
            mFloat.onTaskInfoChanged(taskInfo);
            if (isFloating(taskInfo)) return;
        }
        mDesktop.onTaskInfoChanged(taskInfo);
    }

    @Override
    public void onTaskVanished(RunningTaskInfo taskInfo) {
        mFloat.onTaskVanished(taskInfo);
        mDesktop.onTaskVanished(taskInfo);
    }

    @Override
    public void onTaskChanging(RunningTaskInfo taskInfo, SurfaceControl taskSurface,
            SurfaceControl.Transaction startT, SurfaceControl.Transaction finishT) {
        if (ownedByFloat(taskInfo)) {
            mFloat.onTaskChanging(taskInfo, taskSurface, startT, finishT);
            if (isFloating(taskInfo)) {
                mDesktop.destroyWindowDecoration(taskInfo);
                return;
            }
        }
        mDesktop.onTaskChanging(taskInfo, taskSurface, startT, finishT);
    }

    @Override
    public void onTaskClosing(RunningTaskInfo taskInfo, SurfaceControl.Transaction startT,
            SurfaceControl.Transaction finishT) {
        if (mFloat.hasDecoration(taskInfo.taskId)) {
            mFloat.onTaskClosing(taskInfo, startT, finishT);
            return;
        }
        mDesktop.onTaskClosing(taskInfo, startT, finishT);
    }

    @Override
    public void destroyWindowDecoration(RunningTaskInfo taskInfo) {
        mFloat.destroyWindowDecoration(taskInfo);
        mDesktop.destroyWindowDecoration(taskInfo);
    }
}
