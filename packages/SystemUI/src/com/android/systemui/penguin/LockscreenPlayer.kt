/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.penguin

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.android.systemui.media.remedia.ui.compose.MediaUiBehavior
import com.android.systemui.media.remedia.ui.viewmodel.MediaViewModel

interface LockscreenPlayer {
    val isEnabled: Boolean

    val expansion: Float

    /** How far the player's large artwork covers the wallpaper, 0 to 1. */
    val artCover: Float
        get() = 0f

    /** How far the player card and notifications have folded into the now bar, 0 to 1. */
    val nowBarFraction: Float

    /** Whether the player can fold, with the notifications, into the now bar right now. */
    val canFoldIntoNowBar: Boolean
        get() = false

    fun foldIntoNowBar() {}

    /** How far the now bar covers the indication text it shows in place of, 0 to 1. */
    val nowBarCover: Float

    fun setDozing(dozing: Boolean)

    /** The now bar shows the notifications on the ambient display, in place of their icon row. */
    val replacesAodIcons: Boolean

    /** Whether the collapsed player sits directly below the clock instead of above the lock icon. */
    val playerAtTop: Boolean
        get() = false

    /** Keeps the playing media for the now bar on the ambient display, where the card is hidden. */
    @Composable
    fun DozingMedia(viewModelFactory: MediaViewModel.Factory, behavior: MediaUiBehavior)

    @Composable fun ObserveSettings()

    /** [present] stays set on the ambient display, where the card is not [visible]. */
    fun setMediaVisible(visible: Boolean, present: Boolean)

    @Composable
    fun Card(
        viewModelFactory: MediaViewModel.Factory,
        behavior: MediaUiBehavior,
        modifier: Modifier,
    )

    /**
     * The same player card in the notification shade, without the lock screen's expansion and
     * folding.
     */
    @Composable
    fun ShadeCard(
        viewModelFactory: MediaViewModel.Factory,
        behavior: MediaUiBehavior,
        modifier: Modifier,
    )

    @Composable
    fun ExpandedArt(
        alpha: () -> Float,
        covered: () -> Float,
        unlocking: () -> Float,
        cardAlpha: () -> Float,
    )

    @Composable
    fun ColumnScope.SmallClockColumn(
        notificationsActive: Boolean,
        customClock: Boolean,
        clock: @Composable () -> Unit,
        media: @Composable ColumnScope.() -> Unit,
        notifications: @Composable (Modifier) -> Unit,
    )

    @Composable fun NowBar(modifier: Modifier)

    @Composable fun AmbientNotificationPulse(pulse: NowBarStack.AmbientPulse, modifier: Modifier) {}

    /** Touch handling over the folded artwork, which is drawn behind the lock screen. */
    @Composable fun ArtGestures()
}
