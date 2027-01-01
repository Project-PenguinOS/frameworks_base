/*
 * Copyright (C) 2025 AxionOS Project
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
package com.android.systemui.statusbar.policy.networkspeed

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.util.AttributeSet
import android.util.Log
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.android.systemui.plugins.DarkIconDispatcher
import com.android.systemui.res.R
import com.android.systemui.statusbar.StatusBarIconView
import com.android.systemui.statusbar.StatusIconDisplayable
import com.android.systemui.statusbar.policy.NetworkSpeedController
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

class NetworkSpeedView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs), StatusIconDisplayable {

    companion object {
        private const val TAG = "NetworkSpeedView"


        fun fromContext(context: Context, slot: String, blocked: Boolean): NetworkSpeedView {
            val view = LayoutInflater.from(context)
                .inflate(R.layout.network_speed_view, null) as NetworkSpeedView
            view.setSlot(slot)
            view.isBlocked = blocked
            return view
        }
    }

    private var isBlocked: Boolean = false
    private var speedNumber: TextView? = null
    private var speedUnit: TextView? = null
    private lateinit var speedText: FrameLayout
    private lateinit var dotView: StatusBarIconView
    private var slot: String = NetworkSpeedController.SLOT_NETWORK_SPEED
    private var speed: Long = 0L
    private var iconTint: Int = -1
    private var isStaticDrawableColor: Boolean = false
    private var visibleState: Int = 0
    private var layoutLeft: Int = -1
    private var darkIntensity: Float = 0f
    private var tintArea: MutableList<Rect> = mutableListOf()
    private var state: NetworkSpeedIconState? = null
    private var visibleByPolicy = true

    override fun onFinishInflate() {
        super.onFinishInflate()
        speedNumber = findViewById(R.id.number)
        speedUnit = findViewById(R.id.unit)
        speedText = findViewById(R.id.network_speed_text)
        applySystemFont()
        initDotView()
    }

    private fun initDotView() {
        dotView = StatusBarIconView(context, slot, null)
        dotView.visibleState = StatusBarIconView.STATE_ICON
        dotView.visibility = View.GONE

        val size = context.resources.getDimensionPixelSize(R.dimen.status_bar_icon_size)
        val layoutParams = LayoutParams(size, size).apply {
            gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
        }
        addView(dotView, layoutParams)
    }

    private fun speedChanged(newSpeed: Long) {
        if (newSpeed < 0) return

        speed = newSpeed
        val (number, unit) = formatSpeed(speed)
        if (state?.singleLine == true) {
            // One line: the unit follows the number, a size smaller.
            val text = SpannableString("$number $unit")
            text.setSpan(
                AbsoluteSizeSpan(Math.round(resources.getDimension(
                    R.dimen.network_speed_single_line_unit_text_size) * scale())),
                number.length, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            speedNumber?.text = text
        } else {
            speedNumber?.text = number
            speedUnit?.text = unit
        }
        contentDescription = "$number $unit"
    }

    /**
     * Formats as OxygenOS does: below 1 KB/s still in KB/s, three significant digits
     * (0.00, 1.23, 12.3, 123) and an upper-case unit.
     */
    private fun formatSpeed(bytes: Long): Pair<String, String> {
        val units = arrayOf("KB/S", "MB/S", "GB/S")
        var value = bytes / 1024.0
        var unit = 0
        while (unit < units.lastIndex && value >= 999.995) {
            value /= 1024.0
            unit++
        }
        val format = DecimalFormat("##0.00", DecimalFormatSymbols(Locale.ROOT))
        format.roundingMode = RoundingMode.HALF_UP
        val digits = format.format(value)
        val number = digits.substring(0, minOf(digits.length, if (value >= 100.0) 3 else 4))
        return number to units[unit]
    }

    /** Uses the font chosen in the system font setting, in bold like OxygenOS. */
    private fun applySystemFont() {
        val family = resources.getString(com.android.internal.R.string.config_headlineFontFamily)
            .ifEmpty { "sans-serif" }
        val typeface = Typeface.create(Typeface.create(family, Typeface.NORMAL), 700, false)
        speedNumber?.typeface = typeface
        speedUnit?.typeface = typeface
    }

    fun setSlot(slot: String) {
        this.slot = slot
    }

    override fun getSlot(): String = slot

    override fun setVisibleState(state: Int, animate: Boolean) {
        if (this.visibleState == state) return

        this.visibleState = state
        when (state) {
            0 -> {
                speedNumber?.visibility = View.VISIBLE
                speedUnit?.visibility = if (this.state?.singleLine == true) View.GONE else View.VISIBLE
                dotView.visibility = View.GONE
            }
            1 -> {
                speedNumber?.visibility = View.INVISIBLE
                speedUnit?.visibility = View.INVISIBLE
                dotView.visibility = View.VISIBLE
            }
            else -> {
                speedNumber?.visibility = View.INVISIBLE
                speedUnit?.visibility = View.INVISIBLE
                dotView.visibility = View.INVISIBLE
            }
        }
    }

    override fun getVisibleState(): Int = visibleState

    override fun isIconVisible(): Boolean = state?.isVisible() ?: false

    override fun setDecorColor(color: Int) {
        dotView.setDecorColor(color)
    }

    fun setIconTint(tint: Int) {
        speedNumber?.setTextColor(tint)
        speedUnit?.setTextColor(tint)
    }

    override fun setStaticDrawableColor(color: Int) {
        isStaticDrawableColor = true
        setIconTint(color)
        dotView.setDecorColor(color)
    }

    override fun onDarkChanged(area: ArrayList<Rect>, darkIntensity: Float, tint: Int) {
        if (isStaticDrawableColor) return

        tintArea.clear()
        tintArea.addAll(area)
        iconTint = tint
        this.darkIntensity = darkIntensity

        val appliedTint = DarkIconDispatcher.getTint(area, this, tint)
        setIconTint(appliedTint)
        dotView.setDecorColor(tint)
        dotView.setIconColor(tint, false)
    }

    fun applyNetworkState(newState: NetworkSpeedIconState?) {
        if (newState == null) {
            visibility = View.GONE
            state = null
            return
        }

        val relayout = state == null || state?.singleLine != newState.singleLine ||
            state?.textScale != newState.textScale
        state = newState.copy()
        if (relayout) updateTextLayout(newState.singleLine)
        updateVisibility()

        if (newState.isVisible()) {
            speedChanged(newState.getSpeedText())
        }
    }

    fun setVisibleByPolicy(visible: Boolean) {
        if (visibleByPolicy == visible) return
        visibleByPolicy = visible
        updateVisibility()
    }

    private fun updateVisibility() {
        visibility = when {
            state?.isVisible() != true -> View.GONE
            !visibleByPolicy -> View.INVISIBLE
            else -> View.VISIBLE
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val padding = resources.getDimensionPixelSize(R.dimen.network_speed_view_padding)
        setPaddingRelative(padding, paddingTop, padding, paddingBottom)
        applySystemFont()
        updateTextLayout(state?.singleLine ?: false)
        if (state?.isVisible() == true) speedChanged(speed)
        val size = resources.getDimensionPixelSize(R.dimen.status_bar_icon_size)
        dotView.layoutParams = dotView.layoutParams.apply {
            width = size
            height = size
        }
    }

    private fun scale(): Float = (state?.textScale ?: 100) / 100f

    private fun updateTextLayout(singleLine: Boolean) {
        val scale = scale()
        speedText.minimumWidth = if (singleLine) 0
            else Math.round(resources.getDimension(R.dimen.network_speed_view_width) * scale)
        // The icon row is as tall as its tallest icon, so ask for the height of both lines.
        speedText.minimumHeight = if (singleLine) 0
            else Math.round(resources.getDimension(R.dimen.network_speed_view_height) * scale)
        speedNumber?.let { number ->
            // Moved apart rather than given a share of the row each, which can be less than the
            // text needs and cuts it off.
            number.translationY = if (singleLine) 0f
                else -resources.getDimension(R.dimen.network_speed_number_offset) * scale
            number.setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(
                if (singleLine) R.dimen.network_speed_single_line_text_size
                else R.dimen.network_speed_text_size) * scale)
        }
        speedUnit?.let { unit ->
            unit.translationY = resources.getDimension(R.dimen.network_speed_unit_offset) * scale
            unit.setTextSize(TypedValue.COMPLEX_UNIT_PX,
                resources.getDimension(R.dimen.network_speed_unit_text_size) * scale)
        }
        speedUnit?.visibility = when {
            singleLine -> View.GONE
            visibleState == 0 -> View.VISIBLE
            else -> View.INVISIBLE
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (!isStaticDrawableColor && (changed || layoutLeft != left)) {
            layoutLeft = left
            setIconTint(DarkIconDispatcher.getTint(ArrayList(tintArea), this, iconTint))
        }
    }

    override fun isIconBlocked(): Boolean {
        return isBlocked
    }
}
