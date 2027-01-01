/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.notification.icon.domain.interactor

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** How many notification icons the user wants in the status bar, and whose come first. */
data class StatusBarIconChoices(val limit: Int, val important: Set<String>) {
    fun isImportant(notifKey: String): Boolean =
        important.isNotEmpty() && notifKey.split('|').getOrNull(1) in important

    companion object {
        /** The most icons to show; 0 for as many as fit. */
        const val LIMIT = "status_bar_notification_icon_limit"

        /** Written here for Settings: how many icons fit next to a dot in portrait. */
        const val FIT = "status_bar_notification_icon_fit"

        /** Packages, separated by commas. */
        const val IMPORTANT = "status_bar_important_apps"

        fun read(context: Context): StatusBarIconChoices {
            val resolver = context.contentResolver
            return StatusBarIconChoices(
                Settings.System.getIntForUser(resolver, LIMIT, 0, UserHandle.USER_CURRENT),
                Settings.System.getStringForUser(resolver, IMPORTANT, UserHandle.USER_CURRENT)
                    .orEmpty()
                    .split(',')
                    .filterTo(mutableSetOf()) { it.isNotBlank() },
            )
        }

        fun observe(context: Context): Flow<StatusBarIconChoices> = callbackFlow {
            val observer =
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        trySend(read(context))
                    }
                }
            for (key in listOf(LIMIT, IMPORTANT)) {
                context.contentResolver.registerContentObserver(
                    Settings.System.getUriFor(key),
                    false,
                    observer,
                    UserHandle.USER_ALL,
                )
            }
            trySend(read(context))
            awaitClose { context.contentResolver.unregisterContentObserver(observer) }
        }
    }
}
