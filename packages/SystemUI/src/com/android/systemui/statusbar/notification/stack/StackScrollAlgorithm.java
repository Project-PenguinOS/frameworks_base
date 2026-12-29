/*
 * Copyright (C) 2014 The Android Open Source Project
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
 * limitations under the License
 */

package com.android.systemui.statusbar.notification.stack;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.Context;
import android.content.res.Resources;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.util.MathUtils;
import android.view.View;
import android.view.ViewGroup;

import com.android.internal.annotations.VisibleForTesting;
import com.android.internal.policy.SystemBarUtils;
import com.android.keyguard.BouncerPanelExpansionCalculator;
import com.android.systemui.animation.ShadeInterpolation;
import com.android.systemui.penguin.CardDeck;
import com.android.systemui.penguin.LockscreenStack;
import com.android.systemui.penguin.NotifSpacing;
import com.android.systemui.qs.shared.style.LiquidGlass;
import com.android.systemui.res.R;
import com.android.systemui.scene.shared.flag.SceneContainerFlag;
import com.android.systemui.shade.transition.LargeScreenShadeInterpolator;
import com.android.systemui.statusbar.NotificationShelf;
import com.android.systemui.statusbar.notification.SourceType;
import com.android.systemui.statusbar.notification.emptyshade.ui.view.EmptyShadeIconView;
import com.android.systemui.statusbar.notification.emptyshade.ui.view.EmptyShadeView;
import com.android.systemui.statusbar.notification.footer.ui.view.FooterView;
import com.android.systemui.statusbar.notification.headsup.HeadsUpAnimator;
import com.android.systemui.statusbar.notification.row.ActivatableNotificationView;
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow;
import com.android.systemui.statusbar.notification.row.ExpandableView;
import com.android.systemui.statusbar.notification.row.StackScrollerDecorView;
import com.android.systemui.statusbar.notification.shared.NotificationHeadsUpCycling;

import java.util.ArrayList;
import java.util.List;

/**
 * The Algorithm of the
 * {@link com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout} which can
 * be queried for {@link StackScrollAlgorithmState}
 */
public class StackScrollAlgorithm {

    public static final float START_FRACTION = 0.5f;
    private static final float HUN_TO_STACK_FADE_OUT_END = 0.15f;
    private static final float HUN_TO_STACK_FADE_IN_START = 0.5f;
    private static final float HUN_TO_STACK_FADE_IN_END = 0.8f;

    private static final String TAG = "StackScrollAlgorithm";
    private static final SourceType STACK_SCROLL_ALGO = SourceType.from("StackScrollAlgorithm");
    private static final SourceType CARD_DECK_ROUNDNESS = SourceType.from("CardDeck");
    /** How much of a stacked card is covered when its content has faded out. */
    private final ViewGroup mHostView;
    private final HeadsUpAnimator mHeadsUpAnimator;

    private float mPaddingBetweenElements;
    private float mBundleGapHeight;
    private float mBundleExpandedGapHeight;
    private float mGapHeight;
    private float mGroupingDisabledSectionGapHeight;
    private float mGapHeightOnLockscreen;
    private int mCollapsedSize;
    private boolean mEnableNotificationClipping;

    private StackScrollAlgorithmState mTempAlgorithmState = new StackScrollAlgorithmState();
    private boolean mIsExpanded;
    private boolean mClipNotificationScrollToTop;
    @VisibleForTesting
    float mHeadsUpInset;
    @VisibleForTesting
    float mHeadsUpAppearStartAboveScreen;
    private int mPinnedZTranslationExtra;
    private float mNotificationScrimPadding;
    private int mMarginBottom;
    private float mQuickQsOffsetHeight;
    private float mSmallCornerRadius;
    private float mLargeCornerRadius;
    private int mHeadsUpCyclingPadding;
    // mFullQsHeadsUpTop is only valid when SceneContainerFlag is on.
    private float mFullQsHeadsUpTop = -1;
    // Penguin: card stack, see CardDeck.
    private static final float STACK_Z_STEP = 1f;
    private float mStackTranslationDamping;
    private float mStackScaleDamping;
    private float mStackFadeOut;
    private float mStackLargeHeight;
    private float mStackLargeLimitHeight;
    private float mDeckPeek;
    private float mDeckDecay;
    private float mDeckFade;
    private final ArrayList<ExpandableNotificationRow> mDeckRows = new ArrayList<>();
    private final ArrayList<SectionHeaderView> mStackHeaders = new ArrayList<>();
    private final ArrayList<Float> mStackHeaderCovers = new ArrayList<>();
    private final ArraySet<ExpandableNotificationRow> mStackedRows = new ArraySet<>();
    private final ArraySet<ExpandableNotificationRow> mStackedNow = new ArraySet<>();
    // How deep in the shade's deck each card is, 1 for the first card behind. Kept apart from the
    // Z translation: a child with a Z is drawn in a separate pass without the clip that cuts it
    // along the cards in front, so the deck cards stay at Z 0.
    private final ArrayMap<ExpandableNotificationRow, Integer> mDeckDepth = new ArrayMap<>();
    // The cards of a deck, and the card in front of it, are rounded like separate cards even
    // where the list joins them: value 1 rounds both ends, 2 only the bottom.
    private final ArrayMap<ExpandableNotificationRow, Integer> mDeckRoundNow = new ArrayMap<>();
    private final ArrayMap<ExpandableNotificationRow, Integer> mDeckRounded = new ArrayMap<>();
    private final ArraySet<ExpandableNotificationRow> mFadedRows = new ArraySet<>();
    private final ArraySet<ExpandableNotificationRow> mFadedNow = new ArraySet<>();

    public StackScrollAlgorithm(
            Context context,
            ViewGroup hostView,
            HeadsUpAnimator headsUpAnimator) {
        mHostView = hostView;
        mHeadsUpAnimator = headsUpAnimator;
        initView(context);
    }

    public void initView(Context context) {
        updateResources(context);
    }

    private void updateResources(Context context) {
        Resources res = context.getResources();
        LiquidGlass.isEnabled(context);
        NotifSpacing.start(context);
        mPaddingBetweenElements = LiquidGlass.notificationGap(res, res.getDimensionPixelSize(
                R.dimen.notification_divider_height));
        mCollapsedSize = res.getDimensionPixelSize(R.dimen.notification_min_height);
        mEnableNotificationClipping = res.getBoolean(R.bool.notification_enable_clipping);
        mClipNotificationScrollToTop = res.getBoolean(R.bool.config_clipNotificationScrollToTop);
        int statusBarHeight = SystemBarUtils.getStatusBarHeight(context);
        mHeadsUpInset = statusBarHeight + res.getDimensionPixelSize(
                R.dimen.heads_up_status_bar_padding);
        mHeadsUpAppearStartAboveScreen = res.getDimensionPixelSize(
                R.dimen.heads_up_appear_y_above_screen);
        mHeadsUpCyclingPadding = context.getResources()
                .getDimensionPixelSize(R.dimen.heads_up_cycling_padding);
        mPinnedZTranslationExtra = res.getDimensionPixelSize(
                R.dimen.heads_up_pinned_elevation);
        mGapHeight = res.getDimensionPixelSize(R.dimen.notification_section_divider_height);
        mGapHeightOnLockscreen = res.getDimensionPixelSize(
                R.dimen.notification_section_divider_height_lockscreen);
        mBundleGapHeight = res.getDimensionPixelSize(
                R.dimen.bundle_divider_height);
        mBundleExpandedGapHeight = res.getDimensionPixelSize(
                R.dimen.bundle_expanded_divider_height);
        mGroupingDisabledSectionGapHeight = res.getDimensionPixelSize(
                R.dimen.grouping_disabled_section_gap_height);
        // TODO(b/488459485): make sidePaddings response to shadeMode if needed
        mNotificationScrimPadding =
                res.getDimensionPixelSize(R.dimen.notification_side_paddings_single);
        mMarginBottom = res.getDimensionPixelSize(R.dimen.notification_panel_margin_bottom);
        mQuickQsOffsetHeight = SystemBarUtils.getQuickQsOffsetHeight(context);
        mSmallCornerRadius = res.getDimension(R.dimen.notification_corner_radius_small);
        mLargeCornerRadius = res.getDimension(R.dimen.notification_corner_radius);
        mStackTranslationDamping = CardDeck.translationDamping(res);
        mStackScaleDamping = CardDeck.scaleDamping(res);
        mStackFadeOut = CardDeck.fadeOut(res);
        mStackLargeHeight = CardDeck.largeHeight(res);
        mStackLargeLimitHeight = CardDeck.largeLimitHeight(res);
        mDeckPeek = CardDeck.deckPeek(res);
        mDeckDecay = CardDeck.deckDecay(res);
        mDeckFade = CardDeck.deckFade(res);
        mHeadsUpAnimator.updateResources(context);
    }

    /**
     * Updates the state of all children in the hostview based on this algorithm.
     */
    public void resetViewStates(AmbientState ambientState, int speedBumpIndex) {
        // The state of the local variables are saved in an algorithmState to easily subdivide it
        // into multiple phases.
        StackScrollAlgorithmState algorithmState = mTempAlgorithmState;

        // First we reset the view states to their default values.
        resetChildViewStates();
        initAlgorithmState(algorithmState, ambientState);
        updatePositionsForState(algorithmState, ambientState);
        updateZValuesForState(algorithmState, ambientState);
        updateHeadsUpStates(algorithmState, ambientState);
        updatePulsingStates(algorithmState, ambientState);

        updateDimmedAndHideSensitive(ambientState, algorithmState);
        updateClipping(algorithmState, ambientState);
        updateSpeedBumpState(algorithmState, speedBumpIndex);
        updateShelfState(algorithmState, ambientState);
        updateAlphaState(algorithmState, ambientState);
        updateCardStack(algorithmState, ambientState);
        getNotificationChildrenStates(algorithmState);
    }

    /**
     * Penguin: stacks the cards up as on ColorOS. In the shade, a card nearing the bottom slows
     * down, shrinks and slides under the card in front of it, so the cards that do not fit pile up
     * there with only their lower edges showing, and come back out as the list scrolls. On the lock
     * screen the cards fold into a deck under the first one. A card behind is drawn cut along the
     * outline of the cards in front of it, see NotificationStackScrollLayout.
     */
    private void updateCardStack(StackScrollAlgorithmState algorithmState,
            AmbientState ambientState) {
        mStackedNow.clear();
        mFadedNow.clear();
        mDeckDepth.clear();
        mDeckRoundNow.clear();
        final float fold = lockscreenDeckFold(algorithmState, ambientState);
        if (fold > 0f) {
            foldLockscreenDeck(ambientState, fold);
        } else if (algorithmState.cardStack && !Float.isNaN(algorithmState.stackBottom)) {
            stackShade(algorithmState, ambientState);
        }
        // Every card keeps its full corners, also where it meets the card next to it.
        for (int i = 0; i < algorithmState.visibleChildren.size(); i++) {
            if (algorithmState.visibleChildren.get(i) instanceof ExpandableNotificationRow row) {
                mDeckRoundNow.put(row, 1);
            }
        }
        updateDeckRoundness();
        // The cards that left the stack get their size and content back. One that is no longer
        // laid out keeps them while it animates out, then gets them back at once, or its view
        // state would copy the small size back when it is shown again.
        for (int i = mStackedRows.size() - 1; i >= 0; i--) {
            final ExpandableNotificationRow row = mStackedRows.valueAt(i);
            if (mStackedNow.contains(row)) continue;
            if (algorithmState.visibleChildren.contains(row)) {
                row.getViewState().setScaleX(1f);
                row.getViewState().setScaleY(1f);
                row.getViewState().clipTopAmount = 0;
                // Each pass starts from the view as drawn, so until it has grown back the next
                // pass would take its smaller size up again: keep giving it its full size.
                if (row.getScaleX() != 1f || row.getScaleY() != 1f) mStackedNow.add(row);
            } else if (row.getParent() == mHostView) {
                mStackedNow.add(row);
            } else {
                // Gone, or moved into a group as a new notification joined it, where its view
                // state is applied as is.
                row.getViewState().setScaleX(1f);
                row.getViewState().setScaleY(1f);
                row.setScaleX(1f);
                row.setScaleY(1f);
            }
        }
        for (int i = mFadedRows.size() - 1; i >= 0; i--) {
            final ExpandableNotificationRow row = mFadedRows.valueAt(i);
            if (mFadedNow.contains(row)) continue;
            if (!algorithmState.visibleChildren.contains(row) && row.getParent() == mHostView) {
                mFadedNow.add(row);
            } else if (!(row.getParent() instanceof NotificationChildrenContainer)) {
                // A row moved into a group took the group's content alpha.
                row.setContentAlpha(1f);
            }
        }
        for (int i = 0; i < mStackedRows.size(); i++) {
            final ExpandableNotificationRow row = mStackedRows.valueAt(i);
            if (!mStackedNow.contains(row)) row.setContentLayered(false);
        }
        mStackedRows.clear();
        mStackedRows.addAll(mStackedNow);
        mFadedRows.clear();
        mFadedRows.addAll(mFadedNow);
    }

    private void updateDeckRoundness() {
        for (int i = 0; i < mDeckRoundNow.size(); i++) {
            final ExpandableNotificationRow row = mDeckRoundNow.keyAt(i);
            final Integer was = mDeckRounded.get(row);
            final int round = mDeckRoundNow.valueAt(i);
            if (was != null && was == round) continue;
            row.requestRoundness(round == 1 ? 1f : 0f, 1f, CARD_DECK_ROUNDNESS, false);
        }
        for (int i = 0; i < mDeckRounded.size(); i++) {
            final ExpandableNotificationRow row = mDeckRounded.keyAt(i);
            if (!mDeckRoundNow.containsKey(row)) {
                row.requestRoundnessReset(CARD_DECK_ROUNDNESS, false);
            }
        }
        mDeckRounded.clear();
        mDeckRounded.putAll(mDeckRoundNow);
    }

    /** How deep in the shade's deck the card is, or 0 when it is not in it. */
    public int getCardDeckDepth(View view) {
        final Integer depth = view instanceof ExpandableNotificationRow row
                ? mDeckDepth.get(row) : null;
        return depth == null ? 0 : depth;
    }

    private static boolean canStack(ExpandableNotificationRow row, AmbientState ambientState) {
        return !row.isPinned() && !row.isHeadsUpAnimatingAway() && !row.isExpandAnimationRunning()
                && !row.hasExpandingChild() && !row.areGutsExposed()
                && !(row.isSummaryWithChildren() && row.isGroupExpanded())
                && row != ambientState.getTrackedHeadsUpRow();
    }

    /** Scales the card about the middle of its top edge, so it shrinks towards where it sits. */
    private void scaleCard(ExpandableNotificationRow row, float scale) {
        final ExpandableViewState state = row.getViewState();
        state.setScaleX(scale);
        state.setScaleY(scale);
        row.setPivotX(row.getWidth() / 2f);
        row.setPivotY(0f);
        row.setContentLayered(true);
        mStackedNow.add(row);
    }

    private void stackShade(StackScrollAlgorithmState algorithmState, AmbientState ambientState) {
        final float bottom = algorithmState.stackBottom;
        final float baseZ = ambientState.getBaseZHeight();
        final List<ExpandableView> children = algorithmState.visibleChildren;
        mStackHeaders.clear();
        mStackHeaderCovers.clear();
        // Where the card above ends, as laid out: the card under it fades out as it reaches the
        // bottom.
        float previousBottom = Float.NEGATIVE_INFINITY;
        float previousTop = Float.NEGATIVE_INFINITY;
        // Cards end above this line; below it, down to the bottom, the deck shows their edges.
        final float deckLine = bottom - mDeckPeek;
        int depth = 0;
        for (int i = 0; i < children.size(); i++) {
            final ExpandableView view = children.get(i);
            final ExpandableViewState state = view.getViewState();
            if (state.gone) continue;
            if (view instanceof SectionHeaderView header) {
                mStackHeaders.add(header);
                mStackHeaderCovers.add(previousBottom);
                continue;
            }
            if (!(view instanceof ExpandableNotificationRow row) || state.height <= 0) continue;
            final float y = state.getYTranslation();
            final int height = state.height;
            if (!canStack(row, ambientState)) {
                previousTop = y;
                previousBottom = Math.max(previousBottom, y + height);
                continue;
            }
            // Like iOS: past the bottom line the card slows down and settles a little under the
            // card in front of it, shrinking as it goes, so the cards behind show thinning edges.
            // A card taller than its collapsed size goes into the deck as a collapsed card would,
            // once its top nears the line. Going by its full height pulled a tall card far up, over
            // the cards in front (a group opening jumped).
            final int deckHeight = Math.min(height, row.getCollapsedHeight());
            final float layoutBottom = y + deckHeight;
            final float over = layoutBottom - deckLine;
            // The first card has none to slide under: pulled up, it would cover the shade header.
            if (over <= 0f || previousBottom == Float.NEGATIVE_INFINITY) {
                state.clipTopAmount = 0;
                previousTop = y;
                previousBottom = Math.max(previousBottom, y + height);
                continue;
            }
            final float t = 1f - (float) Math.exp(-over / mDeckDecay);
            final float drawnBottom = deckLine + mDeckPeek * t;
            final float scale = 1f - CardDeck.DECK_SCALE * t;
            final float drawnTop = drawnBottom - deckHeight * scale;
            final float alpha =
                    MathUtils.saturate((drawnBottom - previousBottom) / mDeckFade);
            // Scaled from its top edge. A card taller than the one in front only shows below that
            // card's top, not in the gap above it.
            state.setYTranslation(drawnTop, "StackScrollAlgorithm.cardStack");
            state.clipTopAmount = (int) Math.max(0f, (previousTop - drawnTop) / scale);
            state.inShelf = false;
            state.setZTranslation(0f);
            mDeckDepth.put(row, ++depth);
            state.setAlpha(state.getAlpha() * alpha, "StackScrollAlgorithm.cardStack");
            state.hidden = alpha <= 0f;
            scaleCard(row, scale);
            previousTop = Math.max(drawnTop, previousTop);
            previousBottom = Math.max(previousBottom, drawnTop + height * scale);
        }
        // A section header moves up with the card under it and fades as the card above it slides
        // over it.
        for (int k = 0; k < mStackHeaders.size(); k++) {
            final SectionHeaderView header = mStackHeaders.get(k);
            final ExpandableViewState state = header.getViewState();
            final int index = children.indexOf(header);
            ExpandableViewState next = null;
            for (int i = index + 1; i < children.size() && next == null; i++) {
                if (children.get(i) instanceof ExpandableNotificationRow row
                        && !row.getViewState().gone) {
                    next = row.getViewState();
                }
            }
            final float span = (state.height + mPaddingBetweenElements) * 0.8f;
            if (next != null) {
                state.setYTranslation(Math.min(state.getYTranslation(),
                        next.getYTranslation() - span), "StackScrollAlgorithm.cardStack");
            }
            final float above = mStackHeaderCovers.get(k);
            if (above != Float.NEGATIVE_INFINITY && span > 0f) {
                final float alpha = MathUtils.saturate(
                        1f - (above + mPaddingBetweenElements - state.getYTranslation()) / span);
                state.setAlpha(state.getAlpha() * alpha, "StackScrollAlgorithm.cardStack");
                state.hidden = state.hidden || alpha <= 0f;
            }
        }
    }

    /**
     * On the lock screen, collects the cards shown above the pill into {@link #mDeckRows} and
     * returns how far they fold into a deck: 1 at rest, less as the shade is pulled down or the
     * screen dozes, 0 when they stay a list.
     */
    private float lockscreenDeckFold(StackScrollAlgorithmState algorithmState,
            AmbientState ambientState) {
        mDeckRows.clear();
        // Expanded in place the stack is a list; as it folds back its fold animation hands over
        // to this deck, which has the same shape.
        if (!CardDeck.getEnabled() || !ambientState.isOnKeyguard()
                || LockscreenStack.isExpanded()
                || ambientState.isPulsing() || ambientState.isPulseExpanding()) {
            return 0f;
        }
        final float fold = (1f - MathUtils.saturate(ambientState.getFractionToShade()))
                * (1f - MathUtils.saturate(ambientState.getDozeAmount()));
        if (fold <= 0f) return 0f;
        for (ExpandableView view : algorithmState.visibleChildren) {
            if (!(view instanceof ExpandableNotificationRow row)) continue;
            final ExpandableViewState state = row.getViewState();
            if (state.gone || state.hidden || state.inShelf || state.height <= 0) continue;
            if (!canStack(row, ambientState) || row.isHeadsUpState() || row.showingPulsing()) {
                mDeckRows.clear();
                return 0f;
            }
            mDeckRows.add(row);
        }
        if (mDeckRows.size() < 2) {
            mDeckRows.clear();
            return 0f;
        }
        return fold;
    }

    /**
     * Folds the lock screen cards under the first one, each card behind smaller and showing a
     * little lower than the one in front of it, as the stack's fold animation leaves them, and
     * moves the pill up under the deck.
     */
    private void foldLockscreenDeck(AmbientState ambientState, float fold) {
        final Resources res = mHostView.getResources();
        final ExpandableViewState frontState = mDeckRows.get(0).getViewState();
        final float frontBottom = frontState.getYTranslation() + frontState.height;
        final float baseZ = ambientState.getBaseZHeight();
        float deckBottom = frontBottom;
        float listBottom = frontBottom;
        for (int index = 1; index < mDeckRows.size(); index++) {
            final ExpandableNotificationRow row = mDeckRows.get(index);
            final ExpandableViewState state = row.getViewState();
            listBottom = Math.max(listBottom, state.getYTranslation() + state.height);
            final int behind = Math.min(index, CardDeck.CARDS - 1);
            final boolean inDeck = index < CardDeck.CARDS;
            final float scale = inDeck ? CardDeck.lockscreenScale(behind) : CardDeck.MIN_SCALE;
            final float bottom = frontBottom + CardDeck.lockscreenPeek(res, behind);
            state.setYTranslation(MathUtils.lerp(state.getYTranslation(),
                    bottom - state.height * scale, fold), "StackScrollAlgorithm.lockscreenDeck");
            state.location = ExpandableViewState.LOCATION_BOTTOM_STACK_PEEKING;
            state.setZTranslation(MathUtils.lerp(state.getZTranslation(),
                    baseZ - index * STACK_Z_STEP, fold));
            if (!inDeck) {
                state.setAlpha(state.getAlpha() * (1f - fold),
                        "StackScrollAlgorithm.lockscreenDeck");
                state.hidden = fold >= 1f;
            }
            scaleCard(row, MathUtils.lerp(1f, scale, fold));
            // Only the edge of a card behind shows; its content would be cut through.
            row.setContentAlpha(1f - fold);
            mFadedNow.add(row);
            if (inDeck) deckBottom = bottom;
        }
        if (ambientState.getShelf() == null) return;
        final ExpandableViewState shelfState = ambientState.getShelf().getViewState();
        final float shelfY = shelfState.getYTranslation();
        final float gap = Math.max(shelfY - listBottom, mPaddingBetweenElements);
        shelfState.setYTranslation(MathUtils.lerp(shelfY, deckBottom + gap, fold),
                "StackScrollAlgorithm.lockscreenDeck");
    }

    private static boolean isEmptyShadeView(ExpandableView v) {
        return v instanceof EmptyShadeView || v instanceof EmptyShadeIconView;
    }

    private void updateAlphaState(StackScrollAlgorithmState algorithmState,
            AmbientState ambientState) {
        for (ExpandableView view : algorithmState.visibleChildren) {
            final ViewState viewState = view.getViewState();
            final boolean isHunGoingToShade = ambientState.isShadeExpanded()
                    && view == ambientState.getTrackedHeadsUpRow();

            if (isHunGoingToShade) {
                // Keep 100% opacity for heads up notification going to shade.
                viewState.setAlpha(1f, "hun going to shade");
            } else if (!SceneContainerFlag.isEnabled() && ambientState.isOnKeyguard()) {
                // Adjust alpha for wakeup to lockscreen.
                if (view.isHeadsUpState()) {
                    // Pulsing HUN should be visible on AOD and stay visible during
                    // AOD=>lockscreen transition
                    viewState.setAlpha(1f - ambientState.getHideAmount(), "keyguard hun");
                } else {
                    // Normal notifications are hidden on AOD and should fade in during
                    // AOD=>lockscreen transition
                    viewState.setAlpha(1f - ambientState.getDozeAmount(), "keyguard notif");
                }
            } else if (SceneContainerFlag.isEnabled() && ambientState.isPlaceholderFading()) {
                // Use STL-provided alpha value for the overall stack if applicable. While
                // conceptually this is an alpha for the entire notifications stack, we apply this
                // alpha to each notification individually in order to allow tracked HUNs to remain
                // visible.
                viewState.setAlpha(ambientState.getPlaceholderAlpha(), "placeholder transition");
            } else if (SceneContainerFlag.isEnabled()
                            && ambientState.isShowingStackOnLockscreen()) {
                    // Adjust alpha for wakeup to lockscreen.
                if (view.isHeadsUpState()) {
                    // Pulsing HUN should be visible on AOD and stay visible during
                    // AOD=>lockscreen transition
                    viewState.setAlpha(1f - ambientState.getHideAmount(), "keyguard hun");
                } else {
                    // Take into account scene container-specific Lockscreen fade-in progress
                    final float alpha;
                    if (ambientState.isLockscreenStackFadingIn()) {
                        alpha = ambientState.getLockscreenStackFadeInProgress();
                    } else {
                        alpha = 1f - ambientState.getDozeAmount();
                    }

                    viewState.setAlpha(alpha, "keyguard notif");
                }
            } else if (!SceneContainerFlag.isEnabled() && ambientState.isExpansionChanging()) {
                // Adjust alpha for shade open & close.
                // In flexiglass, notification alpha during shade expand/collapse is handled via
                // STL transition and therefore does not need to be explicitly calculated here.
                float expansion = ambientState.getExpansionFraction();
                if (ambientState.isBouncerInTransit()) {
                    viewState.setAlpha(
                            BouncerPanelExpansionCalculator.aboutToShowBouncerProgress(expansion),
                            "isBouncerInTransit");
                } else if (view instanceof FooterView) {
                    viewState.setAlpha(interpolateFooterAlpha(ambientState),
                            "expansionChanging footer");
                } else {
                    viewState.setAlpha(interpolateNotificationContentAlpha(ambientState),
                            "expansionChanging notif");
                }
            } else if (SceneContainerFlag.isEnabled() && ambientState.isFullyHidden()
                        && !ambientState.isCurrentSceneLockscreen()) {
                // Hide notifications when transitioning to/from AOD/Occluded to avoid glitches.
                viewState.setAlpha(0, "aod transition");
            }

            if (SceneContainerFlag.isEnabled() && view instanceof ExpandableNotificationRow row
                    && row.isPinned() && isHunMovingToStack(ambientState)) {
                viewState.setAlpha(hunToStackAlpha(ambientState), "hun moving to stack");
            }

            // On the final call to {@link #resetViewState}, the alpha is set back to 1f but
            // ambientState.isExpansionChanging() is now false. This causes a flicker on the
            // EmptyShadeView or the FooterView after the shade is collapsed. Make sure these views
            // aren't visible unless the shade is expanded.
            if (ambientState.getExpansionFraction() == 0f && (isEmptyShadeView(view) || (
                    SceneContainerFlag.isEnabled() && view instanceof FooterView))) {
                viewState.setAlpha(0f, "empty shade");
            }

            // For EmptyShadeView if on keyguard, we need to control the alpha to create
            // a nice transition when the user is dragging down the notification panel.
            if (isEmptyShadeView(view) && ambientState.isOnKeyguard()) {
                final float fractionToShade = ambientState.getFractionToShade();
                viewState.setAlpha(ShadeInterpolation.getContentAlpha(fractionToShade),
                        "keyguard empty shade");
            }

            NotificationShelf shelf = ambientState.getShelf();
            if (shelf != null) {
                final ViewState shelfState = shelf.getViewState();

                // After the shelf has updated its yTranslation, explicitly set alpha=0 for view
                // below shelf to skip rendering them in the hardware layer. We do not set them
                // invisible because that runs invalidate & onDraw when these views return onscreen,
                // which is more expensive.
                if (shelfState.hidden) {
                    // When the shelf is hidden, it won't clip views, so we don't hide rows
                    continue;
                }

                final float shelfTop = shelfState.getYTranslation();
                final float viewTop = viewState.getYTranslation();
                if (viewTop >= shelfTop) {
                    viewState.setAlpha(0, "below shelf");
                }
            }
        }
    }

    private float interpolateFooterAlpha(AmbientState ambientState) {
        float expansion = ambientState.getExpansionFraction();
        if (ambientState.isSmallScreen()) {
            return ShadeInterpolation.getContentAlpha(expansion);
        }
        LargeScreenShadeInterpolator interpolator = ambientState.getLargeScreenShadeInterpolator();
        return interpolator.getNotificationFooterAlpha(expansion);
    }

    private float interpolateNotificationContentAlpha(AmbientState ambientState) {
        float expansion = ambientState.getExpansionFraction();
        if (ambientState.isSmallScreen()) {
            return ShadeInterpolation.getContentAlpha(expansion);
        }
        LargeScreenShadeInterpolator interpolator = ambientState.getLargeScreenShadeInterpolator();
        return interpolator.getNotificationContentAlpha(expansion);
    }

    /**
     * How expanded or collapsed notifications are when pulling down the shade.
     *
     * @param ambientState Current ambient state.
     * @return 0 when fully collapsed, 1 when expanded.
     */
    public float getNotificationSquishinessFraction(AmbientState ambientState) {
        return getExpansionFractionWithoutShelf(mTempAlgorithmState, ambientState);
    }

    /**
     * If the QuickSettings is showing full screen, we want to animate the HeadsUp Notifications
     * from the bottom of the screen.
     *
     * @param ambientState Current ambient state.
     * @param viewState The state of the HUN that is being queried to appear from the bottom.
     *
     * @return true if the HeadsUp Notifications should appear from the bottom
     */
    public boolean shouldHunAppearFromBottom(AmbientState ambientState,
            ExpandableViewState viewState) {
        return viewState.getYTranslation() + viewState.height
                >= ambientState.getMaxHeadsUpTranslation();
    }

    public static void debugLog(String s) {
        android.util.Log.i(TAG, s);
    }

    public static void debugRow(View view, String s) {
        if (view instanceof ExpandableNotificationRow row) {
            debugLog(row.getKey() + " " + s);
        }
    }

    public static void debugLogView(View view, String s) {
        String viewString = "";
        if (view instanceof ExpandableNotificationRow row) {
            viewString = row.getKey();
        } else if (view == null) {
            viewString = "View is null";
        } else if (view instanceof SectionHeaderView) {
            viewString = "SectionHeaderView";
        } else if (view instanceof FooterView) {
            viewString = "FooterView";
        } else if (view instanceof MediaContainerView) {
            viewString = "MediaContainerView";
        } else if (view instanceof EmptyShadeView) {
            viewString = "EmptyShadeView";
        } else {
            viewString = view.toString();
        }
        debugLog(viewString + " " + s);
    }

    private void resetChildViewStates() {
        int numChildren = mHostView.getChildCount();
        for (int i = 0; i < numChildren; i++) {
            ExpandableView child = (ExpandableView) mHostView.getChildAt(i);
            child.resetViewState();
        }
    }

    private void getNotificationChildrenStates(StackScrollAlgorithmState algorithmState) {
        int childCount = algorithmState.visibleChildren.size();
        for (int i = 0; i < childCount; i++) {
            ExpandableView v = algorithmState.visibleChildren.get(i);
            if (v instanceof ExpandableNotificationRow row) {
                row.updateChildrenStates();
            }
        }
    }

    private void updateSpeedBumpState(StackScrollAlgorithmState algorithmState,
            int speedBumpIndex) {
        int childCount = algorithmState.visibleChildren.size();
        int belowSpeedBump = speedBumpIndex;
        for (int i = 0; i < childCount; i++) {
            ExpandableView child = algorithmState.visibleChildren.get(i);
            ExpandableViewState childViewState = child.getViewState();

            // The speed bump can also be gone, so equality needs to be taken when comparing
            // indices.
            childViewState.belowSpeedBump = i >= belowSpeedBump;
        }

    }

    private void updateShelfState(
            StackScrollAlgorithmState algorithmState,
            AmbientState ambientState) {

        NotificationShelf shelf = ambientState.getShelf();
        if (shelf == null) {
            return;
        }

        shelf.updateState(algorithmState, ambientState);
    }

    private void updateClipping(StackScrollAlgorithmState algorithmState,
            AmbientState ambientState) {
        float stackTop = SceneContainerFlag.isEnabled() ? ambientState.getStackScrollTop()
                : ambientState.getStackY() - ambientState.getScrollY();
        float drawStart = ambientState.isOnKeyguard() ? 0
                : stackTop;
        float clipStart = 0;
        int childCount = algorithmState.visibleChildren.size();
        boolean firstHeadsUp = true;
        float firstHeadsUpEnd = 0;
        for (int i = 0; i < childCount; i++) {
            ExpandableView child = algorithmState.visibleChildren.get(i);
            ExpandableViewState state = child.getViewState();
            if (!child.mustStayOnScreen() || state.headsUpIsVisible) {
                clipStart = Math.max(drawStart, clipStart);
            }
            float newYTranslation = state.getYTranslation();
            float newHeight = state.height;
            float newNotificationEnd = newYTranslation + newHeight;
            boolean isHeadsUp = (child instanceof ExpandableNotificationRow) && child.isPinned();
            if (mClipNotificationScrollToTop
                    && !firstHeadsUp
                    && (isHeadsUp || child.isHeadsUpAnimatingAway())
                    && newNotificationEnd > firstHeadsUpEnd
                    && !ambientState.isShadeExpanded()) {
                // The bottom of this view is peeking out from under the previous view.
                // Clip the part that is peeking out.
                float overlapAmount = newNotificationEnd - firstHeadsUpEnd;
                state.clipBottomAmount = mEnableNotificationClipping ? (int) overlapAmount : 0;
            } else {
                state.clipBottomAmount = 0;
            }
            if (firstHeadsUp) {
                firstHeadsUpEnd = newNotificationEnd;
            }
            if (isHeadsUp) {
                firstHeadsUp = false;
            }
            if (!child.isTransparent()) {
                // Only update the previous values if we are not transparent,
                // otherwise we would clip to a transparent view.
                clipStart = Math.max(clipStart, isHeadsUp ? newYTranslation : newNotificationEnd);
            }
        }
    }

    /**
     * Whether the view is the hun that is cycling out by the notification avalanche.
     */
    public boolean isCyclingOut(ExpandableView view, AmbientState ambientState) {
        if (!NotificationHeadsUpCycling.isEnabled()) return false;
        if (!(view instanceof ExpandableNotificationRow)) return false;
        return isCyclingOut((ExpandableNotificationRow) view, ambientState);
    }

    /**
     * Whether the row is the hun that is cycling out by the notification avalanche.
     */
    public boolean isCyclingOut(ExpandableNotificationRow row, AmbientState ambientState) {
        if (!NotificationHeadsUpCycling.isEnabled()) return false;
        String cyclingOutKey = ambientState.getAvalanchePreviousHunKey();
        if (cyclingOutKey == null || row.getKey() == null) {
            return false;
        }
        return row.getKey().equals(cyclingOutKey);
    }

    /**
     * Whether the row is the hun that is cycling in by the notification avalanche.
     */
    public boolean isCyclingIn(ExpandableNotificationRow row, AmbientState ambientState) {
        if (!NotificationHeadsUpCycling.isEnabled()) return false;
        String cyclingInKey = ambientState.getAvalancheShowingHunKey();
        if (cyclingInKey == null || row.getKey() == null) {
            return false;
        }
        return row.getKey().equals(cyclingInKey);
    }

    /** Updates the dimmed and hiding sensitive states of the children. */
    private void updateDimmedAndHideSensitive(AmbientState ambientState,
            StackScrollAlgorithmState algorithmState) {
        boolean hideSensitive = ambientState.isHideSensitive();
        int childCount = algorithmState.visibleChildren.size();
        for (int i = 0; i < childCount; i++) {
            ExpandableView child = algorithmState.visibleChildren.get(i);
            ExpandableViewState childViewState = child.getViewState();
            childViewState.hideSensitive = hideSensitive;
        }
    }

    /**
     * Initialize the algorithm state like updating the visible children.
     */
    private void initAlgorithmState(StackScrollAlgorithmState state, AmbientState ambientState) {
        state.scrollY = ambientState.getScrollY();
        // The lock screen stack expanded in place scrolls like the shade, so its cards pile up
        // at the bottom the same way.
        // Not while the shade is closed, where the front card's edge would show.
        state.cardStack = CardDeck.getEnabled()
                && (ambientState.isOnKeyguard() ? LockscreenStack.isExpanded()
                        : ambientState.isShadeExpanded())
                && ambientState.getShelf() != null;
        state.stackBottom = Float.NaN;
        state.mCurrentYPosition = -state.scrollY;
        state.mCurrentExpandedYPosition = -state.scrollY;

        //now init the visible children and update paddings
        int childCount = mHostView.getChildCount();
        state.visibleChildren.clear();
        state.visibleChildren.ensureCapacity(childCount);
        int notGoneIndex = 0;
        for (int i = 0; i < childCount; i++) {
            ExpandableView v = (ExpandableView) mHostView.getChildAt(i);
            if (v.getVisibility() != View.GONE) {
                if (v == ambientState.getShelf()) {
                    continue;
                }
                state.visibleChildren.add(v);
                notGoneIndex = updateNotGoneIndex(notGoneIndex, v);
            }
        }

        // Save the index of first view in shelf from when shade is fully
        // expanded. Consider updating these states in updateContentView instead so that we don't
        // have to recalculate in every frame.
        float currentY = -ambientState.getScrollY();
        // add top padding at the start as long as we're not on the lock screen
        currentY += getScrimTopPaddingOrZero(ambientState);
        state.firstViewInShelf = null;
        for (int i = 0; i < state.visibleChildren.size(); i++) {
            final ExpandableView view = state.visibleChildren.get(i);

            currentY += getGapHeightForChild(ambientState.getSectionProvider(), i, view,
                    getPreviousView(i, state), ambientState.getFractionToShade(),
                    ambientState.isOnKeyguard());

            if (ambientState.getShelf() != null) {
                // TODO(b/443808383): the shelfStart calculated here does not equal to the value
                //  calculated in updateChildState() when a notification is pulsing
                final float shelfStart = ambientState.getStackEndHeight()
                        - ambientState.getShelf().getIntrinsicHeight()
                        - mPaddingBetweenElements;
                if (currentY >= shelfStart
                        && !(view instanceof FooterView)
                        && (!SceneContainerFlag.isEnabled()
                            || !(view instanceof StackScrollerDecorView))
                        && state.firstViewInShelf == null) {
                    state.firstViewInShelf = view;
                }
            }
            currentY = currentY
                    + getMaxAllowedChildHeight(view)
                    + mPaddingBetweenElements;
        }
    }

    private int updateNotGoneIndex(int notGoneIndex, ExpandableView v) {
        ExpandableViewState viewState = v.getViewState();
        viewState.notGoneIndex = notGoneIndex;
        notGoneIndex++;
        if (v instanceof ExpandableNotificationRow row) {

            // handle the notGoneIndex for the children as well
            List<ExpandableNotificationRow> children = row.getAttachedChildren();
            if (row.isSummaryWithChildren() && children != null) {
                for (ExpandableNotificationRow childRow : children) {
                    if (childRow.getVisibility() != View.GONE) {
                        notGoneIndex = updateNotGoneIndex(notGoneIndex, childRow);
                    }
                }
            }
        }
        return notGoneIndex;
    }

    private ExpandableView getPreviousView(int i, StackScrollAlgorithmState algorithmState) {
        return i > 0 ? algorithmState.visibleChildren.get(i - 1) : null;
    }

    /**
     * Update the position of QS Frame.
     */
    public void updateQSFrameTop(int qsHeight) {
        // Intentionally empty for sub-classes in other device form factors to override
    }

    /**
     * Determine the positions for the views. This is the main part of the algorithm.
     *
     * @param algorithmState The state in which the current pass of the algorithm is currently in
     * @param ambientState   The current ambient state
     */
    protected void updatePositionsForState(StackScrollAlgorithmState algorithmState,
            AmbientState ambientState) {
        float scrimTopPadding = getScrimTopPaddingOrZero(ambientState);
        algorithmState.mCurrentYPosition += scrimTopPadding;
        algorithmState.mCurrentExpandedYPosition += scrimTopPadding;

        int childCount = algorithmState.visibleChildren.size();
        for (int i = 0; i < childCount; i++) {
            updateChild(i, algorithmState, ambientState);
        }
    }

    private void setLocation(ExpandableViewState expandableViewState, float currentYPosition,
            int i) {
        expandableViewState.location = ExpandableViewState.LOCATION_MAIN_AREA;
        if (currentYPosition <= 0) {
            expandableViewState.location = ExpandableViewState.LOCATION_HIDDEN_TOP;
        }
    }

    /**
     * @return Fraction to apply to view height and gap between views.
     * Does not include shelf height even if shelf is showing.
     */
    protected float getExpansionFractionWithoutShelf(
            StackScrollAlgorithmState algorithmState,
            AmbientState ambientState) {

        final boolean showingShelf = ambientState.getShelf() != null
                && algorithmState.firstViewInShelf != null;

        final float shelfHeight = showingShelf ? ambientState.getShelf().getIntrinsicHeight() : 0f;
        final float scrimPadding = getScrimTopPaddingOrZero(ambientState);

        final float stackHeight =
                ambientState.getInterpolatedStackHeight() - shelfHeight - scrimPadding;
        final float stackEndHeight = ambientState.getStackEndHeight() - shelfHeight - scrimPadding;
        if (stackEndHeight == 0f) {
            // This should not happen, since even when the shade is empty we show EmptyShadeView
            // but check just in case, so we don't return infinity or NaN.
            return 0f;
        }
        return stackHeight / stackEndHeight;
    }

    /**
     * Returns the top scrim padding, or zero if the SceneContainer flag is enabled.
     */
    private float getScrimTopPaddingOrZero(AmbientState ambientState) {
        if (SceneContainerFlag.isEnabled()) {
            // the scrim padding is set on the notification placeholder
            return 0f;
        }

        boolean shouldUsePadding =
                !ambientState.isOnKeyguard()
                        || (ambientState.isBypassEnabled() && ambientState.isPulseExpanding());
        return shouldUsePadding ? mNotificationScrimPadding : 0f;
    }

    private boolean hasNonClearableNotifs(StackScrollAlgorithmState algorithmState) {
        for (int i = 0; i < algorithmState.visibleChildren.size(); i++) {
            View child = algorithmState.visibleChildren.get(i);
            if (!(child instanceof ExpandableNotificationRow row)) {
                continue;
            }
            if (!row.canViewBeCleared()) {
                return true;
            }
        }
        return false;
    }

    @VisibleForTesting
    void maybeUpdateHeadsUpIsVisible(
            ExpandableViewState viewState,
            boolean isShadeExpanded,
            boolean mustStayOnScreen,
            boolean topVisible,
            float viewEnd,
            float hunMax) {
        if (isShadeExpanded && mustStayOnScreen && topVisible) {
            viewState.headsUpIsVisible = viewEnd < hunMax;
        }
    }

    // TODO(b/172289889) polish shade open from HUN

    /**
     * Populates the {@link ExpandableViewState} for a single child.
     *
     * @param i              The index of the child in
     *                       {@link StackScrollAlgorithmState#visibleChildren}.
     * @param algorithmState The overall output state of the algorithm.
     * @param ambientState   The input state provided to the algorithm.
     */
    protected void updateChild(
            int i,
            StackScrollAlgorithmState algorithmState,
            AmbientState ambientState) {

        ExpandableView view = algorithmState.visibleChildren.get(i);
        ExpandableViewState viewState = view.getViewState();
        viewState.location = ExpandableViewState.LOCATION_UNKNOWN;

        float expansionFraction = getExpansionFractionWithoutShelf(
                algorithmState, ambientState);

        // Add gap between sections.
        final float gap = getGapHeightForChild(ambientState.getSectionProvider(), i, view,
                getPreviousView(i, algorithmState), ambientState.getFractionToShade(),
                ambientState.isOnKeyguard());

        algorithmState.mCurrentYPosition += expansionFraction * gap;
        algorithmState.mCurrentExpandedYPosition += gap;

        // Must set viewState.yTranslation _before_ use.
        // Incoming views have yTranslation=0 by default.
        viewState.setYTranslation(algorithmState.mCurrentYPosition,
                "StackScrollAlgorithm.updateChild.init");

        float stackTop = SceneContainerFlag.isEnabled()
                ? ambientState.getStackScrollTop()
                : ambientState.getStackY();
        float viewEnd = stackTop + viewState.getYTranslation() + viewState.height;
        maybeUpdateHeadsUpIsVisible(viewState, ambientState.isShadeExpanded(),
                view.mustStayOnScreen(),
                // TODO(b/332574413) use the position from the HeadsUpNotificationPlaceholder
                /* topVisible= */ viewState.getYTranslation() >= mNotificationScrimPadding,
                viewEnd, /* hunMax */ ambientState.getMaxHeadsUpTranslation()
        );
        if (view instanceof FooterView) {
            if (SceneContainerFlag.isEnabled()) {
                if (!ambientState.isExpansionChanging()) {
                    final float footerEnd =
                            stackTop + viewState.getYTranslation() + view.getIntrinsicHeight();
                    final boolean noSpaceForFooter = footerEnd > ambientState.getStackCutoff();
                    ((FooterView.FooterViewState) viewState).hideContent =
                            noSpaceForFooter || (ambientState.isClearAllInProgress()
                                    && !hasNonClearableNotifs(algorithmState));
                }
            } else {
                // TODO(b/333445519): shouldBeHidden should reflect whether the shade is closed
                //  already, so we shouldn't need to use ambientState here. However,
                //  currently it doesn't get updated quickly enough and can cause the footer to
                //  flash when closing the shade. As such, we temporarily also check the
                //  ambientState directly.
                if (((FooterView) view).shouldBeHidden() || !ambientState.isShadeExpanded()) {
                    viewState.hidden = true;
                } else {
                    final float footerEnd = algorithmState.mCurrentExpandedYPosition
                            + view.getIntrinsicHeight();
                    final boolean noSpaceForFooter =
                            footerEnd > ambientState.getStackEndHeight();
                    ((FooterView.FooterViewState) viewState).hideContent =
                            noSpaceForFooter || (ambientState.isClearAllInProgress()
                                    && !hasNonClearableNotifs(algorithmState));
                }
            }
        } else {
            if (isEmptyShadeView(view)) {
                float fullHeight = SceneContainerFlag.isEnabled()
                        ? ambientState.getStackCutoff() - ambientState.getStackScrollTop()
                        : ambientState.getLayoutMaxHeight() + mMarginBottom
                        - ambientState.getStackY();
                viewState.setYTranslation((fullHeight - getMaxAllowedChildHeight(view)) / 2f,
                        "StackScrollAlgorithm.updateChild.emptyShade");
            } else if (view != ambientState.getTrackedHeadsUpRow()) {
                if (algorithmState.cardStack) {
                    // Penguin: the cards that do not fit stack up at the bottom instead.
                    viewState.inShelf = false;
                    // As quick settings open over the single shade, the bottom of the stack goes
                    // down off the screen with the cards instead of holding them at its bottom.
                    // Only while the notifications are open: the split QS panel opens alone.
                    algorithmState.stackBottom = stackTop + stackBottom(ambientState)
                            + ambientState.getQsExpansionFraction()
                                    * ambientState.getExpansionFraction() * mHostView.getHeight();
                } else if (ambientState.isExpansionChanging()) {
                    // We later update shelf state, then hide views below the shelf.
                    viewState.hidden = false;
                    viewState.inShelf = algorithmState.firstViewInShelf != null
                            && i >= algorithmState.visibleChildren.indexOf(
                            algorithmState.firstViewInShelf);
                } else if (ambientState.getShelf() != null) {
                    // When pulsing (incoming notification on AOD), innerHeight is 0; clamp all
                    // to shelf start, thereby hiding all notifications (except the first one, which
                    // we later unhide in updatePulsingState)
                    // TODO(b/192348384): merge InnerHeight with StackHeight
                    // Note: Bypass pulse looks different, but when it is not expanding, we need
                    //  to use the innerHeight which doesn't update continuously, otherwise we show
                    //  more notifications than we should during this special transitional states.
                    final float shelfStart = stackBottom(ambientState)
                            - ambientState.getShelf().getIntrinsicHeight()
                            - mPaddingBetweenElements;
                    updateViewWithShelf(view, viewState, shelfStart);
                }
            }
            viewState.height = getMaxAllowedChildHeight(view);
            if (!view.isPinned() && !view.isHeadsUpAnimatingAway()
                    && !ambientState.isPulsingRow(view)) {
                // The expansion fraction should not affect HUNs or pulsing notifications.
                viewState.height *= expansionFraction;
            }
        }

        algorithmState.mCurrentYPosition +=
                expansionFraction * (getMaxAllowedChildHeight(view) + mPaddingBetweenElements);
        algorithmState.mCurrentExpandedYPosition += view.getIntrinsicHeight()
                + mPaddingBetweenElements;

        setLocation(view.getViewState(), algorithmState.mCurrentYPosition, i);
        viewState.setYTranslation(viewState.getYTranslation() + stackTop,
                "StackScrollAlgorithm.updateChild.stackTop");
    }

    private static float stackBottom(AmbientState ambientState) {
        boolean bypassPulseNotExpanding = ambientState.isBypassEnabled()
                && ambientState.isOnKeyguard() && !ambientState.isPulseExpanding();
        return !ambientState.isShadeExpanded()
                || ambientState.getDozeAmount() == 1f
                || bypassPulseNotExpanding
                ? ambientState.getInnerHeight()
                : ambientState.getInterpolatedStackHeight();
    }

    @VisibleForTesting
    void updateViewWithShelf(ExpandableView view, ExpandableViewState viewState, float shelfStart) {
        viewState.setYTranslation(Math.min(viewState.getYTranslation(), shelfStart),
                "StackScrollAlgorithm.updateViewWithShelf");
        if (viewState.getYTranslation() >= shelfStart) {
            viewState.hidden = !view.isExpandAnimationRunning()
                    && !view.hasExpandingChild();
            viewState.inShelf = true;
            // Notifications in the shelf cannot be visible HUNs.
            viewState.headsUpIsVisible = false;
        }
    }

    /**
     * Get the gap height needed for before a view
     *
     * @param sectionProvider the sectionProvider used to understand the sections
     * @param visibleIndex    the visible index of this view in the list
     * @param child           the child asked about
     * @param previousChild   the child right before it or null if none
     * @return the size of the gap needed or 0 if none is needed
     */
    public float getGapHeightForChild(
            SectionProvider sectionProvider,
            int visibleIndex,
            View child,
            View previousChild,
            float fractionToShade,
            boolean onKeyguard) {

        if (childNeedsBundleGap(child, previousChild))  {
            if (childNeedsBundleExpandedGap(child, previousChild)) {
                return mBundleExpandedGapHeight;
            } else {
                return mBundleGapHeight;
            }

        } else if (childNeedsGapHeight(sectionProvider, visibleIndex, child, previousChild)) {
            return getGapForLocation(fractionToShade, onKeyguard,
                    sectionProvider.isGroupingDisabled(child));
        } else {
            return 0;
        }
    }

    private boolean childNeedsBundleGap(View child, View previousChild) {
        return (isBundle(child) || isBundle(previousChild))
                && !(previousChild instanceof SectionHeaderView)
                && !(child instanceof FooterView);
    }

    private boolean childNeedsBundleExpandedGap(View child, View previousChild) {
        return ((isBundle(child) && ((ExpandableNotificationRow) child).isGroupExpanded())
            || (isBundle(previousChild)
                    && ((ExpandableNotificationRow) previousChild).isGroupExpanded()));
    }

    private boolean isBundle(View view) {
        return view instanceof ExpandableNotificationRow
                && ((ExpandableNotificationRow) view).isBundle();
    }

    @VisibleForTesting
    float getGapForLocation(float fractionToShade, boolean onKeyguard, boolean isGroupingDisabled) {
        // Penguin: ColorOS spaces sections like any two cards.
        if (NotifSpacing.isOn()) {
            return 0f;
        }
        final float nominalGapHeight =
                isGroupingDisabled ? mGroupingDisabledSectionGapHeight : mGapHeight;
        final float nominalGapHeightOnLockscreen =
                isGroupingDisabled ? mGroupingDisabledSectionGapHeight : mGapHeightOnLockscreen;

        if (fractionToShade > 0f) {
            return MathUtils.lerp(nominalGapHeightOnLockscreen, nominalGapHeight, fractionToShade);
        }
        if (onKeyguard) {
            return nominalGapHeightOnLockscreen;
        }
        return nominalGapHeight;
    }

    /**
     * Does a given child need a gap, i.e spacing before a view?
     *
     * @param sectionProvider the sectionProvider used to understand the sections
     * @param visibleIndex    the visible index of this view in the list
     * @param child           the child asked about
     * @param previousChild   the child right before it or null if none
     * @return if the child needs a gap height
     */
    private boolean childNeedsGapHeight(
            SectionProvider sectionProvider,
            int visibleIndex,
            View child,
            View previousChild) {
        return (sectionProvider.beginsSection(child, previousChild)
                || sectionProvider.isGroupingDisabled(child))
                && visibleIndex > 0
                && !(previousChild instanceof SectionHeaderView)
                && !(child instanceof FooterView);
    }

    @VisibleForTesting
    void updatePulsingStates(StackScrollAlgorithmState algorithmState,
            AmbientState ambientState) {
        int childCount = algorithmState.visibleChildren.size();
        ExpandableNotificationRow pulsingRow = null;
        for (int i = 0; i < childCount; i++) {
            View child = algorithmState.visibleChildren.get(i);
            if (!(child instanceof ExpandableNotificationRow row)) {
                continue;
            }
            if (!row.showingPulsing() || (i == 0 && ambientState.isPulseExpanding())) {
                continue;
            }
            ExpandableViewState viewState = row.getViewState();
            viewState.hidden = false;
            pulsingRow = row;
        }

        // Set AmbientState#pulsingRow to the current pulsing row when on AOD.
        // Set AmbientState#pulsingRow=null when on lockscreen, since AmbientState#pulsingRow
        // is only used for skipping the unfurl animation for (the notification that was already
        // showing at full height on AOD) during the AOD=>lockscreen transition, where
        // dozeAmount=[1f, 0f). We also need to reset the pulsingRow once it is no longer used
        // because it will interfere with future unfurling animations - for example, during the
        // LS=>AOD animation, the pulsingRow may stay at full height when it should squish with the
        // rest of the stack.
        if (ambientState.getDozeAmount() == 0.0f || ambientState.getDozeAmount() == 1.0f) {
            ambientState.setPulsingRow(pulsingRow);
        }
    }

    private void updateHeadsUpStates(StackScrollAlgorithmState algorithmState,
            AmbientState ambientState) {
        int childCount = algorithmState.visibleChildren.size();

        // Move the tracked heads up into position during the appear animation, by interpolating
        // between the HUN inset (where it will appear as a HUN) and the end position in the shade
        float headsUpTranslation;
        if (SceneContainerFlag.isEnabled()) {
            headsUpTranslation = ambientState.getHeadsUpTop();
            // During the transition from (fullscreen) QuickSettingsScene to the ShadeScene,
            // headsUpTop source changes to ShadeScene's HUNPlaceholder, which causes a jump unless
            // we clamp to the last known headsUpTop in QuickSettingsScene to ensure that the HUN
            // waits at its current position until the new headsUpTop catches up visually.
            if (ambientState.getQsExpansionFraction() == 1.0f) {
                mFullQsHeadsUpTop = headsUpTranslation;
            } else if (ambientState.getQsExpansionFraction() == 0f) {
                mFullQsHeadsUpTop = -1;
            } else if (mFullQsHeadsUpTop != -1 && headsUpTranslation > mFullQsHeadsUpTop) {
                headsUpTranslation = mFullQsHeadsUpTop;
            }
        } else {
            headsUpTranslation = mHeadsUpInset - ambientState.getStackTopMargin();
        }
        ExpandableNotificationRow trackedHeadsUpRow = ambientState.getTrackedHeadsUpRow();
        if (trackedHeadsUpRow != null) {
            ExpandableViewState childState = trackedHeadsUpRow.getViewState();
            if (childState != null) {
                float endPos = childState.getYTranslation() - ambientState.getStackTranslation();
                childState.setYTranslation(MathUtils.lerp(
                        headsUpTranslation, endPos, ambientState.getAppearFraction()),
                        "StackScrollAlgorithm.updateHeadsUpStates.tracked");
            }
        }

        ExpandableNotificationRow topHeadsUpEntry = null;
        int cyclingInHunHeight = -1;
        for (int i = 0; i < childCount; i++) {
            View child = algorithmState.visibleChildren.get(i);
            if (!(child instanceof ExpandableNotificationRow row)) {
                continue;
            }
            final boolean isCyclingOut = NotificationHeadsUpCycling.isEnabled()
                    && isCyclingOut(row, ambientState);
            if (!(row.isHeadsUp() || row.isHeadsUpAnimatingAway()
                    || (SceneContainerFlag.isEnabled() && isCyclingOut))) {
                continue;
            }
            ExpandableViewState childState = row.getViewState();
            final float stackY = childState.getYTranslation();
            boolean shouldSetTopHeadsUpEntry;
            if (SceneContainerFlag.isEnabled()) {
                shouldSetTopHeadsUpEntry = row.isHeadsUp();
            } else {
                shouldSetTopHeadsUpEntry = row.mustStayOnScreen();
            }
            if (topHeadsUpEntry == null && shouldSetTopHeadsUpEntry
                    && !childState.headsUpIsVisible) {
                topHeadsUpEntry = row;
                childState.location = ExpandableViewState.LOCATION_FIRST_HUN;
            }
            boolean isTopEntry = topHeadsUpEntry == row;
            float unmodifiedEndLocation = childState.getYTranslation() + childState.height;
            if (mIsExpanded) {
                if (SceneContainerFlag.isEnabled()) {
                    if (shouldHunBeVisibleWhenScrolled(row.mustStayOnScreen(),
                            childState.headsUpIsVisible, row.showingPulsing(),
                            ambientState.isOnKeyguard(), row.getEntryAdapter().canPeek())) {
                        // the height of this child before clamping it to the top
                        float unmodifiedChildHeight = childState.height;

                        // When HUN first shows above QS overlay in dual shade, we need to snap the
                        // HUN to the correct Y position from the placeholder.
                        boolean isHunToShadeTransition = ambientState.getTrackedHeadsUpRow() == row;
                        if (ambientState.shouldApplyHunTranslation() && !isHunToShadeTransition) {
                            childState.setYTranslation(headsUpTranslation,
                                    "StackScrollAlgorithm.updateHeadsUpStates.applyHunTranslation");
                        }
                        clampHunToTop(
                                /* headsUpTop = */ headsUpTranslation,
                                /* collapsedHeight = */ row.getCollapsedHeight(),
                                /* viewState = */ childState
                        );
                        float baseZ = ambientState.getBaseZHeight();
                        if (headsUpTranslation > ambientState.getStackScrollTop()
                                && ambientState.getExpansionFraction() < 1f
                                && row.isAboveShelf()) {
                            // HUN displayed outside of the stack during transition from Gone/LS,
                            // or when the stack is not expanded at all; add a shadow that
                            // corresponds to the transition progress.
                            float fraction = 1 - ambientState.getExpansionFraction();
                            childState.setZTranslation(baseZ + fraction * mPinnedZTranslationExtra);
                        } else if (headsUpTranslation < ambientState.getStackScrollTop()
                                && ambientState.getQsExpansionFraction() > 0f
                                && row.isAboveShelf()) {
                            // HUN displayed outside of the stack during transition to/from QS, or
                            // over a fully expanded QS; add a shadow that corresponds to the
                            // transition progress.
                            float fraction = ambientState.getQsExpansionFraction();
                            childState.setZTranslation(baseZ + fraction * mPinnedZTranslationExtra);
                        } else if (headsUpTranslation > ambientState.getStackScrollTop()) {
                            // HUN displayed within the stack, add a shadow if it overlaps with
                            // other elements.
                            //
                            // Views stack vertically from the top. Add the HUN's original height
                            // (before clamping) to the stack top, to determine the starting
                            // point for the remaining content.
                            float scrollingContentTop =
                                    ambientState.getStackScrollTop() + unmodifiedChildHeight;
                            updateZTranslationForHunInStack(
                                    /* scrollingContentTop = */ scrollingContentTop,
                                    /* scrollingContentTopPadding = */ mGapHeight,
                                    /* baseZ = */ baseZ,
                                    /* viewState = */ childState
                            );
                        } else {
                            childState.setZTranslation(baseZ);
                        }
                        if (isTopEntry && row.isAboveShelf()) {
                            float headsUpBottom = mHeadsUpAnimator.getHeadsUpAppearHeightBottom();
                            clampHunToMaxTranslation(
                                    /* headsUpTop =  */ headsUpTranslation,
                                    /* headsUpBottom =  */ headsUpBottom,
                                    /* viewState = */ childState
                            );
                            updateCornerRoundnessForPinnedHun(row,
                                    ambientState.getStackScrollTop());
                            childState.hidden = false;
                        }
                    }
                } else {
                    if (shouldHunBeVisibleWhenScrolled(row.mustStayOnScreen(),
                            childState.headsUpIsVisible, row.showingPulsing(),
                            ambientState.isOnKeyguard(), row.getEntryAdapter().canPeek())) {
                        // Ensure that the heads up is always visible even when scrolled off.
                        // NSSL y starts at top of screen in non-split-shade, but below the qs
                        // offset
                        // in split shade, so we only need to inset by the scrim padding in split
                        // shade.
                        final float clampInset = ambientState.getUseSplitShade()
                                ? mNotificationScrimPadding : mQuickQsOffsetHeight;
                        clampHunToTop(clampInset, ambientState.getStackTranslation(),
                                row.getCollapsedHeight(), childState);
                        if (isTopEntry && row.isAboveShelf()) {
                            // the first hun can't get off screen.
                            clampHunToMaxTranslation(ambientState, row, childState);
                            updateCornerRoundnessForPinnedHun(row, ambientState.getStackY());
                            childState.hidden = false;
                        }
                    }
                }
            }
            if (row.isPinned()) {
                // Make sure row yTranslation is at at least the HUN yTranslation,
                // which accounts for AmbientState.stackTopMargin in split-shade.
                // Once we start opening the shade, we keep the previously calculated translation.
                childState.setYTranslation(
                        Math.max(childState.getYTranslation(), headsUpTranslation),
                        "StackScrollAlgorithm.updateHeadsUpStates.pinned");
                childState.height = Math.max(row.getIntrinsicHeight(), childState.height);
                if (NotificationHeadsUpCycling.isEnabled()) {
                    if (isCyclingIn(row, ambientState)) {
                        if (cyclingInHunHeight == -1) {
                            cyclingInHunHeight = childState.height;
                        }
                    }
                }
                childState.hidden = false;
                ExpandableViewState topState =
                        topHeadsUpEntry == null ? null : topHeadsUpEntry.getViewState();
                if (topState != null && !isTopEntry && (!mIsExpanded
                        || unmodifiedEndLocation > topState.getYTranslation() + topState.height)) {
                    // Ensure that a headsUp doesn't vertically extend further than the heads-up at
                    // the top most z-position
                    childState.height = row.getIntrinsicHeight();
                }

                // heads up notification show and this row is the top entry of heads up
                // notifications. i.e. this row should be the only one row that has input field
                // To check if the row need to do translation according to scroll Y
                // heads up show full of row's content and any scroll y indicate that the
                // translationY need to move up the HUN.
                if (!mIsExpanded && isTopEntry && ambientState.getScrollY() > 0) {
                    childState.setYTranslation(
                            childState.getYTranslation() - ambientState.getScrollY(),
                            "StackScrollAlgorithm.updateHeadsUpStates.scroll");
                }
                if (SceneContainerFlag.isEnabled()) {
                    moveHunToStackWhileExpanding(ambientState, stackY, childState);
                }
            }
            if (row.isHeadsUpAnimatingAway() || isCyclingOut) {
                if (isCyclingOut) {
                    // If the two HUNs in the cycling animation have different heights, we need
                    // an extra y translation to align the animation.
                    int extraTranslation;
                    extraTranslation = cyclingInHunHeight >= childState.height
                            ? cyclingInHunHeight - childState.height : 0;
                    extraTranslation += mHeadsUpCyclingPadding;
                    float inSpaceTranslation = Math.max(childState.getYTranslation(),
                            headsUpTranslation);
                    childState.setYTranslation(inSpaceTranslation + extraTranslation,
                            "StackScrollAlgorithm.updateHeadsUpStates.cyclingOut");
                    cyclingInHunHeight = -1;
                } else if (!ambientState.isDozing()) {
                    boolean shouldHunAppearFromBottom =
                            shouldHunAppearFromBottom(ambientState, childState);
                    int yTranslation =
                            mHeadsUpAnimator.getHeadsUpYTranslation(
                                    shouldHunAppearFromBottom,
                                    row.hasStatusBarChipDuringHeadsUpAnimation());
                    childState.setYTranslation(yTranslation,
                            "StackScrollAlgorithm.updateHeadsUpStates.notDozing");
                } else {
                    // Make sure row yTranslation is at maximum the HUN yTranslation,
                    // which accounts for AmbientState.stackTopMargin in split-shade.
                    childState.setYTranslation(
                            Math.max(childState.getYTranslation(), headsUpTranslation),
                            "StackScrollAlgorithm.updateHeadsUpStates.limitMax");
                }
                // keep it visible for the animation
                childState.hidden = false;
            }
        }
    }

    @VisibleForTesting
    boolean shouldHunBeVisibleWhenScrolled(boolean mustStayOnScreen, boolean headsUpIsVisible,
            boolean showingPulsing, boolean isOnKeyguard, boolean headsUpOnKeyguard) {
        return mustStayOnScreen && !headsUpIsVisible
                && !showingPulsing
                && (!isOnKeyguard || headsUpOnKeyguard);
    }

    /**
     * When shade is open and we are scrolled to the bottom of notifications,
     * clamp incoming HUN in its collapsed form, right below qs offset.
     * Transition pinned collapsed HUN to full height when scrolling back up.
     */
    @VisibleForTesting
    void clampHunToTop(float clampInset, float stackTranslation, float collapsedHeight,
            ExpandableViewState viewState) {
        SceneContainerFlag.assertInLegacyMode();
        clampHunToTop(clampInset + stackTranslation, collapsedHeight, viewState);
    }

    @VisibleForTesting
    void clampHunToTop(float headsUpTop, float collapsedHeight, ExpandableViewState viewState) {
        final float newTranslation = Math.max(headsUpTop, viewState.getYTranslation());

        // Transition from collapsed pinned state to fully expanded state
        // when the pinned HUN approaches its actual location (when scrolling back to top).
        final float distToRealY = newTranslation - viewState.getYTranslation();
        final float availableHeight = viewState.height - distToRealY;

        viewState.setYTranslation(newTranslation, "StackScrollAlgorithm.clampHunToTop");
        viewState.height = (int) Math.max(availableHeight, collapsedHeight);
    }

    /**
     * Fade pinned HUNs out and back in with the stack while the shade opens, so they don't jump at
     * the end.
     */
    private static boolean isHunMovingToStack(AmbientState ambientState) {
        return ambientState.getExpansionFraction() > 0f
                && ambientState.getQsExpansionFraction() == 0f
                && !ambientState.isOnKeyguard();
    }

    private void moveHunToStackWhileExpanding(AmbientState ambientState, float stackY,
            ExpandableViewState viewState) {
        if (!isHunMovingToStack(ambientState)) return;
        final float progress = MathUtils.constrain(
                ambientState.getExpansionFraction() / HUN_TO_STACK_FADE_OUT_END, 0f, 1f);
        viewState.setYTranslation(MathUtils.lerp(viewState.getYTranslation(), stackY, progress),
                "StackScrollAlgorithm.moveHunToStackWhileExpanding");
    }

    private static float hunToStackAlpha(AmbientState ambientState) {
        final float fraction = ambientState.getExpansionFraction();
        if (fraction < HUN_TO_STACK_FADE_OUT_END) {
            return 1f - fraction / HUN_TO_STACK_FADE_OUT_END;
        }
        final float fadeIn = MathUtils.constrain((fraction - HUN_TO_STACK_FADE_IN_START)
                / (HUN_TO_STACK_FADE_IN_END - HUN_TO_STACK_FADE_IN_START), 0f, 1f);
        return fadeIn * ambientState.getPlaceholderAlpha();
    }

    @VisibleForTesting
    void updateZTranslationForHunInStack(float scrollingContentTop,
            float scrollingContentTopPadding, float baseZ, ExpandableViewState viewState) {
        if (SceneContainerFlag.isUnexpectedlyInLegacyMode()) return;
        float hunBottom = viewState.getYTranslation() + viewState.height;
        float overlap = Math.max(0f, hunBottom - scrollingContentTop);

        float shadowFraction = 1f;
        if (scrollingContentTopPadding > 0f) {
            // scrollingContentTopPadding makes a gap between the bottom of the HUN and the top
            // of the scrolling content. Use this to animate to the full shadow.
            shadowFraction = Math.clamp(overlap / scrollingContentTopPadding, 0f, 1f);
        }

        if (overlap > 0.0f) {
            // add a shadow to this HUN, because it overlaps with the scrolling stack
            viewState.setZTranslation(baseZ + shadowFraction * mPinnedZTranslationExtra);
        }
    }

    // Pin HUN to bottom of expanded QS
    // while the rest of notifications are scrolled offscreen.
    private void clampHunToMaxTranslation(AmbientState ambientState, ExpandableNotificationRow row,
            ExpandableViewState childState) {
        SceneContainerFlag.assertInLegacyMode();
        float maxHeadsUpTranslation = ambientState.getMaxHeadsUpTranslation();
        final float maxShelfPosition =
                ambientState.getInnerHeight()
                        + ambientState.getTopPadding()
                        + ambientState.getStackTranslation();
        maxHeadsUpTranslation = Math.min(maxHeadsUpTranslation, maxShelfPosition);

        final float bottomPosition = maxHeadsUpTranslation - row.getCollapsedHeight();
        final float newTranslation = Math.min(childState.getYTranslation(), bottomPosition);
        childState.height = (int) Math.min(childState.height, maxHeadsUpTranslation
                - newTranslation);
        childState.setYTranslation(newTranslation,
                "StackScrollAlgorithm.clampHunToMaxTranslation.legacy");
    }

    private void clampHunToMaxTranslation(float headsUpTop, float headsUpBottom,
            ExpandableViewState viewState) {
        if (SceneContainerFlag.isUnexpectedlyInLegacyMode()) return;
        final float maxHeight = Math.max(0f, headsUpBottom - headsUpTop);
        viewState.setYTranslation(Math.min(headsUpTop, viewState.getYTranslation()),
                "StackScrollAlgorithm.clampHunToMaxTranslation");
        viewState.height = (int) Math.min(maxHeight, viewState.height);
    }

    private void updateCornerRoundnessForPinnedHun(ExpandableNotificationRow row, float stackTop) {
        // Animate pinned HUN bottom corners to and from original roundness.
        final float originalCornerRadius =
                row.isLastInSection() ? 1f : (mSmallCornerRadius / mLargeCornerRadius);
        final float bottomValue = computeCornerRoundnessForPinnedHun(mHostView.getHeight(),
                stackTop, getMaxAllowedChildHeight(row), originalCornerRadius);
        row.requestBottomRoundness(bottomValue, STACK_SCROLL_ALGO);
        row.addOnDetachResetRoundness(STACK_SCROLL_ALGO);
    }

    @VisibleForTesting
    float computeCornerRoundnessForPinnedHun(float hostViewHeight, float stackY,
            float viewMaxHeight, float originalCornerRadius) {

        // Compute y where corner roundness should be in its original unpinned state.
        // We use view max height because the pinned collapsed HUN expands to max height
        // when it becomes unpinned.
        final float originalRoundnessY = hostViewHeight - viewMaxHeight;

        final float distToOriginalRoundness = Math.max(0f, stackY - originalRoundnessY);
        final float progressToPinnedRoundness = Math.min(1f,
                distToOriginalRoundness / viewMaxHeight);

        return MathUtils.lerp(originalCornerRadius, 1f, progressToPinnedRoundness);
    }

    protected int getMaxAllowedChildHeight(View child) {
        if (child instanceof ExpandableView expandableView) {
            return expandableView.getIntrinsicHeight();
        }
        return child == null ? mCollapsedSize : child.getHeight();
    }

    /**
     * Calculate the Z positions for all children based on the number of items in both stacks and
     * save it in the resultState
     *
     * @param algorithmState The state in which the current pass of the algorithm is currently in
     * @param ambientState   The ambient state of the algorithm
     */
    private void updateZValuesForState(StackScrollAlgorithmState algorithmState,
            AmbientState ambientState) {
        int childCount = algorithmState.visibleChildren.size();
        float childrenOnTop = 0.0f;

        int topHunIndex = -1;
        for (int i = 0; i < childCount; i++) {
            ExpandableView child = algorithmState.visibleChildren.get(i);
            if (child instanceof ActivatableNotificationView
                    && (child.isAboveShelf() || child.showingPulsing())) {
                topHunIndex = i;
                break;
            }
        }

        for (int i = childCount - 1; i >= 0; i--) {
            childrenOnTop = updateChildZValue(i, childrenOnTop,
                    algorithmState, ambientState, i == topHunIndex);
        }
    }

    /**
     * Calculate and update the Z positions for a given child. We currently only give shadows to
     * HUNs to distinguish a HUN from its surroundings.
     *
     * @param isTopHun      Whether the child is a top HUN. A top HUN means a HUN that shows on the
     *                      vertically top of screen. Top HUNs should have drop shadows
     * @param childrenOnTop It is greater than 0 when there's an existing HUN that is elevated
     * @return childrenOnTop The decimal part represents the fraction of the elevated HUN's height
     * that overlaps with QQS Panel. The integer part represents the count of
     * previous HUNs whose Z positions are greater than 0.
     */
    protected float updateChildZValue(int i, float childrenOnTop,
            StackScrollAlgorithmState algorithmState,
            AmbientState ambientState,
            boolean isTopHun) {
        ExpandableView child = algorithmState.visibleChildren.get(i);
        ExpandableViewState childViewState = child.getViewState();
        float baseZ = ambientState.getBaseZHeight();

        if (SceneContainerFlag.isEnabled()) {
            // SceneContainer simplifies this logic, because:
            // - there are no overlapping HUNs anymore, no need for multiplying their shadows
            // - shadows for HUNs overlapping with the stack are now set from updateHeadsUpStates
            if (child.isPinned()
                    || (child.mustStayOnScreen() && ambientState.isDozing())
                    || ambientState.getTrackedHeadsUpRow() == child) {
                childrenOnTop++;
                childViewState.setZTranslation(baseZ + childrenOnTop * mPinnedZTranslationExtra);
            } else {
                // set baseZ for every notification
                childViewState.setZTranslation(baseZ);
            }
        } else {
            if (child.mustStayOnScreen() && !childViewState.headsUpIsVisible
                    && !ambientState.isDozingAndNotPulsing(child)
                    && childViewState.getYTranslation() < ambientState.getTopPadding()
                    + ambientState.getStackTranslation()) {

                if (childrenOnTop != 0.0f) {
                    // To elevate the later HUN over previous HUN when multiple HUNs exist
                    childrenOnTop++;
                } else if (ambientState.isShadeExpanded()) {
                    // Handles HUN shadow when Shade is opened, and AmbientState.mScrollY > 0
                    // Calculate the HUN's z-value based on its overlapping fraction with QQS Panel.
                    // When scrolling down shade to make HUN back to in-position in Notif Panel,
                    // The overlapping fraction goes to 0, and shadows hides gradually.
                    float overlap = ambientState.getTopPadding()
                            + ambientState.getStackTranslation() - childViewState.getYTranslation();
                    // To prevent over-shadow during HUN entry
                    childrenOnTop += Math.min(
                            1.0f,
                            overlap / childViewState.height
                    );
                } else {
                    // Increment by one to add the full shadow when the shade is closed.
                    childrenOnTop++;
                }
                childViewState.setZTranslation(baseZ
                        + childrenOnTop * mPinnedZTranslationExtra);
            } else if (isTopHun) {
                // In case this is a new view that has never been measured before, we don't want to
                // elevate if we are currently expanded more than the notification
                int shelfHeight = ambientState.getShelf() == null ? 0 :
                        ambientState.getShelf().getIntrinsicHeight();
                float shelfStart = ambientState.getInnerHeight()
                        - shelfHeight + ambientState.getTopPadding()
                        + ambientState.getStackTranslation();
                float notificationEnd =
                        childViewState.getYTranslation() + child.getIntrinsicHeight()
                                + mPaddingBetweenElements;
                if (shelfStart > notificationEnd) {
                    // When the notification doesn't overlap with Notification Shelf,
                    // there's no shadow
                    childViewState.setZTranslation(baseZ);
                } else {
                    // Give shadow to the notification if it overlaps with Notification Shelf
                    float factor = (notificationEnd - shelfStart) / shelfHeight;
                    if (Float.isNaN(factor)) { // Avoid problems when the above is 0/0.
                        factor = 1.0f;
                    }
                    factor = Math.min(factor, 1.0f);
                    childViewState.setZTranslation(baseZ + factor * mPinnedZTranslationExtra);
                }
            } else {
                childViewState.setZTranslation(baseZ);
            }
        }

        // While HUN is showing and Shade is closed: headerVisibleAmount stays 0, shadow stays.
        // During HUN-to-Shade (eg. dragging down HUN to open Shade): headerVisibleAmount goes
        // gradually from 0 to 1, shadow hides gradually.
        // Header visibility is a deprecated concept, we are using headerVisibleAmount only because
        // this value nicely goes from 0 to 1 during the HUN-to-Shade process.

        childViewState.setZTranslation(childViewState.getZTranslation()
                + (1.0f - child.getHeaderVisibleAmount()) * mPinnedZTranslationExtra);
        return childrenOnTop;
    }

    public void setIsExpanded(boolean isExpanded) {
        this.mIsExpanded = isExpanded;
    }

    public static class StackScrollAlgorithmState {

        /**
         * The scroll position of the algorithm (absolute scrolling).
         */
        public int scrollY;

        /**
         * First view in shelf.
         */
        public ExpandableView firstViewInShelf;

        /**
         * Penguin: whether the notifications that do not fit stack up as cards at
         * {@link #stackBottom} instead of going into the shelf.
         */
        public boolean cardStack;

        /** Penguin: the bottom of the stack, where the cards that do not fit pile up. */
        public float stackBottom;

        /**
         * The children from the host view which are not gone.
         */
        public final ArrayList<ExpandableView> visibleChildren = new ArrayList<>();

        /**
         * Y position of the current view during updating children
         * with expansion factor applied.
         */
        private float mCurrentYPosition;

        /**
         * Y position of the current view during updating children
         * without applying the expansion factor.
         */
        private float mCurrentExpandedYPosition;
    }

    /**
     * Interface for telling the SSA when a new notification section begins (so it can add in
     * appropriate margins).
     */
    public interface SectionProvider {
        /**
         * True if this view starts a new "section" of notifications, such as the gentle
         * notifications section. False if sections are not enabled.
         */
        boolean beginsSection(@NonNull View view, @Nullable View previous);

        /**
         * True if grouping views is disabled for the section in which view is.
         * False if grouping is enabled.
         */
        boolean isGroupingDisabled(@NonNull View view);
    }
    /**
     * Interface for telling the StackScrollAlgorithm information about the bypass state
     */
    public interface BypassController {
        /**
         * True if bypass is enabled.  Note that this is always false if face auth is not enabled.
         */
        boolean isBypassEnabled();
    }
}
