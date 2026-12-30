/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.volume.dialog.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.children
import androidx.core.view.isGone
import com.android.systemui.res.R
import java.util.WeakHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val MIN_BUTTON_SCALE = 0.67f

/**
 * Root of the vertical volume dialog. Keeps the slider [sliderMargin] away from the edges of the
 * window, unless the ringer drawer above it or the buttons under it need the space.
 */
class VolumeDialogLayout
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    ConstraintLayout(context, attrs, defStyleAttr) {

    /** Distance from the slider to the top and the bottom of the window, insets included. */
    var sliderMargin: Int = px(R.dimen.volume_dialog_slider_vertical_margin)
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    private val minSliderHeight = px(R.dimen.volume_dialog_slider_min_height)
    private val buttonSizes = WeakHashMap<View, ButtonSize>()

    private lateinit var slider: View
    private lateinit var topSection: View
    private lateinit var ringerDrawer: ViewGroup
    private lateinit var bottomSection: ViewGroup

    override fun onFinishInflate() {
        super.onFinishInflate()
        slider = requireViewById(R.id.volume_dialog_main_slider_container)
        topSection = requireViewById(R.id.volume_dialog_top_section_container)
        ringerDrawer = requireViewById(R.id.volume_ringer_drawer)
        bottomSection = requireViewById(R.id.volume_dialog_bottom_section_container)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            fitHeight(MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun fitHeight(height: Int) {
        val params = slider.layoutParams as LayoutParams
        val above = heightAbove()
        val buttons = buttonsHeight()
        val gaps =
            px(R.dimen.volume_dialog_components_spacing) +
                px(R.dimen.volume_dialog_background_margin)

        var top = max(0, sliderMargin - paddingTop)
        var bottom = max(0, sliderMargin - paddingBottom)
        var scale = 1f
        val free = height - top - bottom
        val sliderHeight = min(free, params.matchConstraintMaxHeight)
        val over = top + ((free - sliderHeight) * params.verticalBias).toInt()
        val under = height - over - sliderHeight
        if (sliderHeight < minSliderHeight || over < above || under < buttons + gaps) {
            val missing = minSliderHeight - (height - above - buttons - gaps)
            if (missing > 0 && buttons > 0) {
                scale = ((buttons - missing) / buttons.toFloat()).coerceIn(MIN_BUTTON_SCALE, 1f)
            }
            top = above
            bottom = (buttons * scale).roundToInt() + gaps
        }

        var changed = scaleButtons(scale)
        if (params.topMargin != top || params.bottomMargin != bottom) {
            params.topMargin = top
            params.bottomMargin = bottom
            slider.layoutParams = params
            changed = true
        }
        if (changed) requestLayout()
    }

    /** Space the open ringer drawer takes above the slider. */
    private fun heightAbove(): Int {
        if (topSection.isGone) return 0
        if (ringerDrawer.isGone) {
            return -resources.getDimensionPixelOffset(R.dimen.volume_dialog_background_top_margin)
        }
        val margin = px(R.dimen.volume_dialog_background_margin)
        val drawer =
            if (resources.getBoolean(R.bool.volume_dialog_ringer_drawer_should_open_to_the_side)) {
                px(R.dimen.volume_dialog_width)
            } else {
                // The first child is the background.
                px(R.dimen.volume_dialog_ringer_drawer_button_size) *
                    max(1, ringerDrawer.childCount - 1) + 2 * margin
            }
        return drawer - margin + px(R.dimen.volume_dialog_components_spacing)
    }

    /** Full height of the buttons down to the last one that shows. */
    private fun buttonsHeight(): Int {
        var height = 0
        var shown = 0
        for (button in bottomSection.children) {
            if (button.isGone) continue
            height += button.fullSize().height
            if (button.alpha > 0f) shown = height
        }
        return shown
    }

    private fun scaleButtons(scale: Float): Boolean {
        var changed = false
        for (button in bottomSection.children) {
            val size = button.fullSize()
            val width = (size.width * scale).roundToInt()
            val height = (size.height * scale).roundToInt()
            val params = button.layoutParams
            if (params.width == width && params.height == height) continue
            size.shownWidth = width
            size.shownHeight = height
            params.width = width
            params.height = height
            button.layoutParams = params
            changed = true
        }
        return changed
    }

    private fun View.fullSize(): ButtonSize {
        val params = layoutParams
        val known = buttonSizes[this]
        if (
            known != null &&
                known.shownWidth == params.width &&
                known.shownHeight == params.height
        ) {
            return known
        }
        return ButtonSize(params.width, params.height).also { buttonSizes[this] = it }
    }

    private fun px(id: Int): Int = resources.getDimensionPixelSize(id)

    private class ButtonSize(val width: Int, val height: Int) {
        var shownWidth = width
        var shownHeight = height
    }
}
