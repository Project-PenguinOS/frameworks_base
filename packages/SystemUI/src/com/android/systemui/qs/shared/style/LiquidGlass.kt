/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.shared.style

import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import android.content.Context
import android.content.res.Resources
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemProperties
import android.os.UserHandle
import android.provider.Settings
import android.view.ViewTreeObserver
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.android.internal.graphics.drawable.AxBlurCustomization
import com.android.internal.graphics.drawable.AxBlurRimPainter
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.penguin.CosFeatures
import com.android.systemui.penguin.CosFeature
import com.android.systemui.penguin.ShadeLaunchFade
import com.android.systemui.penguin.rememberCosFeature
import com.android.systemui.res.R
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object LiquidGlass {
    private const val SETTING = "penguin_liquid_glass"
    private const val STYLE_SETTING = "penguin_liquid_glass_style"
    private const val DUAL_TONE_SETTING = "penguin_liquid_glass_dual_tone"
    /** Penguin Laboratory's switch for glass in the shade; off keeps the plain blur there. */
    const val SHADE_SETTING = "penguin_liquid_glass_shade"

    private var state: State<Boolean>? = null
    private var cosState: State<Boolean>? = null
    private var dualToneState: State<Boolean>? = null

    /** Penguin Laboratory's dual-tone shade switch for Liquid Glass. */
    fun dualTone(context: Context): State<Boolean> =
        dualToneState
            ?: synchronized(this) {
                dualToneState
                    ?: run {
                        val resolver = context.applicationContext.contentResolver
                        val read = {
                            Settings.Secure.getIntForUser(
                                resolver,
                                DUAL_TONE_SETTING,
                                0,
                                UserHandle.USER_CURRENT,
                            ) == 1
                        }
                        val value = mutableStateOf(read())
                        resolver.registerContentObserver(
                            Settings.Secure.getUriFor(DUAL_TONE_SETTING),
                            false,
                            object : ContentObserver(Handler(Looper.getMainLooper())) {
                                override fun onChange(selfChange: Boolean) {
                                    value.value = read()
                                }
                            },
                            UserHandle.USER_ALL,
                        )
                        value.also { dualToneState = it }
                    }
            }

    private var notifLookState: State<Int>? = null

    fun notifLookGeneration(context: Context): State<Int> =
        notifLookState
            ?: synchronized(this) {
                notifLookState
                    ?: run {
                        val resolver = context.applicationContext.contentResolver
                        val value = mutableStateOf(0)
                        val observer =
                            object : ContentObserver(Handler(Looper.getMainLooper())) {
                                override fun onChange(selfChange: Boolean) {
                                    value.value++
                                }
                            }
                        for (key in NOTIF_KEYS) {
                            resolver.registerContentObserver(
                                Settings.Secure.getUriFor(key),
                                false,
                                observer,
                                UserHandle.USER_ALL,
                            )
                        }
                        value.also { notifLookState = it }
                    }
            }

    private var plainDualToneState: State<Boolean>? = null

    /**
     * The standard dual-tone shade, used when the shade has no Liquid Glass: Settings.System
     * qs_dual_tone, set from Penguin Laboratory or the Monet settings. On by default.
     */
    fun plainDualTone(context: Context): State<Boolean> =
        plainDualToneState
            ?: synchronized(this) {
                plainDualToneState
                    ?: run {
                        val resolver = context.applicationContext.contentResolver
                        val read = {
                            Settings.System.getIntForUser(
                                resolver,
                                Settings.System.QS_DUAL_TONE,
                                1,
                                UserHandle.USER_CURRENT,
                            ) == 1
                        }
                        val value = mutableStateOf(read())
                        resolver.registerContentObserver(
                            Settings.System.getUriFor(Settings.System.QS_DUAL_TONE),
                            false,
                            object : ContentObserver(Handler(Looper.getMainLooper())) {
                                override fun onChange(selfChange: Boolean) {
                                    value.value = read()
                                }
                            },
                            UserHandle.USER_ALL,
                        )
                        value.also { plainDualToneState = it }
                    }
            }

    private const val LENS_SETTING = "penguin_liquid_glass_lens"
    private var lensState: State<Boolean>? = null

    /** SurfaceFlinger draws the Liquid lens, so surfaces over it keep their fills light. */
    fun lens(context: Context): State<Boolean> =
        lensState
            ?: synchronized(this) {
                lensState
                    ?: run {
                        val resolver = context.applicationContext.contentResolver
                        val read = {
                            Settings.Secure.getIntForUser(
                                resolver,
                                LENS_SETTING,
                                0,
                                UserHandle.USER_CURRENT,
                            ) != 0
                        }
                        val value = mutableStateOf(read())
                        resolver.registerContentObserver(
                            Settings.Secure.getUriFor(LENS_SETTING),
                            false,
                            object : ContentObserver(Handler(Looper.getMainLooper())) {
                                override fun onChange(selfChange: Boolean) {
                                    value.value = read()
                                }
                            },
                            UserHandle.USER_ALL,
                        )
                        value.also { lensState = it }
                    }
            }

    fun cosStyle(context: Context): State<Boolean> =
        cosState
            ?: synchronized(this) {
                cosState
                    ?: run {
                        val resolver = context.applicationContext.contentResolver
                        val read = {
                            Settings.Secure.getIntForUser(
                                resolver,
                                STYLE_SETTING,
                                0,
                                UserHandle.USER_CURRENT,
                            ) == 1
                        }
                        val value = mutableStateOf(read())
                        resolver.registerContentObserver(
                            Settings.Secure.getUriFor(STYLE_SETTING),
                            false,
                            object : ContentObserver(Handler(Looper.getMainLooper())) {
                                override fun onChange(selfChange: Boolean) {
                                    value.value = read()
                                }
                            },
                            UserHandle.USER_ALL,
                        )
                        value.also { cosState = it }
                    }
            }

    fun enabled(context: Context): State<Boolean> =
        state
            ?: synchronized(this) {
                state
                    ?: run {
                        val resolver = context.applicationContext.contentResolver
                        // Glass without the shade blur under it reads as broken tiles and a
                        // dark header on a light panel, so it follows Lunaris' shade blur toggle.
                        val read = {
                            Settings.Secure.getIntForUser(resolver, SETTING, 0, UserHandle.USER_CURRENT) !=
                                0 &&
                                Settings.Secure.getIntForUser(
                                    resolver,
                                    SHADE_SETTING,
                                    1,
                                    UserHandle.USER_CURRENT,
                                ) != 0 &&
                                com.android.systemui.penguin.ShadeBlur.isOn(
                                    context.applicationContext
                                )
                        }
                        val value = mutableStateOf(read())
                        LiquidGlassTune.start(context.applicationContext)
                        val observer =
                            object : ContentObserver(Handler(Looper.getMainLooper())) {
                                override fun onChange(selfChange: Boolean) {
                                    value.value = read()
                                }
                            }
                        for (key in
                            listOf(SETTING, SHADE_SETTING, com.android.systemui.penguin.ShadeBlur.KEY)) {
                            resolver.registerContentObserver(
                                Settings.Secure.getUriFor(key),
                                false,
                                observer,
                                UserHandle.USER_ALL,
                            )
                        }
                        value.also { state = it }
                    }
            }

    @JvmStatic fun isEnabled(context: Context): Boolean = enabled(context).value

    /** Whether the shade header and empty-shade text stay white in the light theme. */
    @JvmStatic
    fun whiteShadeContent(context: Context): Boolean = isEnabled(context)

    /** [context], or a dark-theme copy when [whiteShadeContent] is set. */
    @JvmStatic
    fun whiteShadeContext(context: Context): Context {
        val config = context.resources.configuration
        val night = config.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        if (night || !whiteShadeContent(context)) return context
        val dark = android.content.res.Configuration(config)
        dark.uiMode = (dark.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        return context.createConfigurationContext(dark)
    }

    private fun night(context: Context): Boolean =
        context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    /** NotificationBackgroundView's light-theme frost over the shade glass. */
    private const val SHADE_CARD_LIGHT_FROST = 0xA6F2F2F2.toInt()

    /** Matches NotificationBackgroundView's setTint with its normal colour. */
    @JvmStatic
    fun shadeCardFill(context: Context): Int {
        if (!isEnabled(context)) {
            return com.android.systemui.common.shared.colors.SurfaceEffectColors
                .surfaceEffect1(context)
        }
        val frost = clearGlassFrost(context)
        if (frost >= 0f) return tintNotification(context, clearGlassSurface(frost))
        val surface =
            when {
                com.android.systemui.penguin.CosFeatures.isOn(context, CosFeature.ShadeLook) ->
                    if (night(context) || smokyCards(context)) android.graphics.Color.TRANSPARENT
                    else SHADE_CARD_LIGHT_FROST
                !night(context) -> LiquidGlassTune.axTinted(SHADE_CARD_LIGHT_FROST)
                else -> viewSurface()
            }
        return tintNotification(context, surface)
    }

    /** Matches NotificationBackgroundView.surfaceFor with its normal colour. */
    @JvmStatic
    fun notificationCardFill(context: Context): Int {
        if (!isEnabled(context)) {
            return com.android.systemui.common.shared.colors.SurfaceEffectColors
                .surfaceEffect1(context)
        }
        val frost = clearGlassFrost(context)
        if (frost >= 0f) return tintNotification(context, clearGlassSurface(frost))
        val surface =
            if (night(context) || smokyCards(context)) viewSurface()
            else LiquidGlassTune.axTinted(SHADE_CARD_LIGHT_FROST)
        return tintNotification(context, surface)
    }

    @JvmStatic
    fun shadeCardMaterial(context: Context): Int =
        if (isEnabled(context) &&
            com.android.systemui.penguin.CosFeatures.isOn(context, CosFeature.ShadeLook)
        ) {
            if (night(context)) 7 else 8
        } else {
            0
        }

    /** In pixels; 0 without Liquid Glass, where the cards sit on the shade's blur. */
    @JvmStatic
    fun shadeCardBlurRadius(context: Context): Int {
        if (!isEnabled(context)) return 0
        val res = context.resources
        val radius =
            if (shadeCardMaterial(context) != 0) (36f * res.displayMetrics.density).roundToInt()
            else res.getDimensionPixelSize(R.dimen.notification_background_blur_radius)
        return maxOf(1, (radius * notifLook(context, NOTIF_BLUR, 100) / 100f).roundToInt())
    }

    @JvmStatic
    fun notificationGap(res: Resources, default: Int): Int =
        if (com.android.systemui.penguin.NotifSpacing.isOn()) {
            com.android.systemui.penguin.NotifSpacing.gap(res)
        } else if (state?.value == true) (NOTIFICATION_GAP_DP * res.displayMetrics.density).roundToInt()
        else default

    private const val NOTIFICATION_GAP_DP = 8

    /** Notification card blur, in percent of the default (0 to 200). */
    const val NOTIF_BLUR = "penguin_liquid_glass_notif_blur"
    /** Lock screen glass blur, in percent of the default (0 to 200): cards and the clock. */
    const val LOCK_BLUR = "penguin_liquid_glass_lock_blur"
    /** Notification card tint, darker (-100) to lighter (100). */
    const val NOTIF_TINT = "penguin_liquid_glass_notif_tint"
    /** Size of the app name in the notification header, in percent (80 to 130). */
    const val NOTIF_HEADER_SIZE = "penguin_liquid_glass_notif_header_size"
    /** Font weight of the app name in the notification header. */
    const val NOTIF_HEADER_WEIGHT = "penguin_liquid_glass_notif_header_weight"
    /** Font weight of the notification title. */
    const val NOTIF_TITLE_WEIGHT = "penguin_liquid_glass_notif_title_weight"
    /** The default header and title weight, between semibold and bold as iOS draws them. */
    const val NOTIF_DEFAULT_WEIGHT = 650

    /** 0 to 100. */
    const val LENS_FROST = "penguin_liquid_glass_lens_frost"

    @JvmField
    val NOTIF_KEYS =
        arrayOf(
            NOTIF_BLUR,
            LOCK_BLUR,
            NOTIF_TINT,
            NOTIF_HEADER_SIZE,
            NOTIF_HEADER_WEIGHT,
            NOTIF_TITLE_WEIGHT,
            LENS_SETTING,
            LENS_FROST,
            STYLE_SETTING,
            SETTING,
            SHADE_SETTING,
            com.android.systemui.penguin.ShadeBlur.KEY,
            CosFeature.ShadeLook.key,
            CosFeature.ALL,
        )

    /** The lens frost (0 to 1), or -1 without the lens. */
    @JvmStatic
    fun clearGlassFrost(context: Context): Float {
        if (!isEnabled(context)) return -1f
        val resolver = context.contentResolver
        if (Settings.Secure.getIntForUser(resolver, LENS_SETTING, 0, UserHandle.USER_CURRENT) == 0) {
            return -1f
        }
        return Settings.Secure.getIntForUser(resolver, LENS_FROST, 0, UserHandle.USER_CURRENT)
            .coerceIn(0, 100) / 100f
    }

    @JvmStatic fun clearGlass(context: Context): Boolean = clearGlassFrost(context) >= 0f

    /**
     * Whether cards are ColorOS's smoky glass. Read from the settings, as [cosStyle] updates
     * later.
     */
    @JvmStatic
    fun smokyCards(context: Context): Boolean =
        isEnabled(context) &&
            !clearGlass(context) &&
            Settings.Secure.getIntForUser(
                context.contentResolver,
                STYLE_SETTING,
                0,
                UserHandle.USER_CURRENT,
            ) == 1 &&
            CosFeatures.isOn(context, CosFeature.ShadeLook)

    @JvmStatic
    fun whiteCardContent(context: Context): Boolean = clearGlass(context) || smokyCards(context)

    @JvmStatic
    fun clearGlassSurface(frost: Float): Int {
        val surface = viewSurface()
        val alpha = (android.graphics.Color.alpha(surface) * frost).roundToInt().coerceIn(0, 255)
        return (surface and 0xFFFFFF) or (alpha shl 24)
    }

    private fun darkOverride(context: Context): android.content.res.Configuration? {
        if (night(context)) return null
        return android.content.res.Configuration().apply {
            uiMode =
                (context.resources.configuration.uiMode and
                    android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
    }

    /** Keeps the dark theme in the app contexts made from it, which the notification builder uses. */
    private class ClearGlassContext(
        base: Context,
        private val dark: android.content.res.Configuration,
    ) : android.content.ContextWrapper(base.createConfigurationContext(dark)) {
        override fun createApplicationContext(
            application: android.content.pm.ApplicationInfo,
            flags: Int,
        ): Context = super.createApplicationContext(application, flags).createConfigurationContext(dark)
    }

    private var clearBase: java.lang.ref.WeakReference<Context>? = null
    private var clearUiMode = 0
    private var clearContext: Context? = null

    /** [context] for notification content, in the dark theme with clear cards. */
    @JvmStatic
    @Synchronized
    fun clearContentContext(context: Context): Context {
        if (context is ClearGlassContext || !whiteCardContent(context)) return context
        val dark = darkOverride(context) ?: return context
        val cached = clearContext
        if (cached != null && clearBase?.get() === context && clearUiMode == dark.uiMode) {
            return cached
        }
        return ClearGlassContext(context, dark).also {
            clearBase = java.lang.ref.WeakReference(context)
            clearUiMode = dark.uiMode
            clearContext = it
        }
    }

    @JvmStatic
    fun clearPackageContext(systemUi: Context, packageContext: Context): Context {
        if (!whiteCardContent(systemUi)) return packageContext
        val dark = darkOverride(systemUi) ?: return packageContext
        return packageContext.createConfigurationContext(dark)
    }

    @JvmStatic
    fun notifLook(context: Context, key: String, default: Int): Int =
        Settings.Secure.getIntForUser(
            context.contentResolver,
            key,
            default,
            UserHandle.USER_CURRENT,
        )

    /** [color] moved towards white or black by the notification tint setting. */
    @JvmStatic
    fun tintNotification(context: Context, color: Int): Int {
        val tint = notifLook(context, NOTIF_TINT, 0).coerceIn(-100, 100)
        if (tint == 0) return color
        val amount = kotlin.math.abs(tint) / 100f
        val target = if (tint > 0) 255 else 0
        fun mix(c: Int) = (c + (target - c) * amount * 0.6f).toInt().coerceIn(0, 255)
        val alpha = android.graphics.Color.alpha(color)
        return android.graphics.Color.argb(
            (alpha + (255 - alpha) * amount * 0.35f).toInt().coerceIn(0, 255),
            mix(android.graphics.Color.red(color)),
            mix(android.graphics.Color.green(color)),
            mix(android.graphics.Color.blue(color)),
        )
    }

    @JvmStatic fun viewSurface(): Int = LiquidGlassTune.color("view_surface", 0x59121216)

    @JvmStatic
    fun headsUpSurface(): Int = LiquidGlassTune.color("headsup_surface", 0x33FFFFFF)

    /** Dark enough for white text over a light app. */
    @JvmStatic
    fun clearHeadsUpSurface(): Int =
        LiquidGlassTune.color("clear_headsup_surface", 0xB3121216.toInt())

    @JvmStatic
    fun lockscreenSurface(): Int = LiquidGlassTune.color("lockscreen_surface", 0x8C1C1C1E.toInt())

    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var glowDensity = 0f
    private var glowRadiusDp = -1f

    @JvmStatic
    fun drawGlow(
        canvas: Canvas,
        path: android.graphics.Path,
        bounds: RectF,
        density: Float,
        strength: Float,
    ) {
        val w = kotlin.math.ceil(bounds.width()).toInt()
        val h = kotlin.math.ceil(bounds.height()).toInt()
        if (w <= 0 || h <= 0) return
        drawGlow(canvas, shapeHash(path, bounds), { path }, bounds, density, strength)
    }

    @JvmStatic
    fun drawGlow(
        canvas: Canvas,
        shape: Int,
        path: () -> android.graphics.Path,
        bounds: RectF,
        density: Float,
        strength: Float,
    ) {
        val w = kotlin.math.ceil(bounds.width()).toInt()
        val h = kotlin.math.ceil(bounds.height()).toInt()
        if (w <= 0 || h <= 0) return
        val key = GlowKey(w, h, shape, strength, density, LiquidGlassTune.generation.value)
        val glow =
            glowCache.get(key)
                ?: renderGlow(path(), bounds, w, h, density, strength).also { glowCache.put(key, it) }
        canvas.drawBitmap(glow, bounds.left, bounds.top, null)
    }

    private data class GlowKey(
        val width: Int,
        val height: Int,
        val shape: Int,
        val strength: Float,
        val density: Float,
        // The user's Highlight setting scales the glow without changing the tuning tag.
        val tune: Int,
    )

    private val glowCache =
        object : android.util.LruCache<GlowKey, android.graphics.Bitmap>(24 * 1024 * 1024) {
            override fun sizeOf(key: GlowKey, value: android.graphics.Bitmap) = value.allocationByteCount
        }

    @JvmStatic
    fun shapeHashOf(path: android.graphics.Path, bounds: RectF): Int = shapeHash(path, bounds)

    private fun shapeHash(path: android.graphics.Path, bounds: RectF): Int {
        val points = path.approximate(0.5f)
        var hash = 1
        for (i in points.indices step 3) {
            hash = 31 * hash + (points[i + 1] - bounds.left).toBits()
            hash = 31 * hash + (points[i + 2] - bounds.top).toBits()
        }
        return hash
    }

    private fun renderGlow(
        path: android.graphics.Path,
        bounds: RectF,
        width: Int,
        height: Int,
        density: Float,
        strength: Float,
    ): android.graphics.Bitmap {
        val bitmap = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
        val glowRadius = LiquidGlassTune.f("glow_radius", 6.0f)
        if (glowRadius != glowRadiusDp || glowDensity != density) {
            glowRadiusDp = glowRadius
            glowDensity = density
            glowPaint.maskFilter =
                if (glowRadius > 0f) BlurMaskFilter(glowRadius * density, BlurMaskFilter.Blur.INNER)
                else null
        }
        fun white(alpha: Float) = android.graphics.Color.argb(alpha * strength, 1f, 1f, 1f)
        val (x0, x1) = lightX(0f, width.toFloat())
        glowPaint.shader =
            LinearGradient(
                x0,
                0f,
                x1,
                height.toFloat(),
                intArrayOf(
                    white(LiquidGlassTune.f("glow_tl", 0.1f)),
                    white(LiquidGlassTune.f("glow_tl_mid", 0.0f)),
                    white(LiquidGlassTune.f("glow_mid", 0.0f)),
                    white(LiquidGlassTune.f("glow_br_mid", 0.0f)),
                    white(LiquidGlassTune.f("glow_br", 0.06f)),
                ),
                floatArrayOf(0f, 0.3f, 0.5f, 0.7f, 1f),
                Shader.TileMode.CLAMP,
            )
        val canvas = Canvas(bitmap)
        canvas.translate(-bounds.left, -bounds.top)
        canvas.drawPath(path, glowPaint)
        return bitmap
    }

    private val roundGlowRadii = FloatArray(8)

    /** The glow of a rounded rect with one corner [radius], at any size. */
    @JvmStatic
    fun drawRoundGlow(canvas: Canvas, rect: RectF, radius: Float, density: Float, strength: Float) {
        roundGlowRadii.fill(radius)
        drawRoundRectGlow(canvas, rect, roundGlowRadii, density, strength)
    }

    private fun drawRoundRectGlow(
        canvas: Canvas,
        rect: RectF,
        radii: FloatArray,
        density: Float,
        strength: Float,
    ) {
        val glowRadius = LiquidGlassTune.f("glow_radius", 6.0f) * density
        val reach = kotlin.math.ceil(3f * (glowRadius * 0.57735f + 0.5f)).toInt() + 1
        val tl = radii[0].toInt()
        val tr = radii[2].toInt()
        val br = radii[4].toInt()
        val bl = radii[6].toInt()
        val key = RoundGlowKey(tl, tr, br, bl, glowRadius, LiquidGlassTune.tag)
        val mask = roundGlowCache.get(key) ?: renderRoundGlowMask(key, reach).also { roundGlowCache.put(key, it) }
        val left = maxOf(tl, bl) + reach
        val top = maxOf(tl, tr) + reach
        val right = maxOf(tr, br) + reach
        val bottom = maxOf(bl, br) + reach
        val w = rect.width()
        val h = rect.height()
        if (w <= 0f || h <= 0f) return
        val l = if (w < left + right) w * left / (left + right) else left.toFloat()
        val r = if (w < left + right) w - l else right.toFloat()
        val t = if (h < top + bottom) h * top / (top + bottom) else top.toFloat()
        val b = if (h < top + bottom) h - t else bottom.toFloat()
        val shaderKey = GradientKey(w.roundToInt(), h.roundToInt(), strength, LiquidGlassTune.generation.value)
        val shader =
            glowShaders.get(shaderKey)
                ?: run {
                    fun white(alpha: Float) =
                        android.graphics.Color.argb(alpha * strength, 1f, 1f, 1f)
                    val (x0, x1) = lightX(0f, shaderKey.width.toFloat())
                    LinearGradient(
                        x0,
                        0f,
                        x1,
                        shaderKey.height.toFloat(),
                        intArrayOf(
                            white(LiquidGlassTune.f("glow_tl", 0.1f)),
                            white(LiquidGlassTune.f("glow_tl_mid", 0.0f)),
                            white(LiquidGlassTune.f("glow_mid", 0.0f)),
                            white(LiquidGlassTune.f("glow_br_mid", 0.0f)),
                            white(LiquidGlassTune.f("glow_br", 0.06f)),
                        ),
                        GLOW_STOPS,
                        Shader.TileMode.CLAMP,
                    ).also { glowShaders.put(shaderKey, it) }
                }
        glowMatrix.setTranslate(rect.left, rect.top)
        shader.setLocalMatrix(glowMatrix)
        roundGlowPaint.shader = shader
        val mw = mask.width
        val mh = mask.height
        val xs = glowXs
        val ys = glowYs
        val sxs = glowSxs
        val sys = glowSys
        xs[0] = 0f; xs[1] = l; xs[2] = w - r; xs[3] = w
        ys[0] = 0f; ys[1] = t; ys[2] = h - b; ys[3] = h
        sxs[0] = 0; sxs[1] = kotlin.math.ceil(l).toInt()
        sxs[2] = mw - kotlin.math.ceil(r).toInt(); sxs[3] = mw
        sys[0] = 0; sys[1] = kotlin.math.ceil(t).toInt()
        sys[2] = mh - kotlin.math.ceil(b).toInt(); sys[3] = mh
        sxs[1] = minOf(sxs[1], left)
        sxs[2] = maxOf(sxs[2], mw - right)
        sys[1] = minOf(sys[1], top)
        sys[2] = maxOf(sys[2], mh - bottom)
        for (row in 0..2) {
            if (ys[row + 1] <= ys[row]) continue
            for (col in 0..2) {
                if (xs[col + 1] <= xs[col]) continue
                glowSrc.set(sxs[col], sys[row], sxs[col + 1], sys[row + 1])
                if (glowSrc.isEmpty) continue
                glowDst.set(
                    rect.left + xs[col],
                    rect.top + ys[row],
                    rect.left + xs[col + 1],
                    rect.top + ys[row + 1],
                )
                canvas.drawBitmap(mask, glowSrc, glowDst, roundGlowPaint)
            }
        }
    }

    private data class RoundGlowKey(
        val tl: Int,
        val tr: Int,
        val br: Int,
        val bl: Int,
        val glowRadius: Float,
        val tune: String,
    )

    private fun renderRoundGlowMask(key: RoundGlowKey, reach: Int): android.graphics.Bitmap {
        val middle = 4
        val width = maxOf(key.tl, key.bl) + maxOf(key.tr, key.br) + 2 * reach + middle
        val height = maxOf(key.tl, key.tr) + maxOf(key.bl, key.br) + 2 * reach + middle
        val bitmap =
            android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ALPHA_8)
        val path = android.graphics.Path()
        path.addRoundRect(
            RectF(0f, 0f, width.toFloat(), height.toFloat()),
            floatArrayOf(
                key.tl.toFloat(), key.tl.toFloat(), key.tr.toFloat(), key.tr.toFloat(),
                key.br.toFloat(), key.br.toFloat(), key.bl.toFloat(), key.bl.toFloat(),
            ),
            android.graphics.Path.Direction.CW,
        )
        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                if (key.glowRadius > 0f) {
                    maskFilter = BlurMaskFilter(key.glowRadius, BlurMaskFilter.Blur.INNER)
                }
            }
        Canvas(bitmap).drawPath(path, paint)
        return bitmap
    }

    private val roundGlowCache = android.util.LruCache<RoundGlowKey, android.graphics.Bitmap>(64)

    private data class GradientKey(
        val width: Int,
        val height: Int,
        val strength: Float,
        val tune: Int,
    )

    private val GLOW_STOPS = floatArrayOf(0f, 0.3f, 0.5f, 0.7f, 1f)
    private val glowShaders = android.util.LruCache<GradientKey, LinearGradient>(48)
    private val rimShaders = android.util.LruCache<GradientKey, Shader>(48)
    private val glowMatrix = android.graphics.Matrix()
    private val rimMatrix = android.graphics.Matrix()
    private val glowXs = FloatArray(4)
    private val glowYs = FloatArray(4)
    private val glowSxs = IntArray(4)
    private val glowSys = IntArray(4)
    private val roundGlowPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val glowSrc = android.graphics.Rect()
    private val glowDst = RectF()

    private fun lightX(left: Float, right: Float): Pair<Float, Float> =
        if (LiquidGlassTune.f("light_dir", 1.0f) >= 0.5f) ((left + right) / 2).let { it to it }
        else left to right

    @JvmStatic
    fun rimShader(left: Float, top: Float, right: Float, bottom: Float, strength: Float): Shader {
        fun white(alpha: Float) = android.graphics.Color.argb(alpha * strength, 1f, 1f, 1f)
        val (x0, x1) = lightX(left, right)
        return LinearGradient(
            x0,
            top,
            x1,
            bottom,
            intArrayOf(
                white(LiquidGlassTune.f("rim_tl", 0.9f)),
                white(LiquidGlassTune.f("rim_tl_mid", 0.06f)),
                white(LiquidGlassTune.f("rim_mid", 0.02f)),
                white(LiquidGlassTune.f("rim_br_mid", 0.04f)),
                white(LiquidGlassTune.f("rim_br", 0.4f)),
            ),
            floatArrayOf(0f, 0.18f, 0.5f, 0.82f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    private val rimPath = android.graphics.Path()
    private val darkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rimRect = RectF()
    private val rimRadii = FloatArray(8)

    // The edge highlight painter caches its rim per size, so each size keeps its own.
    private val axPainters =
        object : android.util.LruCache<Long, AxBlurRimPainter>(24) {
            override fun create(key: Long) = AxBlurRimPainter()
        }

    @JvmStatic
    fun drawRim(canvas: Canvas, rect: RectF, radii: FloatArray, density: Float) {
        if (rect.isEmpty) return
        val ax = LiquidGlassTune.axRim
        if (ax != null && ax.enabled) {
            val key =
                (rect.width().roundToInt().toLong() shl 40) or
                    (rect.height().roundToInt().toLong() shl 20) or
                    radii[0].roundToInt().toLong()
            axPainters.get(key)!!.draw(
                canvas, ax, density, rect.left, rect.top, rect.right, rect.bottom,
                radii[0], radii, 255,
            )
            return
        }
        drawRoundRectGlow(canvas, rect, radii, density, LiquidGlassTune.f("view_glow", 0.5f))
        val dark = LiquidGlassTune.f("edge_dark", 0.35f)
        val hair = if (dark > 0f) LiquidGlassTune.f("edge_dark_width", 0.8f) * density else 0f
        if (dark > 0f) {
            rimRect.set(rect)
            rimRect.inset(hair / 2f, hair / 2f)
            for (i in radii.indices) rimRadii[i] = (radii[i] - hair / 2f).coerceAtLeast(0f)
            rimPath.reset()
            rimPath.addRoundRect(rimRect, rimRadii, android.graphics.Path.Direction.CW)
            darkPaint.strokeWidth = hair
            darkPaint.color = android.graphics.Color.argb(dark, 0f, 0f, 0f)
            drawRoundRectStroke(canvas, rimRect, rimRadii, darkPaint)
        }
        val width = rimWidthDp * density
        rimRect.set(rect)
        rimRect.inset(width / 2f + hair, width / 2f + hair)
        for (i in radii.indices) rimRadii[i] = (radii[i] - width / 2f - hair).coerceAtLeast(0f)
        rimPath.reset()
        rimPath.addRoundRect(rimRect, rimRadii, android.graphics.Path.Direction.CW)
        rimPaint.strokeWidth = width
        val rimStrength = LiquidGlassTune.f("view_rim", 0.3f)
        val rimKey =
            GradientKey(rect.width().roundToInt(), rect.height().roundToInt(), rimStrength, LiquidGlassTune.generation.value)
        val rim =
            rimShaders.get(rimKey)
                ?: rimShader(0f, 0f, rimKey.width.toFloat(), rimKey.height.toFloat(), rimStrength)
                    .also { rimShaders.put(rimKey, it) }
        rimMatrix.setTranslate(rect.left, rect.top)
        rim.setLocalMatrix(rimMatrix)
        rimPaint.shader = rim
        drawRoundRectStroke(canvas, rimRect, rimRadii, rimPaint)
    }

    // rimPath already holds this round rect. Equal circular corners stroke as a round rect,
    // which Skia draws analytically instead of tessellating the path.
    private fun drawRoundRectStroke(canvas: Canvas, rect: RectF, radii: FloatArray, paint: Paint) {
        val r = radii[0]
        if (radii.all { it == r }) canvas.drawRoundRect(rect, r, r, paint)
        else canvas.drawPath(rimPath, paint)
    }

    internal val rimWidthDp: Float
        get() = LiquidGlassTune.f("rim_width", 1.0f)
}

object LiquidGlassTune {
    val generation = mutableStateOf(0)
    private var lastGen = ""
    private val handler = Handler(Looper.getMainLooper())
    private var listening = false
    private val readGen = Runnable {
        val gen = SystemProperties.get("debug.lg.gen")
        if (gen != lastGen) {
            lastGen = gen
            values.clear()
            colors.clear()
            generation.value++
        }
    }

    internal fun start(context: Context) {
        handler.post(readGen)
        if (!listening) {
            listening = true
            SystemProperties.addChangeCallback { handler.post(readGen) }
        }
        startAx(context)
        if (userResolver != null) return
        val resolver = context.contentResolver
        userResolver = resolver
        readUser(resolver)
        val observer =
            object : ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) {
                    readUser(resolver)
                    generation.value++
                }
            }
        for (key in QS_KEYS) {
            resolver.registerContentObserver(
                Settings.Secure.getUriFor(key),
                false,
                observer,
                UserHandle.USER_ALL,
            )
        }
    }

    // The QS look set on Penguin Laboratory's Liquid Glass page, laid over the tuned defaults.
    const val QS_BLUR = "penguin_liquid_glass_qs_blur"
    const val QS_TINT = "penguin_liquid_glass_qs_tint"
    const val QS_FROST = "penguin_liquid_glass_qs_frost"
    const val QS_HIGHLIGHT = "penguin_liquid_glass_qs_highlight"
    const val QS_DIM = "penguin_liquid_glass_qs_dim"
    private const val LENS_ON = "penguin_liquid_glass_lens"
    private const val LENS_FROST = "penguin_liquid_glass_lens_frost"
    private val QS_KEYS = listOf(QS_BLUR, QS_TINT, QS_FROST, QS_HIGHLIGHT, QS_DIM, LENS_ON, LENS_FROST)

    private val BLUR_NAMES = setOf("tile_blur", "tile_blur_cos", "cos_blur")
    private val HIGHLIGHT_NAMES =
        setOf(
            "rim_tl", "rim_tl_mid", "rim_mid", "rim_br_mid", "rim_br",
            "glow_tl", "glow_tl_mid", "glow_mid", "glow_br_mid", "glow_br",
            "sheen", "view_rim", "view_glow",
        )

    private var userResolver: android.content.ContentResolver? = null
    @Volatile private var user: Map<String, Int> = emptyMap()

    private fun readUser(resolver: android.content.ContentResolver) {
        user =
            QS_KEYS.associateWith {
                Settings.Secure.getIntForUser(
                    resolver,
                    it,
                    if (it == QS_TINT || it == LENS_ON || it == LENS_FROST) 0 else 100,
                    UserHandle.USER_CURRENT,
                )
            }
    }

    private fun userScale(key: String): Float = (user[key] ?: 100).coerceIn(0, 200) / 100f

    /** The lens frost (0 to 1) while the Liquid lens is on, else 1: the QS glass keeps its look. */
    private fun lensFrost(): Float =
        if ((user[LENS_ON] ?: 0) == 0) 1f else (user[LENS_FROST] ?: 0).coerceIn(0, 100) / 100f

    // A blur region is kept even when clear: the lens draws its rim on it.
    private fun lensBlur(): Float = maxOf(lensFrost(), MIN_LENS_BLUR)

    private const val MIN_LENS_BLUR = 0.03f

    // Clear tiles sit on the shade's blur, where a faint fill is what sets them apart.
    private const val MIN_LENS_SURFACE = 0.35f

    /** The Liquid Glass dim setting as a scale, 1 by default. */
    fun qsDimScale(): Float = userScale(QS_DIM)

    private fun scaleAlpha(color: Int, scale: Float): Int {
        val a = ((color ushr 24) * scale).toInt().coerceIn(0, 255)
        return (a shl 24) or (color and 0xFFFFFF)
    }

    /** Mixes [color] towards white for a positive tint and black for a negative one. */
    private fun tint(color: Int, amount: Float): Int {
        if (amount == 0f) return color
        val target = if (amount > 0f) 255 else 0
        val t = kotlin.math.abs(amount)
        fun mix(c: Int) = (c + (target - c) * t).toInt().coerceIn(0, 255)
        val a = color ushr 24
        val alpha = (a + (255 - a) * t * 0.35f).toInt().coerceIn(0, 255)
        return (alpha shl 24) or (mix((color shr 16) and 0xFF) shl 16) or
            (mix((color shr 8) and 0xFF) shl 8) or mix(color and 0xFF)
    }

    val tag: String
        get() = lastGen

    private val values = java.util.concurrent.ConcurrentHashMap<String, Float>()

    @JvmStatic
    fun f(name: String, default: Float): Float =
        values.getOrPut(name) { SystemProperties.get("debug.lg.$name").toFloatOrNull() ?: Float.NaN }
            .let { if (it.isNaN()) default else it } *
            when (name) {
                // The backdrop of a whole panel, which the lens leaves frosted.
                "cos_panel_blur" -> userScale(QS_BLUR)
                in BLUR_NAMES -> userScale(QS_BLUR) * lensBlur()
                in HIGHLIGHT_NAMES -> userScale(QS_HIGHLIGHT)
                else -> 1f
            }

    private val colors = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val NO_COLOR = Long.MIN_VALUE

    @JvmStatic
    fun color(name: String, default: Int): Int {
        val tuned =
            colors.getOrPut(name) {
                    SystemProperties.get("debug.lg.$name").removePrefix("0x").removePrefix("#")
                        .toLongOrNull(16) ?: NO_COLOR
                }
                .let { if (it == NO_COLOR) default else it.toInt() }
        return when (name) {
            "surface" ->
                axTinted(
                    tint(
                        scaleAlpha(
                            tuned,
                            userScale(QS_FROST) * maxOf(lensFrost(), MIN_LENS_SURFACE),
                        ),
                        (user[QS_TINT] ?: 0).coerceIn(-100, 100) / 100f,
                    )
                )
            "control" ->
                axTinted(
                    tint(scaleAlpha(tuned, userScale(QS_FROST)), (user[QS_TINT] ?: 0).coerceIn(-100, 100) / 100f)
                )
            "view_surface", "headsup_surface", "lockscreen_surface" -> axTinted(tuned)
            "dim", "scrim", "panel" -> scaleAlpha(tuned, userScale(QS_DIM))
            else -> tuned
        }
    }

    /** The blur edge highlight (Settings.Global ax_blur_rim_*), drawn instead of our rim. */
    @Volatile
    var axRim: AxBlurCustomization.Rim? = null
        private set

    // A ROM without the blur customization classes runs this SystemUI too: leave them alone there.
    private val axAvailable =
        runCatching {
                Class.forName("com.android.internal.graphics.drawable.AxBlurCustomization")
            }
            .isSuccess

    /** The blur tint (Settings.Global ax_blur_tint_override_*), 0 when off. */
    @Volatile
    var axTint: Int = 0
        private set

    private var axListening = false

    private fun startAx(context: Context) {
        if (axListening || !axAvailable) return
        axListening = true
        val ax = AxBlurCustomization.getInstance(context)
        ax.addListener {
            val state = ax.state
            axRim = state.rim
            axTint = state.resolveTint(context, 0)
            values.clear()
            generation.value++
        }
    }

    /** [color] with the blur tint laid over it. */
    @JvmStatic
    fun axTinted(color: Int): Int {
        val t = axTint
        val ta = (t ushr 24) / 255f
        if (ta <= 0f) return color
        val ca = (color ushr 24) / 255f
        val a = ta + ca * (1f - ta)
        if (a <= 0f) return color
        fun ch(shift: Int): Int {
            val tc = (t shr shift) and 0xFF
            val cc = (color shr shift) and 0xFF
            return ((tc * ta + cc * ca * (1f - ta)) / a).roundToInt().coerceIn(0, 255)
        }
        return ((a * 255f).roundToInt().coerceIn(0, 255) shl 24) or
            (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

val liquidGlassOn: Boolean
    @Composable
    @ReadOnlyComposable
    get() = LiquidGlass.enabled(LocalContext.current).value.also { LiquidGlassTune.generation.value }

val liquidGlassCos: Boolean
    @Composable
    @ReadOnlyComposable
    get() = liquidGlassOn && LiquidGlass.cosStyle(LocalContext.current).value

val LiquidGlassSurface: Color
    get() = Color(LiquidGlassTune.color("surface", 0x3AFFFFFF))

val LiquidGlassControl: Color
    get() = Color(LiquidGlassTune.color("control", 0x3DFFFFFF))

val LiquidGlassBlue = Color(0xFF0A84FF)
val LiquidGlassGreen = Color(0xFF30D158)
val LiquidGlassOrange = Color(0xFFFF9F0A)
val LiquidGlassIndigo = Color(0xFF5E5CE6)

fun liquidGlassActive(spec: String): Color =
    when (spec) {
        "airplane" -> LiquidGlassOrange
        "cell", "hotspot" -> LiquidGlassGreen
        "dnd" -> LiquidGlassIndigo
        else -> LiquidGlassBlue
    }

val LiquidGlassVolume = Color(0xFF32ADE6)
val LiquidGlassBrightness = Color(0xFFFFCC00)

@Composable
fun liquidGlassEnabled(): Boolean {
    val context = LocalContext.current
    LiquidGlassTune.generation.value
    return remember(context) { LiquidGlass.enabled(context) }.value
}

fun Modifier.liquidGlassRim(shape: Shape, strength: Float = 1f): Modifier =
    this then GlassRimElement(shape, strength)

// An element that compares by value, so recomposing the shade every frame keeps the node and its
// cached rim instead of rebuilding paths, gradients and glow keys for every glass element.
private data class GlassRimElement(val shape: Shape, val strength: Float) :
    ModifierNodeElement<GlassRimNode>() {
    override fun create() = GlassRimNode(shape, strength)

    override fun update(node: GlassRimNode) = node.update(shape, strength)

    override fun InspectorInfo.inspectableProperties() {
        name = "liquidGlassRim"
    }
}

private class GlassRimNode(private var shape: Shape, private var strength: Float) :
    Modifier.Node(), DrawModifierNode {
    private var rim: GlassRim? = null
    private var axPainter: AxBlurRimPainter? = null

    fun update(shape: Shape, strength: Float) {
        this.shape = shape
        this.strength = strength
        rim = null
        invalidateDraw()
    }

    override fun ContentDrawScope.draw() {
        val generation = LiquidGlassTune.generation.value
        // Shapes such as the QS tile shape animate their radius without changing identity.
        val corner = shape.simpleCornerRadius(size, Density(density, fontScale), layoutDirection)
        val cached = rim
        val r =
            if (
                cached != null &&
                    cached.size == size &&
                    cached.density == density &&
                    cached.layoutDirection == layoutDirection &&
                    cached.generation == generation &&
                    cached.corner == corner
            ) {
                cached
            } else {
                GlassRim(shape, strength, size, Density(density, fontScale), layoutDirection, generation)
                    .also { rim = it }
            }
        drawContent()
        val ax = LiquidGlassTune.axRim
        if (ax != null && ax.enabled) {
            val painter = axPainter ?: AxBlurRimPainter().also { axPainter = it }
            drawIntoCanvas {
                painter.draw(
                    it.nativeCanvas,
                    ax,
                    density,
                    0f,
                    0f,
                    size.width,
                    size.height,
                    corner ?: 0f,
                    null,
                    if (corner == null) r.edge else null,
                    (255 * strength).roundToInt().coerceIn(0, 255),
                    null,
                )
            }
            return
        }
        r.draw(this)
    }
}

private class GlassRim(
    private val shape: Shape,
    private val strength: Float,
    val size: Size,
    densityScope: Density,
    val layoutDirection: LayoutDirection,
    val generation: Int,
) {
    val density = densityScope.density
    private val bounds = RectF(0f, 0f, size.width, size.height)
    private val glowRound = shape.simpleCornerRadius(size, densityScope, layoutDirection)
    val corner = glowRound
    val edge by lazy { shape.toPath(size, densityScope, layoutDirection).asAndroidPath() }
    // Rounded shapes of one size differ only by their radius; anything else hashes its outline.
    private val glowShape =
        if (glowRound != null) glowRound.toBits() xor 0x5EED else LiquidGlass.shapeHashOf(edge, bounds)
    private val sheenOn = LiquidGlassTune.f("sheen", 0.0f) > 0f
    private val sheen =
        if (sheenOn) {
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = LiquidGlassTune.f("sheen", 0.0f) * strength),
                LiquidGlassTune.f("sheen_end", 0.45f) to Color.Transparent,
                endY = size.height,
            )
        } else null
    private val dark = LiquidGlassTune.f("edge_dark", 0.35f)
    private val hair = with(densityScope) { LiquidGlassTune.f("edge_dark_width", 0.8f).dp.toPx() }
    private val outerSize = Size(size.width - hair, size.height - hair)
    // Simple rounded rects and circles stroke as round rects, which Skia draws analytically.
    // Stroking them as paths tessellates every rim each frame and fills path atlases.
    private val outerRound =
        if (dark > 0f) shape.simpleCornerRadius(outerSize, densityScope, layoutDirection) else null
    private val outer =
        if (dark > 0f && outerRound == null) {
            shape.toPath(outerSize, densityScope, layoutDirection).apply {
                translate(Offset(hair / 2f, hair / 2f))
            }
        } else null
    private val width = with(densityScope) { LiquidGlass.rimWidthDp.dp.toPx() }
    private val inset = if (dark > 0f) hair else 0f
    private val rimSize = Size(size.width - width - inset * 2, size.height - width - inset * 2)
    private val rimOffset = width / 2f + inset
    private val rimRound = shape.simpleCornerRadius(rimSize, densityScope, layoutDirection)
    private val rimPath =
        if (rimRound == null) {
            shape.toPath(rimSize, densityScope, layoutDirection)
                .apply { translate(Offset(rimOffset, rimOffset)) }
                .asAndroidPath()
        } else null
    private val rimPaint =
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = width
            shader = LiquidGlass.rimShader(0f, 0f, size.width, size.height, strength)
        }

    fun draw(scope: ContentDrawScope) =
        with(scope) {
            drawIntoCanvas {
                if (glowRound != null) {
                    // Nine-sliced from a mask per radius: a glow per size missed the cache on
                    // every frame of a resize and blurred the whole shape on the CPU each time.
                    LiquidGlass.drawRoundGlow(it.nativeCanvas, bounds, glowRound, density, strength)
                } else {
                    LiquidGlass.drawGlow(it.nativeCanvas, glowShape, { edge }, bounds, density, strength)
                }
            }
            if (sheen != null) drawPath(edge.asComposePath(), sheen)
            if (dark > 0f) {
                val outerColor = Color.Black.copy(alpha = dark * strength)
                if (outerRound != null) {
                    drawRoundRect(
                        outerColor,
                        topLeft = Offset(hair / 2f, hair / 2f),
                        size = outerSize,
                        cornerRadius = CornerRadius(outerRound),
                        style = Stroke(hair),
                    )
                } else if (outer != null) {
                    drawPath(outer, outerColor, style = Stroke(hair))
                }
            }
            drawIntoCanvas {
                if (rimRound != null) {
                    it.nativeCanvas.drawRoundRect(
                        rimOffset,
                        rimOffset,
                        rimOffset + rimSize.width,
                        rimOffset + rimSize.height,
                        rimRound,
                        rimRound,
                        rimPaint,
                    )
                } else if (rimPath != null) {
                    it.nativeCanvas.drawPath(rimPath, rimPaint)
                }
            }
        }
}

// The corner radius when every corner of this shape at that size has the same circular radius
private fun Shape.simpleCornerRadius(
    size: Size,
    density: Density,
    layoutDirection: LayoutDirection,
): Float? =
    when (val outline = createOutline(size, layoutDirection, density)) {
        is Outline.Rectangle -> 0f
        is Outline.Rounded ->
            outline.roundRect.let { r ->
                val c = r.topLeftCornerRadius
                if (c.x == c.y && r.topRightCornerRadius == c && r.bottomRightCornerRadius == c &&
                    r.bottomLeftCornerRadius == c) c.x else null
            }
        is Outline.Generic -> null
    }

private fun Shape.toPath(size: Size, density: Density, layoutDirection: LayoutDirection): Path =
    when (val outline = createOutline(size, layoutDirection, density)) {
        is Outline.Generic -> outline.path
        is Outline.Rounded -> Path().apply { addRoundRect(outline.roundRect) }
        is Outline.Rectangle -> Path().apply { addRect(outline.rect) }
    }

fun Modifier.liquidGlassPress(enabled: Boolean = true): Modifier =
    if (!enabled) this
    else
        composed {
            val press = remember { GlassPress() }
            this.pointerInput(Unit) { trackGlassPress(press) { true } }.glassPressEffect(press)
        }

/** Grows and lights up a panel control while pressed, until a drag past the touch slop. */
fun Modifier.glassControlPress(shape: Shape): Modifier = composed {
    val press = remember { GlassPress() }
    val scope = rememberCoroutineScope()
    this.pointerInput(Unit) { trackControlPress(press, scope) }
        // The same few dp on every control, large or small.
        .glassPressEffect(press) { (10.dp.toPx() / size.maxDimension).coerceAtMost(0.16f) }
        .drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            onDrawWithContent {
                drawContent()
                val glow = 0.22f * press.lift.value.coerceIn(0f, 1f)
                if (glow > 0f) drawOutline(outline, Color.White, alpha = glow)
            }
        }
}

class GlassPress {
    internal val lift = Animatable(0f)
    internal val lean = Animatable(Offset.Zero, Offset.VectorConverter)
    internal var bounds = androidx.compose.ui.geometry.Rect.Zero
}

val LockscreenClockPress = GlassPress()

fun Modifier.glassPressTracker(press: GlassPress): Modifier = composed {
    var origin by remember { mutableStateOf(Offset.Zero) }
    this.onGloballyPositioned { origin = it.positionInWindow() }
        .pointerInput(press) { trackGlassPress(press) { press.bounds.contains(it + origin) } }
}

fun Modifier.glassPressTarget(press: GlassPress): Modifier =
    onGloballyPositioned { press.bounds = it.boundsInWindow() }.glassPressEffect(press)

private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.trackGlassPress(
    press: GlassPress,
    accept: (Offset) -> Boolean,
) {
    val lift = press.lift
    val lean = press.lean
    coroutineScope {
        awaitPointerEventScope {
            while (true) {
                val down =
                    awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull {
                        it.pressed && !it.previousPressed
                    } ?: continue
                if (!accept(down.position)) continue
                // As the platform delays press feedback in scrolling content: a swipe that pulls
                // the shade or scrolls must not lift and then wobble the tile it started on.
                var lifted = false
                val liftJob = launch {
                    delay(android.view.ViewConfiguration.getTapTimeout().toLong())
                    lifted = true
                    lift.animateTo(1f, PressSpring)
                }
                var dragged = false
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    val d = change.position - down.position
                    val dist = hypot(d.x, d.y)
                    // A drag scrolls or pulls the shade; let go of the press there.
                    if (dist > viewConfiguration.touchSlop) {
                        dragged = true
                        break
                    }
                    launch { lean.snapTo(pressLean(d)) }
                }
                liftJob.cancel()
                if (dragged) {
                    launch { lift.animateTo(0f, DragReleaseSpring) }
                    launch { lean.animateTo(Offset.Zero, spring(dampingRatio = 1f)) }
                } else {
                    launch {
                        // A quick tap still gets its press before the release.
                        if (!lifted) lift.animateTo(1f, PressSpring)
                        lift.animateTo(0f, releaseSpring())
                    }
                    launch { lean.animateTo(Offset.Zero, releaseSpring()) }
                }
                while (dragged) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                }
            }
        }
    }
}

private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.trackControlPress(
    press: GlassPress,
    scope: CoroutineScope,
) = awaitEachGesture {
    val lift = press.lift
    val lean = press.lean
    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    scope.launch { lift.animateTo(1f, ControlPressSpring) }
    var dragged = false
    try {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            val d = change.position - down.position
            if (d.getDistance() > viewConfiguration.touchSlop) {
                dragged = true
                break
            }
            scope.launch { lean.snapTo(pressLean(d)) }
        }
    } finally {
        if (dragged) {
            scope.launch { lift.animateTo(0f, DragReleaseSpring) }
            scope.launch { lean.animateTo(Offset.Zero, spring(dampingRatio = 1f)) }
        } else {
            scope.launch {
                val kick = TapKick * (1f - lift.value)
                lift.animateTo(0f, ControlReleaseSpring, maxOf(lift.velocity, kick))
            }
            scope.launch { lean.animateTo(Offset.Zero, releaseSpring()) }
        }
    }
}

private fun Density.pressLean(d: Offset): Offset {
    val reach = 10.dp.toPx()
    val dist = d.getDistance()
    return if (dist == 0f) Offset.Zero else d * (reach * (1f - 1f / (1f + dist / (reach * 3f))) / dist)
}

private fun Modifier.glassPressEffect(
    press: GlassPress,
    growth: GraphicsLayerScope.() -> Float = { 0.06f },
): Modifier = graphicsLayer {
    val l = press.lift.value * growth()
    val off = press.lean.value
    val stretchX = abs(off.x) / 10.dp.toPx() * 0.035f
    val stretchY = abs(off.y) / 10.dp.toPx() * 0.035f
    scaleX = 1f + l + stretchX - stretchY * 0.5f
    scaleY = 1f + l + stretchY - stretchX * 0.5f
    translationX = off.x
    translationY = off.y
}

private val PressSpring = spring<Float>(dampingRatio = 0.62f, stiffness = 520f)
private val ControlPressSpring = spring<Float>(dampingRatio = 0.85f, stiffness = 700f)
private val ControlReleaseSpring = spring<Float>(dampingRatio = 0.38f, stiffness = 290f)
private const val TapKick = 12f
private val DragReleaseSpring = spring<Float>(dampingRatio = 1f, stiffness = Spring.StiffnessMedium)
private fun <T> releaseSpring() = spring<T>(dampingRatio = 0.38f, stiffness = Spring.StiffnessMediumLow)

@Composable
fun Modifier.glassPress(): Modifier = liquidGlassPress(liquidGlassEnabled())

@Composable
fun Modifier.glassRim(
    shape: Shape,
    strength: Float = 1f,
    clipSideways: Boolean = false,
): Modifier =
    when {
        !liquidGlassEnabled() -> this
        liquidGlassCosStyle() -> glassBlurRegion(shape, clipSideways = clipSideways)
        else -> glassBlurRegion(shape, clipSideways = clipSideways).liquidGlassRim(shape, strength)
    }

@Composable
fun liquidGlassCosStyle(): Boolean {
    val context = LocalContext.current
    return remember(context) { LiquidGlass.cosStyle(context) }.value
}

val LocalGlassBlurAllowed = compositionLocalOf<() -> Boolean> { { true } }

private val PANEL_MATERIALS = 5..6

/** Behind every notification card, whose depth grows with its place in the list. */
private const val PANEL_DEPTH = Int.MAX_VALUE

val LocalGlassBlurAlpha = compositionLocalOf<() -> Float> { { 1f } }

/**
 * Whether the glass stops at the top of the layouts around it. Off for content a transition
 * places above its parent, such as QQS sliding in with the shade: it still draws there, and
 * the clipped bounds took the glass off its top row.
 */
val LocalGlassClipTop = compositionLocalOf { true }

/** The part of the window the glass may blur, or null for no limit. */
val LocalGlassClipWindow =
    compositionLocalOf<() -> androidx.compose.ui.geometry.Rect?> { { null } }

@Composable
fun Modifier.glassBlurRegion(
    shape: Shape,
    material: Int = 0,
    clipSideways: Boolean = false,
    radiusPx: Int = 0,
): Modifier {
    val view = LocalView.current
    val drawable = remember(view) { arrayOfNulls<BackgroundBlurDrawable>(1) }
    LiquidGlassTune.generation.value
    val cosShade = rememberCosFeature(CosFeature.ShadeLook)
    // The glass follows the user's blur strength like the shade behind it, so a tile and the
    // panel around it show the same blurred backdrop instead of sharper shapes moving in the tile.
    val blurUtils = com.android.systemui.statusbar.BlurUtils.instance
    val intensity = (blurUtils?.blurPercentage ?: 100) / 100f
    val panelBlur = LiquidGlassTune.f("cos_panel_blur", 62.0f) * intensity
    val glassRadius =
        if (radiusPx > 0) radiusPx
        else if (material >= 5) panelBlur.toInt()
        else if (material != 0) (LiquidGlassTune.f("cos_blur", 62.0f) * intensity).toInt()
        // Over the COS shade glass, tiles at the panel's radius reuse its blur pass in
        // SurfaceFlinger instead of blurring the screen a second time.
        else if (cosShade) LiquidGlassTune.f("tile_blur_cos", panelBlur).toInt()
        else LiquidGlassTune.f("tile_blur", blurUtils?.shadeBlurRadius ?: 90.0f).toInt()
    // Kept at 0 blur too, for the lens.
    val tileRadius = glassRadius.coerceAtLeast(1)
    val allowed = LocalGlassBlurAllowed.current
    // Lunaris' shade blur toggle: the shade glass falls back to solid panels.
    val shadeBlur = com.android.systemui.penguin.rememberShadeBlur()
    val radius = if (shadeBlur) tileRadius else 0
    SideEffect { if (radius <= 0) drawable[0]?.setVisible(false, false) }
    DisposableEffect(view) { onDispose { drawable[0]?.setVisible(false, false) } }
    if (radius <= 0) return this
    val visible = remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
    val fade = LocalGlassBlurAlpha.current
    val clipTop = LocalGlassClipTop.current
    val clipWindow = LocalGlassClipWindow.current
    val placed = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val drawn = remember { booleanArrayOf(false) }
    // The COS lockscreen draws its art in this window, over anything the compositor blurs behind
    // it, so glass in front of that art is drawn here instead.
    val overArt = GlassBackdrop.drawing.value
    val rimRect = remember { RectF() }
    val rimRadii = remember { FloatArray(8) }
    val overArtPath = remember { Path() }
    LaunchedEffect(fade, allowed) {
        androidx.compose.runtime.snapshotFlow {
                if (allowed()) (fade() * ShadeLaunchFade.alpha).coerceIn(0f, 1f) else 0f
            }
            .map { alpha -> if (alpha < 0.01f) -1 else (alpha * 255).toInt() }
            .distinctUntilChanged()
            .collect { alpha ->
                if (alpha < 0) drawn[0] = false
                val blur = drawable[0] ?: return@collect
                if (alpha < 0) blur.setVisible(false, false)
                else blur.setAlpha(alpha)
            }
    }
    fun visibleBounds(): androidx.compose.ui.geometry.Rect {
        val coordinates = placed[0]
        if (coordinates == null || !coordinates.isAttached) {
            return androidx.compose.ui.geometry.Rect.Zero
        }
        val clipped = coordinates.boundsInWindow()
        if (clipped.isEmpty) return androidx.compose.ui.geometry.Rect.Zero
        val size = coordinates.size.toSize()
        val origin = coordinates.positionInWindow()
        // The far corner goes through the same transform, so a pressed (scaled) tile keeps
        // its glass under its whole outline instead of only its unscaled size.
        val far =
            coordinates.localToWindow(
                Offset(size.width, size.height)
            )
        if (far.x <= origin.x || far.y <= origin.y) {
            return androidx.compose.ui.geometry.Rect.Zero
        }
        val windowHeight = view.rootView.height.toFloat()
        // Only the vertical clip matters (a tile scrolled out of the panel must not blur
        // outside it). Sideways, the bounds of the layouts around a tile do not clip what it
        // draws: rows bowing past them in the Lunaris panel switch keep their whole glass
        // instead of a cut-off pill. A carousel card clipped to a thumbnail asks for its
        // sideways clip too, or its blur covers the full card width past the carousel.
        val left = if (clipSideways) clipped.left else origin.x
        val top =
            if (!clipTop || clipped.top <= 0.5f) minOf(clipped.top, origin.y) else clipped.top
        val right = if (clipSideways) clipped.right else far.x
        val bottom =
            if (clipped.bottom >= windowHeight - 0.5f) {
                maxOf(clipped.bottom, far.y)
            } else {
                clipped.bottom
            }
        val scaleX = size.width / (far.x - origin.x)
        val scaleY = size.height / (far.y - origin.y)
        fun toLocal(x: Float, y: Float) = Offset((x - origin.x) * scaleX, (y - origin.y) * scaleY)
        val topLeft = toLocal(left, top)
        val bottomRight = toLocal(right, bottom)
        var shown =
            androidx.compose.ui.geometry.Rect(topLeft, bottomRight)
                .intersect(androidx.compose.ui.geometry.Rect(Offset.Zero, size))
        clipWindow()?.let { window ->
            shown =
                shown.intersect(
                    androidx.compose.ui.geometry.Rect(
                        toLocal(window.left, window.top),
                        toLocal(window.right, window.bottom),
                    )
                )
        }
        if (shown.isEmpty) return androidx.compose.ui.geometry.Rect.Zero
        // Snap in physical pixels, including when an ancestor scales the tile.
        val pixel = Offset(scaleX, scaleY)
        return shown.copy(
            left = if (shown.left <= pixel.x) 0f else shown.left,
            top = if (shown.top <= pixel.y) 0f else shown.top,
            right = if (size.width - shown.right <= pixel.x) size.width else shown.right,
            bottom = if (size.height - shown.bottom <= pixel.y) size.height else shown.bottom,
        )
    }
    val currentBounds by rememberUpdatedState(::visibleBounds)
    DisposableEffect(view) {
        val observer = view.viewTreeObserver
        val listener = ViewTreeObserver.OnPreDrawListener {
            if (!drawn[0]) return@OnPreDrawListener true
            val next = currentBounds()
            if (visible.value != next) {
                // Apply before recording this frame, even if Compose would replay a cached layer.
                Snapshot.withMutableSnapshot { visible.value = next }
            }
            true
        }
        observer.addOnPreDrawListener(listener)
        onDispose {
            if (observer.isAlive) observer.removeOnPreDrawListener(listener)
            else view.viewTreeObserver.removeOnPreDrawListener(listener)
        }
    }
    return onGloballyPositioned { coordinates ->
            placed[0] = coordinates
            visible.value = currentBounds()
        }
        .drawWithCache {
            // The outline depends on geometry, density and layout direction, not shade alpha.
            val corner =
                when (val outline = shape.createOutline(size, layoutDirection, this)) {
                    is Outline.Rounded -> outline.roundRect.topLeftCornerRadius.x
                    else -> 0f
                }
            onDrawBehind {
                // Observe pre-draw invalidation and read animated clip limits in the draw phase.
                clipWindow()
                val measured = visible.value
                var shown = if (drawn[0]) measured else currentBounds()
                // Window blur ignores view alpha: it follows the launch fade by hand.
                val alpha = (fade() * ShadeLaunchFade.alpha).coerceIn(0f, 1f)
                if (!allowed() || alpha < 0.01f || shown.width < 1f || shown.height < 1f) {
                    drawable[0]?.let { blur ->
                        blur.setVisible(false, false)
                        drawIntoCanvas { blur.draw(it.nativeCanvas) }
                    }
                    return@onDrawBehind
                }
                drawn[0] = true
                shown = clippedCorners(corner, shown, size, rimRadii)
                if (overArt) {
                    drawable[0]?.let { blur ->
                        blur.setVisible(false, false)
                        drawIntoCanvas { blur.draw(it.nativeCanvas) }
                    }
                    overArtPath.reset()
                    overArtPath.addRoundRect(
                        androidx.compose.ui.geometry.RoundRect(
                            shown,
                            CornerRadius(rimRadii[0], rimRadii[1]),
                            CornerRadius(rimRadii[2], rimRadii[3]),
                            CornerRadius(rimRadii[4], rimRadii[5]),
                            CornerRadius(rimRadii[6], rimRadii[7]),
                        )
                    )
                    drawPath(overArtPath, Color.White.copy(alpha = OVER_ART_FILL * alpha))
                    rimRect.set(shown.left, shown.top, shown.right, shown.bottom)
                    drawIntoCanvas {
                        val canvas = it.nativeCanvas
                        val save = canvas.saveLayerAlpha(rimRect, (alpha * 255).toInt())
                        LiquidGlass.drawRim(canvas, rimRect, rimRadii, density)
                        canvas.restoreToCount(save)
                    }
                    return@onDrawBehind
                }
                val root = view.viewRootImpl ?: return@onDrawBehind
                val blur =
                    drawable[0]
                        ?: root.createBackgroundBlurDrawable().also {
                            it.setXfermode(null)
                            drawable[0] = it
                        }
                blur.setVisible(true, false)
                blur.setMaterial(material)
                com.android.systemui.penguin.BlurDepth.set(
                    blur,
                    if (material in PANEL_MATERIALS) PANEL_DEPTH else 0,
                )
                blur.setColor(0)
                blur.setBlurRadius(
                    maxOf(radius, com.android.systemui.penguin.BackdropBlur.radius())
                )
                blur.setCornerRadius(
                    rimRadii[0],
                    rimRadii[1],
                    rimRadii[2],
                    rimRadii[3],
                    rimRadii[6],
                    rimRadii[7],
                    rimRadii[4],
                    rimRadii[5],
                )
                blur.setAlpha((alpha * 255).toInt())
                blur.setBounds(
                    shown.left.toInt(),
                    shown.top.toInt(),
                    shown.right.toInt(),
                    shown.bottom.toInt(),
                )
                drawIntoCanvas { blur.draw(it.nativeCanvas) }
            }
        }
}

private const val OVER_ART_FILL = 0.12f

/**
 * For artwork drawn in the shape's own window, which the compositor's blur cannot see. [cover] is
 * how far it hides the wallpaper.
 */
fun Modifier.clearGlassOverArt(cover: () -> Float): Modifier = drawWithCache {
    val rect = RectF(0f, 0f, size.width, size.height)
    val radius = size.minDimension / 2f
    val radii = FloatArray(8) { radius }
    onDrawBehind {
        LiquidGlassTune.generation.value
        val alpha = cover().coerceIn(0f, 1f)
        if (alpha < 0.01f || rect.isEmpty) return@onDrawBehind
        drawRoundRect(
            Color.White.copy(alpha = OVER_ART_FILL * alpha),
            cornerRadius = CornerRadius(radius),
        )
        drawIntoCanvas {
            val canvas = it.nativeCanvas
            val save = canvas.saveLayerAlpha(rect, (alpha * 255).toInt())
            LiquidGlass.drawRim(canvas, rect, radii, density)
            canvas.restoreToCount(save)
        }
    }
}

/**
 * Fits the glass of a [size] rounded rect with [corner] radius to [shown] and writes its corner
 * radii into [out], clockwise from the top left.
 */
private fun clippedCorners(
    corner: Float,
    shown: androidx.compose.ui.geometry.Rect,
    size: Size,
    out: FloatArray,
): androidx.compose.ui.geometry.Rect {
    val r = minOf(corner, size.width / 2f, size.height / 2f)
    if (r <= 0f) {
        out.fill(0f)
        return shown
    }
    if (shown.left > 0.5f || shown.right < size.width - 0.5f) {
        // Cut sideways (a carousel card): keep what is left of each corner's curve.
        val left = (r - shown.left).coerceAtLeast(0f)
        val top = (r - shown.top).coerceAtLeast(0f)
        val right = (r - (size.width - shown.right)).coerceAtLeast(0f)
        val bottom = (r - (size.height - shown.bottom)).coerceAtLeast(0f)
        val sx = if (left + right > shown.width) shown.width / (left + right) else 1f
        val sy = if (top + bottom > shown.height) shown.height / (top + bottom) else 1f
        out[0] = left * sx
        out[1] = top * sy
        out[2] = right * sx
        out[3] = top * sy
        out[4] = right * sx
        out[5] = bottom * sy
        out[6] = left * sx
        out[7] = bottom * sy
        return shown
    }
    if (shown.top <= size.height - r && shown.bottom >= r) {
        // Cut above or below: keep each corner centred where the outline's corner is, only
        // shorter. That stays inside the outline; fitting the cut-off curve bulged past the rim
        // and read as square corners.
        val top = (r - shown.top).coerceIn(0f, r)
        val bottom = (r - (size.height - shown.bottom)).coerceIn(0f, r)
        val topX = if (top > 0f) r else 0f
        val bottomX = if (bottom > 0f) r else 0f
        out[0] = topX
        out[1] = top
        out[2] = topX
        out[3] = top
        out[4] = bottomX
        out[5] = bottom
        out[6] = bottomX
        out[7] = bottom
        return shown.copy(left = 0f, right = size.width)
    }
    // How far the outline is in from each side at height y.
    fun inset(y: Float): Float {
        val d =
            when {
                y < r -> r - y
                y > size.height - r -> y - (size.height - r)
                else -> 0f
            }.coerceIn(0f, r)
        return r - kotlin.math.sqrt(r * r - d * d)
    }
    val inTop = inset(shown.top)
    val inBottom = inset(shown.bottom)
    // The narrowest the outline gets inside [shown]: none if it reaches the straight sides.
    val base =
        if (shown.top <= size.height - r && shown.bottom >= r) 0f else minOf(inTop, inBottom)
    // Where the outline comes back out to the rect's sides, below the top and above the bottom.
    val reach = kotlin.math.sqrt((r * r - (r - base) * (r - base)).coerceAtLeast(0f))
    val yTop = if (inTop <= base) shown.top else (r - reach).coerceIn(shown.top, shown.bottom)
    val yBottom =
        if (inBottom <= base) shown.bottom
        else (size.height - r + reach).coerceIn(shown.top, shown.bottom)
    val rect = shown.copy(left = base, right = size.width - base)
    var topX = inTop - base
    var topY = yTop - shown.top
    var bottomX = inBottom - base
    var bottomY = shown.bottom - yBottom
    val sx = if (2f * maxOf(topX, bottomX) > rect.width) rect.width / (2f * maxOf(topX, bottomX)) else 1f
    val sy = if (topY + bottomY > rect.height) rect.height / (topY + bottomY) else 1f
    topX *= sx
    bottomX *= sx
    topY *= sy
    bottomY *= sy
    out[0] = topX
    out[1] = topY
    out[2] = topX
    out[3] = topY
    out[4] = bottomX
    out[5] = bottomY
    out[6] = bottomX
    out[7] = bottomY
    return rect
}

object LiquidGlassGlyphs {
    private val bySpec =
        mapOf(
            "wifi" to R.drawable.lg_glyph_wifi,
            "internet" to R.drawable.lg_glyph_wifi,
            "cell" to R.drawable.lg_glyph_antenna_radiowaves_left_right,
            "cast" to R.drawable.lg_glyph_rectangle_on_rectangle,
            "dnd" to R.drawable.lg_glyph_moon_fill,
            "wallet" to R.drawable.lg_glyph_creditcard_fill,
            "airplane" to R.drawable.lg_glyph_airplane,
            "rotation" to R.drawable.lg_glyph_lock_rotation,
            "battery" to R.drawable.lg_glyph_battery_25,
            "alarm" to R.drawable.lg_glyph_alarm_fill,
            "controls" to R.drawable.lg_glyph_house_fill,
            "screenrecord" to R.drawable.lg_glyph_smallcircle_fill_circle,
            "hotspot" to R.drawable.lg_glyph_personalhotspot,
            "location" to R.drawable.lg_glyph_location_fill,
            "mictoggle" to R.drawable.lg_glyph_mic_fill,
            "cameratoggle" to R.drawable.lg_glyph_camera_fill,
            "qr_code_scanner" to R.drawable.lg_glyph_qrcode_viewfinder,
            "dark" to R.drawable.lg_glyph_circle_lefthalf_fill,
        )

    @JvmStatic fun forSpec(spec: String): Int? = bySpec[spec]

    fun swap(spec: String, icon: Icon): Icon =
        forSpec(spec)?.let { Icon.Resource(it, icon.contentDescription) } ?: icon
}
