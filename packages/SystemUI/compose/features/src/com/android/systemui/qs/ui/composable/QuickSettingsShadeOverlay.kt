/*
 * Copyright (C) 2024 The Android Open Source Project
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

package com.android.systemui.qs.ui.composable

import com.android.compose.modifiers.padding as dynamicPadding
import android.media.AudioManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onLayoutRectChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.compose.PlatformSliderDefaults
import com.android.systemui.penguin.isPullingOverlay
import com.android.systemui.common.shared.colors.SystemUISliderColors
import com.android.systemui.penguin.CosFeature
import com.android.systemui.penguin.CosShadeSwitch
import com.android.systemui.penguin.rememberCosFeature
import com.android.systemui.qs.shared.style.LiquidGlassBrightness
import com.android.systemui.qs.shared.style.LiquidGlassControl
import com.android.systemui.qs.shared.style.LiquidGlassVolume
import com.android.systemui.qs.shared.style.liquidGlassOn
import com.android.compose.animation.scene.ContentScope
import com.android.compose.animation.scene.ElementKey
import com.android.compose.animation.scene.UserAction
import com.android.compose.animation.scene.UserActionResult
import com.android.compose.animation.scene.content.state.TransitionState
import com.android.compose.gesture.gesturesDisabled
import com.android.compose.lifecycle.DisposableEffectWithLifecycle
import com.android.compose.lifecycle.LaunchedEffectWithLifecycle
import com.android.compose.modifiers.thenIf
import com.android.systemui.blur.ui.composable.blur
import com.android.systemui.brightness.ui.compose.BrightnessSliderContainer
import com.android.systemui.brightness.ui.compose.BrightnessSliderDimensions
import com.android.systemui.brightness.ui.compose.ContainerColors
import com.android.systemui.compose.modifiers.sysuiResTag
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.development.ui.compose.BuildNumber
import com.android.systemui.development.ui.viewmodel.BuildNumberViewModel
import com.android.systemui.lifecycle.rememberViewModel
import com.android.systemui.media.remedia.ui.compose.Media
import com.android.systemui.media.remedia.ui.compose.MediaPresentationStyle
import com.android.systemui.notifications.ui.composable.SnoozableHeadsUpNotificationPlaceholder
import com.android.systemui.qs.composefragment.ui.GridAnchor
import com.android.systemui.qs.flags.QsDetailedView
import com.android.systemui.qs.panels.ui.compose.EditMode
import com.android.systemui.qs.panels.ui.compose.TileDetails
import com.android.systemui.qs.panels.ui.compose.TileGrid
import com.android.systemui.qs.panels.ui.compose.toolbar.Toolbar
import com.android.systemui.qs.panels.ui.viewmodel.toolbar.ToolbarViewModel
import com.android.systemui.qs.tiles.dialog.AudioDetailsViewModel
import com.android.systemui.qs.ui.composable.QuickSettingsShade.systemGestureExclusionInShade
import com.android.systemui.qs.ui.viewmodel.QuickSettingsContainerViewModel
import com.android.systemui.penguin.QsPanelsHost
import com.android.systemui.penguin.LocalQsPanels
import com.android.systemui.qs.ui.viewmodel.QuickSettingsShadeOverlayActionsViewModel
import com.android.systemui.qs.ui.viewmodel.QuickSettingsShadeOverlayContentViewModel
import com.android.systemui.res.R
import com.android.systemui.scene.shared.model.Overlays
import com.android.systemui.scene.shared.model.Scenes
import com.android.systemui.scene.ui.composable.LocalSceneContainerPreloadedResources
import com.android.systemui.scene.ui.composable.Overlay
import com.android.systemui.shade.ui.composable.ChipHighlightModel
import com.android.systemui.shade.ui.composable.CosTileTipHeader
import com.android.systemui.shade.ui.composable.OverlayShade
import com.android.systemui.shade.ui.composable.isLandscapeSplitShade
import com.android.systemui.shade.ui.composable.OverlayShadeHeader
import com.android.systemui.shade.ui.composable.QuickSettingsOverlayHeader
import com.android.systemui.shade.ui.composable.QuickSettingsOverlayPrivacyChip
import com.android.systemui.statusbar.notification.stack.shared.model.ShadeScrimBounds
import com.android.systemui.statusbar.notification.stack.shared.model.ShadeScrimShape
import com.android.systemui.statusbar.notification.stack.ui.view.NotificationScrollView
import com.android.systemui.statusbar.notification.stack.ui.viewmodel.NotificationsPlaceholderViewModel
import com.android.systemui.volume.panel.component.volume.slider.ui.viewmodel.AudioStreamSliderViewModel
import com.android.systemui.volume.panel.component.volume.ui.composable.VolumeSlider
import com.android.systemui.volume.panel.component.volume.ui.composable.VolumeSliderDimensions
import dagger.Lazy
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.Flow

@SysUISingleton
class QuickSettingsShadeOverlay
@Inject
constructor(
    private val actionsViewModelFactory: QuickSettingsShadeOverlayActionsViewModel.Factory,
    private val contentViewModelFactory: QuickSettingsShadeOverlayContentViewModel.Factory,
    private val quickSettingsContainerViewModelFactory: QuickSettingsContainerViewModel.Factory,
    private val notificationStackScrollView: Lazy<NotificationScrollView>,
    private val notificationsPlaceholderViewModelFactory: NotificationsPlaceholderViewModel.Factory,
) : Overlay {

    override val key = Overlays.QuickSettingsShade

    private val actionsViewModel: QuickSettingsShadeOverlayActionsViewModel by lazy {
        actionsViewModelFactory.create()
    }

    override val userActions: Flow<Map<UserAction, UserActionResult>> = actionsViewModel.actions

    override val alwaysCompose: Boolean = true

    override suspend fun activate(): Nothing {
        actionsViewModel.activate()
    }

    @Composable
    override fun ContentScope.Content(modifier: Modifier) {
        val shown = isAlwaysComposedContentVisible()
        val cosShade = rememberCosFeature(CosFeature.Shade)
        val notificationsShown by
            remember(layoutState) {
                derivedStateOf {
                    Overlays.NotificationsShade in layoutState.currentOverlays &&
                        !layoutState.isPullingOverlay(Overlays.NotificationsShade)
                }
            }
        val besideNotifications = cosShade && notificationsShown
        // Building the panel takes several frames, so phones keep it, unless it closes from the
        // editor or a tile's details.
        val keepable = remember { booleanArrayOf(false) }
        val keep = keepable[0] && LocalSceneContainerPreloadedResources.current.isFullWidthShade
        if (!shown && !besideNotifications && !keep) {
            keepable[0] = false
            return
        }
        val coroutineScope = rememberCoroutineScope()
        val contentViewModel =
            rememberViewModel("QuickSettingsShadeOverlayContent", key = coroutineScope) {
                contentViewModelFactory.create(coroutineScope)
            }
        val useBrightnessMirrorInOverlay = useBrightnessMirrorInOverlay()
        val quickSettingsContainerViewModel =
            rememberViewModel("QuickSettingsShadeOverlayContainer") {
                quickSettingsContainerViewModelFactory.create(
                    supportsBrightnessMirroring = useBrightnessMirrorInOverlay
                )
            }
        val hunPlaceholderViewModel =
            rememberViewModel("QuickSettingsShadeOverlayPlaceholder") {
                notificationsPlaceholderViewModelFactory.create(Overlays.QuickSettingsShade)
            }

        val showBrightnessMirror =
            quickSettingsContainerViewModel.brightnessSliderViewModel.showMirror
        val contentAlphaFromBrightnessMirror by
            animateFloatAsState(if (showBrightnessMirror) 0f else 1f)

        val targetBlurRadiusPx: Float by
            remember(layoutState) {
                derivedStateOf {
                    contentViewModel.calculateTargetBlurRadius(layoutState.transitionState)
                }
            }
        val animatedBlurRadiusPx: Float by
            animateFloatAsState(targetValue = targetBlurRadiusPx, label = "NSOverlay-blurRadius")

        var panelShape by remember { mutableStateOf<ShadeScrimShape?>(null) }
        // Set the bounds to null when the QuickSettings overlay disappears.
        DisposableEffectWithLifecycle(Unit) {
            onDispose {
                panelShape = null
                contentViewModel.onPanelShapeInWindowChanged(null)
                contentViewModel.onShadeOverlayBoundsChanged(null)
            }
        }

        LaunchedEffectWithLifecycle(key1 = Unit) { contentViewModel.detectShadeModeChanges() }

        val cosSwitching by
            remember(layoutState) {
                derivedStateOf {
                    (layoutState.currentTransition as? TransitionState.Transition)?.key ==
                        CosShadeSwitch
                }
            }
        // Cutting the panel out of the cross-fading cards would leave their edges behind.
        val crossFadingWithLockscreen by
            remember(layoutState) {
                derivedStateOf {
                    layoutState.isTransitioningBetween(
                        Overlays.QuickSettingsShade,
                        Scenes.Lockscreen,
                    )
                }
            }
        // The shape changes every frame the panel moves; reading it in composition would
        // recompose the whole overlay each frame, so follow it in a flow instead.
        LaunchedEffect(contentViewModel) {
            snapshotFlow { panelShape.takeUnless { cosSwitching || crossFadingWithLockscreen } }
                .collect { contentViewModel.onPanelShapeInWindowChanged(it) }
        }

        Box(
            modifier =
                modifier
                    .graphicsLayer { alpha = contentAlphaFromBrightnessMirror }
                    .blur("QS-Overlay") { animatedBlurRadiusPx }
                    .thenIf(showBrightnessMirror) { Modifier.gesturesDisabled() }
        ) {
            OverlayShade(
                panelElement = QuickSettingsShade.Elements.Panel,
                alignmentOnWideScreens = Alignment.End,
                wide =
                    quickSettingsContainerViewModel.penguin?.wideOverlay(
                        quickSettingsContainerViewModel
                    ) == true,
                cosPanel =
                    quickSettingsContainerViewModel.penguin?.cosPanel(
                        quickSettingsContainerViewModel
                    ) == true,
                panelWidth =
                    quickSettingsContainerViewModel.penguin?.overlayPanelWidth(
                        quickSettingsContainerViewModel
                    ),
                statusBarHeightPx = contentViewModel.statusBarHeightPx,
                enableTransparency = contentViewModel.isTransparencyEnabled,
                onScrimClicked = {
                    if (quickSettingsContainerViewModel.penguin?.onScrimClicked() != true) {
                        contentViewModel.onScrimClicked()
                    }
                },
                onBackgroundPlaced = { bounds, topCornerRadius, bottomCornerRadius ->
                    contentViewModel.onShadeOverlayBoundsChanged(bounds)
                    panelShape =
                        ShadeScrimShape(
                            bounds = ShadeScrimBounds(bounds),
                            topRadius = topCornerRadius.roundToInt(),
                            bottomRadius = bottomCornerRadius.roundToInt(),
                        )
                },
                header = {
                    val penguinStatusBar =
                        quickSettingsContainerViewModel.penguin?.showsOverlayStatusBar(
                            quickSettingsContainerViewModel
                        ) != false
                    if (contentViewModel.showHeader && penguinStatusBar) {
                        val headerViewModel = quickSettingsContainerViewModel.shadeHeaderViewModel
                        val header: @Composable (Modifier) -> Unit = { modifier ->
                            OverlayShadeHeader(
                                viewModel = headerViewModel,
                                notificationsHighlight = headerViewModel.inactiveChipHighlight,
                                quickSettingsHighlight = ChipHighlightModel.Strong,
                                showClock = true,
                                modifier = modifier,
                            )
                        }
                        val element = Modifier.element(QuickSettingsShade.Elements.StatusBar)
                        if (rememberCosFeature(CosFeature.QuickSettings)) {
                            CosTileTipHeader(element) { header(Modifier) }
                        } else {
                            header(element)
                        }
                    }
                },
            ) {
                val penguin = quickSettingsContainerViewModel.penguin
                if (penguin != null) {
                    CompositionLocalProvider(
                        LocalQsPanels provides
                            QsPanelsHost(penguin, quickSettingsContainerViewModel)
                    ) {
                        with(penguin) {
                            OverlayHost {
                                QuickSettingsContainer(
                                    contentViewModel = contentViewModel,
                                    containerViewModel = quickSettingsContainerViewModel,
                                    onBodyChanged = { keepable[0] = it == ShadeBodyState.Default },
                                )
                            }
                        }
                    }
                } else {
                    QuickSettingsContainer(
                        contentViewModel = contentViewModel,
                        containerViewModel = quickSettingsContainerViewModel,
                        onBodyChanged = { keepable[0] = it == ShadeBodyState.Default },
                    )
                }
            }
            if (shown) {
                SnoozableHeadsUpNotificationPlaceholder(
                    tag = "QSShadeOverlay",
                    stackScrollView = notificationStackScrollView.get(),
                    viewModel = hunPlaceholderViewModel,
                )
            }
        }
    }
}

/** The possible states of the `ShadeBody`. */
private sealed interface ShadeBodyState {
    data object Editing : ShadeBodyState

    data object TileDetails : ShadeBodyState

    data object Default : ShadeBodyState
}

@Composable
@ReadOnlyComposable
private fun useBrightnessMirrorInOverlay(): Boolean {
    // The `config_useBrightnessMirrorInOverlay` config is true by default. If false, the Quick
    // Settings shade overlay will remain visible during brightness adjustments.
    return LocalResources.current.getBoolean(R.bool.config_useBrightnessMirrorInOverlay)
}

@Composable
private fun ContentScope.QuickSettingsContainer(
    contentViewModel: QuickSettingsShadeOverlayContentViewModel,
    containerViewModel: QuickSettingsContainerViewModel,
    onBodyChanged: (ShadeBodyState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isEditing by containerViewModel.editModeViewModel.isEditing.collectAsStateWithLifecycle()
    val tileDetails =
        if (QsDetailedView.isEnabled) containerViewModel.detailsViewModel.activeTileDetails
        else null

    val accessibilityTitle =
        when {
            isEditing -> stringResource(R.string.accessibility_desc_quick_settings_edit)
            (QsDetailedView.isEnabled && tileDetails != null) -> tileDetails.title
            else -> stringResource(R.string.accessibility_desc_quick_settings)
        }

    val focusRequester = remember { FocusRequester() }

    var currentHeight by remember { mutableStateOf(0) }

    LaunchedEffectWithLifecycle(focusRequester) {
        // Request focus on the `QuickSettingsContainer` without user interaction so that the user
        // can press the tab key once to enter the Quick Settings area. Without this line, the user
        // has to tab through unrelated views of the higher view hierarchy level.
        focusRequester.requestFocus()
    }

    val bodyState =
        when {
            isEditing -> ShadeBodyState.Editing
            tileDetails != null -> ShadeBodyState.TileDetails
            else -> ShadeBodyState.Default
        }
    SideEffect { onBodyChanged(bodyState) }

    AnimatedContent(
        modifier =
            Modifier.focusRequester(focusRequester)
                .focusable()
                .onLayoutRectChanged { currentHeight = it.height }
                .semantics { paneTitle = accessibilityTitle }
                .sysuiResTag("quick_settings_container"),
        targetState = bodyState,
        transitionSpec = { fadeIn(tween(500)) togetherWith fadeOut(tween(500)) },
    ) { state ->
        when (state) {
            ShadeBodyState.Editing -> {
                val penguin = containerViewModel.penguin
                val ownEditor =
                    penguin != null &&
                        with(penguin) {
                            this@QuickSettingsContainer.OverlayEditor(containerViewModel, modifier)
                        }
                if (!ownEditor) EditMode(
                    viewModel = containerViewModel.editModeViewModel,
                    modifier =
                        modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = QuickSettingsShade.Dimensions.HorizontalPadding,
                                vertical = QuickSettingsShade.Dimensions.VerticalPadding,
                            ),
                )
            }

            ShadeBodyState.TileDetails -> {
                TileDetails(
                    modifier = modifier,
                    containerViewModel.detailsViewModel,
                    initialHeight = { currentHeight },
                )
            }

            ShadeBodyState.Default -> {
                QuickSettingsLayout(
                    qsContainerViewModel = containerViewModel,
                    toolbarViewModelFactory = contentViewModel.toolbarViewModelFactory,
                    buildNumberViewModelFactory = contentViewModel.buildNumberViewModelFactory,
                    isTransparencyEnabled = contentViewModel.isTransparencyEnabled,
                    volumeSliderViewModel = { contentViewModel.volumeSliderViewModel },
                    isVolumeDetailsEnabled = contentViewModel.isVolumeDetailsEnabled,
                    ringerMode = contentViewModel.ringerMode,
                    supportsVibrateRinger = contentViewModel.supportsVibrateRinger,
                    onRingerClick = contentViewModel::cycleRingerMode,
                    audioDetailsViewModelFactory = contentViewModel.audioDetailsViewModelFactory,
                    modifier = modifier.sysuiResTag("quick_settings_panel"),
                )
            }
        }
    }
}

/** Column containing Brightness and QS tiles. */
@Composable
private fun ContentScope.QuickSettingsLayout(
    qsContainerViewModel: QuickSettingsContainerViewModel,
    toolbarViewModelFactory: ToolbarViewModel.Factory,
    buildNumberViewModelFactory: BuildNumberViewModel.Factory,
    isTransparencyEnabled: Boolean,
    volumeSliderViewModel: () -> AudioStreamSliderViewModel?,
    isVolumeDetailsEnabled: Boolean,
    ringerMode: Int,
    supportsVibrateRinger: Boolean,
    onRingerClick: () -> Unit,
    audioDetailsViewModelFactory: AudioDetailsViewModel.Factory,
    modifier: Modifier = Modifier,
) {
    val stockOverlay = qsContainerViewModel.penguin?.stockOverlay(qsContainerViewModel) == true
    val scrollsWhole =
        qsContainerViewModel.penguin != null && !stockOverlay && isLandscapeSplitShade()
    val wholeScroll = rememberScrollState()
    val wideFit = remember { QsWideFit() }
    CompositionLocalProvider(LocalQsWideFit provides wideFit.takeIf { scrollsWhole }) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            modifier
                .thenIf(scrollsWhole) {
                    Modifier.onSizeChanged { wideFit.viewportPx = it.height }
                        .verticalScroll(wholeScroll)
                        .onSizeChanged { wideFit.contentPx = it.height }
                }
                .padding(horizontal = QuickSettingsShade.Dimensions.HorizontalPadding),
    ) {
        val toolbarViewModel =
            rememberViewModel("QuickSettingsLayout") { toolbarViewModelFactory.create() }
        val penguinTop =
            !stockOverlay &&
                qsContainerViewModel.penguin?.run {
                    OverlayTop(qsContainerViewModel, toolbarViewModel)
                } == true
        if (!penguinTop && LocalSceneContainerPreloadedResources.current.isFullWidthShade) {
            QuickSettingsOverlayPrivacyChip(qsContainerViewModel.shadeHeaderViewModel)
            VerticalSeparator(QuickSettingsShade.Dimensions.ShortPadding)
            QuickSettingsOverlayHeader(
                viewModel = qsContainerViewModel.shadeHeaderViewModel,
                modifier = Modifier.element(QuickSettingsShade.Elements.Header),
            )

            VerticalSeparator(QuickSettingsShade.Dimensions.ShortPadding)
        } else if (!penguinTop) {
            VerticalSeparator(QuickSettingsShade.Dimensions.VerticalPadding)
            QuickSettingsOverlayPrivacyChip(
                qsContainerViewModel.shadeHeaderViewModel,
                modifier = Modifier.padding(bottom = QuickSettingsShade.Dimensions.ShortPadding),
            )
        }

        if (!penguinTop) {
            Toolbar(
                modifier =
                    Modifier.fillMaxWidth()
                        .requiredHeight(QuickSettingsShade.Dimensions.ToolbarHeight)
                        .sysuiResTag("quick_settings_toolbar"),
                viewModel = toolbarViewModel,
                isFullyVisible = { layoutState.isIdle(contentKey) },
            )

            VerticalSeparator(QuickSettingsShade.Dimensions.ToolbarBottomPadding)
        }

        val penguin = qsContainerViewModel.penguin.takeUnless { stockOverlay }
        if (penguin != null) {
            with(penguin) {
                OverlayBody(qsContainerViewModel) { OverlayBuildNumber(buildNumberViewModelFactory) }
            }
        } else {
            // The stock style always has the media volume slider; it has no audio details to open
            // unless that feature is on. With Liquid Glass the sliders take its two-tone look.
            val volumeSliderViewModel =
                if (stockOverlay || isVolumeDetailsEnabled) volumeSliderViewModel() else null
            val glass = stockOverlay && liquidGlassOn
            // Lunaris (AxQsPanels): while the panels swipe, the scroller's clip widens by the
            // swipe overflow, with the content padded back, so bowing rows are not cut.
            val swipeOverflow = com.android.systemui.penguin.lunarisSwipeOverflow()
            Column(
                modifier =
                    Modifier.fillMaxWidth()
                        .dynamicPadding(horizontal = { -swipeOverflow.roundToPx() })
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = swipeOverflow)
            ) {
                Media(
                    viewModelFactory = qsContainerViewModel.mediaViewModelFactory,
                    presentationStyle = MediaPresentationStyle.Compact,
                    behavior = QuickSettingsContainerViewModel.mediaUiBehavior,
                    onDismissed = qsContainerViewModel::onMediaSwipeToDismiss,
                    modifier = Modifier,
                    location = Media.Location.QS,
                )

                if (qsContainerViewModel.showMedia) {
                    VerticalSeparator(QuickSettingsShade.Dimensions.VerticalPadding)
                }

                if (qsContainerViewModel.isBrightnessSliderVisible) {
                    Box(
                        Modifier.systemGestureExclusionInShade(
                            enabled = { layoutState.transitionState is TransitionState.Idle }
                        )
                    ) {
                        BrightnessSliderContainer(
                            viewModel = qsContainerViewModel.brightnessSliderViewModel,
                            containerColors =
                                ContainerColors(
                                    idleColor = Color.Transparent,
                                    mirrorColor =
                                        OverlayShade.Colors.panelBackground(isTransparencyEnabled),
                                ),
                            modifier = Modifier.fillMaxWidth(),
                            dimensions = QuickSettingsShade.Dimensions.brightnessSliderDimensions,
                            glassAccent = if (glass) LiquidGlassBrightness else null,
                        )
                    }
                }

                if (volumeSliderViewModel != null) {
                    val volumeSliderState by volumeSliderViewModel.slider.collectAsStateWithLifecycle()

                    VerticalSeparator(QuickSettingsShade.Dimensions.VolumeSliderExtraPadding)
                    Box(
                        Modifier.systemGestureExclusionInShade(
                            enabled = { layoutState.transitionState is TransitionState.Idle }
                        )
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            VolumeSlider(
                                modifier = Modifier.weight(1f),
                                showLabel = false,
                                state = volumeSliderState,
                                onValueChange = { newValue: Float ->
                                    volumeSliderViewModel.onValueChanged(volumeSliderState, newValue)
                                },
                                onValueChangeFinished = {
                                    volumeSliderViewModel.onValueChangeFinished()
                                },
                                onIconTapped = { volumeSliderViewModel.toggleMuted(volumeSliderState) },
                                sliderColors =
                                    PlatformSliderDefaults.defaultPlatformSliderColors().let {
                                        if (!glass) it
                                        else
                                            it.copy(
                                                trackColor = LiquidGlassControl,
                                                indicatorColor = Color.White,
                                                iconColor = LiquidGlassVolume,
                                                labelColorOnIndicator = LiquidGlassVolume,
                                                labelColorOnTrack = Color.White,
                                            )
                                    },
                                materialSliderColors =
                                    if (!glass) SystemUISliderColors.Defaults
                                    else
                                        SystemUISliderColors.Defaults.copy(
                                            thumbColor = Color.White,
                                            activeTrackColor = Color.White,
                                            inactiveTrackColor = LiquidGlassControl,
                                            activeTickColor = LiquidGlassVolume,
                                            inactiveTickColor = Color.White,
                                        ),
                                hapticsViewModelFactory =
                                    volumeSliderViewModel.getSliderHapticsViewModelFactory(),
                                dimensions = QuickSettingsShade.Dimensions.VolumeSliderDimensions,
                            )
                            if (isVolumeDetailsEnabled) {
                                Spacer(Modifier.width(8.dp))
                                IconButton(
                                    modifier =
                                        Modifier.size(
                                            QuickSettingsShade.Dimensions.VolumeSliderDimensions.trackHeight
                                        ),
                                    colors =
                                        IconButtonDefaults.iconButtonColors(
                                            containerColor = MaterialTheme.colorScheme.primary,
                                            contentColor = MaterialTheme.colorScheme.onPrimary,
                                        ),
                                    onClick = {
                                        qsContainerViewModel.detailsViewModel.onVolumeSettingsButtonClicked(
                                            audioDetailsViewModelFactory.create()
                                        )
                                    },
                                ) {
                                    Icon(
                                        painterResource(R.drawable.ic_more_vert),
                                        // TODO(b/378513663): Update the placeholder content description
                                        contentDescription = "Volume settings",
                                    )
                                }
                            } else {
                                // Without the audio details page, the round button next to the
                                // slider is the ringer: ring, vibrate (where supported) or mute,
                                // as the auto brightness button sits next to the brightness slider.
                                val silenced = ringerMode != AudioManager.RINGER_MODE_NORMAL
                                Spacer(Modifier.width(8.dp))
                                IconButton(
                                    modifier =
                                        Modifier.size(
                                            QuickSettingsShade.Dimensions.VolumeSliderDimensions.trackHeight
                                        ),
                                    colors =
                                        IconButtonDefaults.iconButtonColors(
                                            containerColor =
                                                when {
                                                    glass && silenced -> Color.White
                                                    glass -> LiquidGlassControl
                                                    silenced -> MaterialTheme.colorScheme.primary
                                                    else ->
                                                        MaterialTheme.colorScheme
                                                            .surfaceContainerHighest
                                                },
                                            contentColor =
                                                when {
                                                    glass && silenced -> LiquidGlassVolume
                                                    glass -> Color.White
                                                    silenced -> MaterialTheme.colorScheme.onPrimary
                                                    else -> MaterialTheme.colorScheme.onSurface
                                                },
                                        ),
                                    onClick = onRingerClick,
                                ) {
                                    Icon(
                                        painterResource(
                                            when (ringerMode) {
                                                AudioManager.RINGER_MODE_VIBRATE ->
                                                    R.drawable.ic_volume_ringer_vibrate
                                                AudioManager.RINGER_MODE_SILENT ->
                                                    R.drawable.ic_volume_ringer_mute
                                                else -> R.drawable.ic_volume_ringer
                                            }
                                        ),
                                        contentDescription =
                                            stringResource(
                                                when (ringerMode) {
                                                    AudioManager.RINGER_MODE_VIBRATE ->
                                                        R.string.volume_ringer_status_vibrate
                                                    AudioManager.RINGER_MODE_SILENT ->
                                                        R.string.volume_ringer_status_silent
                                                    else -> R.string.volume_ringer_status_normal
                                                }
                                            ),
                                    )
                                }
                            }
                        }
                    }
                }

                VerticalSeparator(QuickSettingsShade.Dimensions.VerticalPadding)

                GridAnchor()
                TileGrid(
                    viewModel = qsContainerViewModel.tileGridViewModel,
                    modifier = Modifier.fillMaxWidth(),
                    enableRevealEffect = TileRevealFlag.isEnabled,
                )

                OverlayBuildNumber(buildNumberViewModelFactory)

                VerticalSeparator(QuickSettingsShade.Dimensions.VerticalPadding)
            }
        }
    }
    }
}

@Composable
private fun ColumnScope.OverlayBuildNumber(buildNumberViewModelFactory: BuildNumberViewModel.Factory) {
    val buildNumberViewModel =
        rememberViewModel("QuickSettingsShadeOverlay.BuildNumber") {
            buildNumberViewModelFactory.create()
        }

    if (buildNumberViewModel.buildNumber != null) {
        VerticalSeparator(QuickSettingsShade.Dimensions.ShortPadding)
        BuildNumber(
            viewModel = buildNumberViewModel,
            modifier =
                Modifier.align(Alignment.Start)
                    .padding(start = QuickSettingsShade.Dimensions.HorizontalPadding),
        )
    }
}

@Composable
private fun VerticalSeparator(height: Dp) {
    Spacer(Modifier.height(height = height))
}

object QuickSettingsShade {
    object Elements {
        val StatusBar = ElementKey("QuickSettingsShadeOverlayStatusBar")
        val Panel = ElementKey("QuickSettingsShadeOverlayPanel")
        val Header = ElementKey("QuickSettingsShadeOverlayHeader")
    }

    object Dimensions {
        val brightnessSliderDimensions: BrightnessSliderDimensions
            @Composable
            @ReadOnlyComposable
            get() =
                BrightnessSliderDimensions(
                    DpSize(sliderIconSize, sliderIconSize),
                    brightnessThumbHeight,
                    brightnessThumbWidth,
                    brightnessTrackHeight,
                    brightnessVerticalPadding,
                    brightnessRoundedCorner,
                    brightnessFrameWidth,
                    brightnessFrameHeight,
                )

        val HorizontalPadding: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_horizontal_padding)

        val VerticalPadding: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_vertical_padding)

        val VolumeSliderDimensions: VolumeSliderDimensions
            @Composable
            @ReadOnlyComposable
            get() =
                VolumeSliderDimensions(
                    sliderIconSize,
                    volumeThumbHeight,
                    volumeThumbWidth,
                    volumeTrackHeight,
                    volumeVerticalPadding,
                )

        val ToolbarBottomPadding: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.toolbar_bottom_padding)

        val VolumeSliderExtraPadding: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_volume_extra_padding)

        val ToolbarHeight: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_toolbar_height)

        // This is used around the header and toolbar
        val ShortPadding = 8.dp

        private val brightnessThumbHeight: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_brightness_thumb_height)

        private val brightnessThumbWidth: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_brightness_thumb_width)

        private val brightnessTrackHeight: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_brightness_track_height)

        private val brightnessVerticalPadding: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_brightness_vertical_padding)

        private val brightnessRoundedCorner: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_brightness_rounded_corner)

        private val brightnessFrameWidth: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_brightness_frame_width)

        private val brightnessFrameHeight: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_brightness_frame_height)

        private val sliderIconSize: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_brightness_icon_size)

        private val volumeVerticalPadding: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_volume_vertical_padding)

        private val volumeThumbHeight: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_volume_thumb_height)

        private val volumeThumbWidth: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_volume_thumb_width)

        private val volumeTrackHeight: Dp
            @Composable
            @ReadOnlyComposable
            get() = dimensionResource(id = R.dimen.overlay_qs_layout_volume_track_height)
    }

    /**
     * Applies system gesture exclusion to a component adding [Dimensions.Padding] to left and
     * right.
     */
    @Composable
    fun Modifier.systemGestureExclusionInShade(enabled: () -> Boolean): Modifier {
        val density = LocalDensity.current
        val padding = Dimensions.HorizontalPadding
        return thenIf(enabled()) {
            Modifier.systemGestureExclusion { layoutCoordinates ->
                val sidePadding = with(density) { padding.toPx() }
                Rect(
                    offset = Offset(x = -sidePadding, y = 0f),
                    size =
                        Size(
                            width = layoutCoordinates.size.width.toFloat() + 2 * sidePadding,
                            height = layoutCoordinates.size.height.toFloat(),
                        ),
                )
            }
        }
    }
}
