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

package com.android.systemui.statusbar.notification.icon.ui.viewbinder

import android.os.UserHandle
import android.provider.Settings
import android.view.Display
import android.view.View
import androidx.lifecycle.lifecycleScope
import com.android.app.displaylib.PerDisplayRepository
import com.android.app.tracing.traceSection
import com.android.systemui.common.ui.ConfigurationState
import com.android.systemui.display.dagger.SystemUIDisplaySubcomponent
import com.android.systemui.lifecycle.repeatWhenAttached
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.collection.NotifPipeline
import com.android.systemui.statusbar.notification.icon.domain.interactor.StatusBarIconChoices
import com.android.systemui.statusbar.notification.icon.ui.viewbinder.NotificationIconContainerViewBinder.IconViewStore
import com.android.systemui.statusbar.notification.icon.ui.viewmodel.NotificationIconContainerStatusBarViewModel
import com.android.systemui.statusbar.phone.NotificationIconContainer
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Binds a [NotificationIconContainer] to a [NotificationIconContainerStatusBarViewModel]. */
class NotificationIconContainerStatusBarViewBinder
@Inject
constructor(
    private val viewModel: NotificationIconContainerStatusBarViewModel,
    private val perDisplaySubcomponentRepository: PerDisplayRepository<SystemUIDisplaySubcomponent>,
    private val failureTracker: StatusBarIconViewBindingFailureTracker,
    private val defaultDisplayViewStore: StatusBarNotificationIconViewStore,
    private val connectedDisplaysViewStoreFactory:
        ConnectedDisplaysStatusBarNotificationIconViewStore.Factory,
) {

    fun bindWhileAttached(view: NotificationIconContainer, displayId: Int): DisposableHandle {
        return traceSection("NICStatusBar#bindWhileAttached") {
            view.repeatWhenAttached {
                val viewStore =
                    if (displayId == Display.DEFAULT_DISPLAY) {
                        defaultDisplayViewStore
                    } else {
                        connectedDisplaysViewStoreFactory.create(displayId = displayId).also {
                            lifecycleScope.launch { it.activate() }
                        }
                    }
                val displaySubcomponent =
                    perDisplaySubcomponentRepository[displayId]
                        ?: perDisplaySubcomponentRepository[Display.DEFAULT_DISPLAY]!!
                val configurationState: ConfigurationState = displaySubcomponent.configurationState
                val systemBarUtilsState = displaySubcomponent.systemBarUtilsState
                if (displayId == Display.DEFAULT_DISPLAY) {
                    lifecycleScope.launch { publishFit(view) }
                }
                lifecycleScope.launch {
                    NotificationIconContainerViewBinder.bind(
                        displayId = displayId,
                        view = view,
                        viewModel = viewModel,
                        configuration = configurationState,
                        systemBarUtilsState = systemBarUtilsState,
                        failureTracker = failureTracker,
                        viewStore = viewStore,
                    )
                }
            }
        }
    }
}

/** Keeps the number of icons that have room up to date for the slider in Settings. */
private suspend fun publishFit(view: NotificationIconContainer) = coroutineScope {
    val side = view.sideContainer() ?: return@coroutineScope
    var published = 0
    val listener =
        View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val fit = view.fitIn(side)
            if (fit > 0 && fit != published) {
                published = fit
                launch(Dispatchers.IO) {
                    Settings.System.putIntForUser(
                        view.context.contentResolver,
                        StatusBarIconChoices.FIT,
                        fit,
                        UserHandle.USER_CURRENT,
                    )
                }
            }
        }
    side.addOnLayoutChangeListener(listener)
    view.addOnLayoutChangeListener(listener)
    try {
        awaitCancellation()
    } finally {
        side.removeOnLayoutChangeListener(listener)
        view.removeOnLayoutChangeListener(listener)
    }
}

private fun View.sideContainer(): View? {
    var at = parent as? View
    while (at != null && at.id != R.id.status_bar_start_side_container) at = at.parent as? View
    return at
}

/** Icons with room beside the dot for the others; 0 in landscape or before there are any. */
private fun NotificationIconContainer.fitIn(side: View): Int {
    val bounds = resources.configuration.windowConfiguration.maxBounds
    if (iconSize <= 0 || bounds.width() > bounds.height()) return 0
    var before = 0
    var at: View = this
    while (at !== side) {
        before += if (isLayoutRtl) (at.parent as View).width - at.right else at.left
        at = at.parent as View
    }
    val room = side.width - side.paddingLeft - side.paddingRight - before
    return (room / iconSize - 1)
        .coerceIn(1, resources.getInteger(R.integer.max_notif_static_icons))
}

/** [IconViewStore] for the status bar. */
class StatusBarNotificationIconViewStore @Inject constructor(notifPipeline: NotifPipeline) :
    IconViewStore by (notifPipeline.iconViewStoreBy { it.statusBarIcon })
