/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-FileCopyrightText: Lunaris AOSP (glass shader and wallpaper blur)
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.keyguard.ui.view

import android.app.ActivityManager
import android.app.WallpaperManager
import android.content.Context
import android.database.ContentObserver
import android.graphics.Bitmap
import android.net.Uri
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import com.android.systemui.clocks.glass.ClockGlassWallpaper as CustomClockGlassWallpaper
import com.android.systemui.qs.shared.style.LiquidGlass
import com.android.systemui.clocks.glass.glassCropToFill
import com.android.systemui.clocks.glass.glassFallbackPicture
import com.android.systemui.clocks.glass.glassWallpaperRegion
import com.android.systemui.clocks.glass.litForClock
import com.android.systemui.wallpapers.LightSweepWallpaper

const val CLOCK_GLASS_SETTING = "lock_screen_clock_glass"

/** With the clock glass on, keep the date, weather and other text out of the glass. */
const val CLOCK_GLASS_CLOCK_ONLY_SETTING = "lock_screen_clock_glass_clock_only"

private const val TAG = "ClockGlass"

/** The wallpaper & style gallery draws its live wallpapers here as a still picture. */
private val GALLERY_URI = Uri.parse("content://com.android.wallpaper.clockglass/wallpaper")

/** Draws a clock [view] as glass for the picker previews. Run the returned handle to stop. */
class ClockGlassViewEffect(private val view: View) : ViewTreeObserver.OnPreDrawListener {
    private val context = view.context
    private val location = IntArray(2)
    private var material: ClockGlassMaterial? = null
    private var shader: RuntimeShader? = null
    private var applied = FloatArray(5) { Float.NaN }
    private var effectSet = false

    private val observer =
        object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = refresh()
        }
    private val wallpaper = Runnable { refresh() }

    fun attach(): () -> Unit {
        context.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(CLOCK_GLASS_SETTING),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        ClockGlassWallpaper.listen(context, wallpaper)
        val tree = view.viewTreeObserver
        tree.addOnPreDrawListener(this)
        refresh()
        return {
            context.contentResolver.unregisterContentObserver(observer)
            ClockGlassWallpaper.unlisten(wallpaper)
            (if (tree.isAlive) tree else view.viewTreeObserver).removeOnPreDrawListener(this)
            view.setRenderEffect(null)
            effectSet = false
        }
    }

    private fun refresh() {
        val enabled =
            Settings.Secure.getIntForUser(
                context.contentResolver,
                CLOCK_GLASS_SETTING,
                0,
                ActivityManager.getCurrentUser(),
            ) != 0
        val next = if (enabled) ClockGlassWallpaper.current(context) else null
        if (next !== material) {
            material = next
            shader = next?.newShader()
            applied.fill(Float.NaN)
        }
        update()
        view.invalidate()
    }

    override fun onPreDraw(): Boolean {
        update()
        return true
    }

    private fun update() {
        val material = material
        val shader = shader
        if (material == null || shader == null || view.width <= 0 || view.height <= 0) {
            if (effectSet) {
                view.setRenderEffect(null)
                effectSet = false
            }
            return
        }
        // The glyph is drawn scaled by its own and its parents' scale (the preview fits the
        // large clock); the wallpaper picture is the screen at a smaller size.
        var scale = view.scaleX
        var parent = view.parent
        while (parent is View) {
            scale *= parent.scaleX
            parent = parent.parent
        }
        view.getLocationInWindow(location)
        val x = location[0].toFloat()
        val y = location[1].toFloat()
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        if (applied[0] == x && applied[1] == y && applied[2] == scale && applied[3] == w &&
            applied[4] == h) {
            return
        }
        applied[0] = x
        applied[1] = y
        applied[2] = scale
        applied[3] = w
        applied[4] = h
        val k = material.scale
        shader.setFloatUniform("mapX", k * scale, 0f, k * x)
        shader.setFloatUniform("mapY", 0f, k * scale, k * y)
        shader.setFloatUniform("mapW", 0f, 0f, 1f)
        shader.setFloatUniform("glyphSize", w, h)
        shader.setFloatUniform("glyphOrigin", 0f, 0f)
        shader.setFloatUniform("shadowOffset", 0f, -3f / scale)
        shader.setFloatUniform("shadowRadius", 10f / scale, 10f / scale)
        // Like Lunaris, the glass reads a softened copy of the digits so its edges stay smooth.
        val soften = GLYPH_SOFTEN_DP * view.resources.displayMetrics.density
        view.setRenderEffect(
            RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(shader, "glyph"),
                RenderEffect.createBlurEffect(soften, soften, Shader.TileMode.DECAL),
            )
        )
        effectSet = true
    }
}

/** Blur of the glyph the glass is shaped from (Lunaris glyphBlur 36, at about 3 px per dp). */
private const val GLYPH_SOFTEN_DP = 1.2f

/** The lock wallpaper at a small size, clear and blurred, to fill the clock with. */
typealias ClockGlassMaterial = com.android.systemui.shared.clocks.ClockGlassMaterial

/** Loads the lock wallpaper for the glass off the main thread, again when it changes. */
object ClockGlassWallpaper {
    private data class Key(val user: Int, val width: Int, val height: Int)

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val listeners = mutableSetOf<Runnable>()
    private var manager: WallpaperManager? = null
    private var appContext: Context? = null
    private var generation = 0
    private var material: ClockGlassMaterial? = null
    private var materialKey: Key? = null
    private var materialGeneration = -1
    private var loading: Key? = null
    // Media artwork drawn over the lock wallpaper, and the glass made from it.
    private var artwork: Bitmap? = null
    private var artworkMaterial: ClockGlassMaterial? = null
    private var homeMaterial: ClockGlassMaterial? = null
    private var homeKey: Key? = null
    private var homeGeneration = -1
    private var homeLoading: Key? = null

    private val changed =
        WallpaperManager.OnColorsChangedListener { _, _ ->
            generation++
            appContext?.let { load(it, keyFor(it)) }
        }
    private val galleryChanged =
        object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                generation++
                appContext?.let { load(it, keyFor(it)) }
            }
        }

    /** Rebuilds the glass when a live wallpaper changes its picture. */
    fun invalidate() {
        generation++
        appContext?.let { load(it, keyFor(it)) }
    }

    // Penguin Laboratory's lock screen blur.
    private val blurChanged =
        object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                generation++
                val app = appContext ?: return
                artwork?.let {
                    artwork = null
                    setArtwork(app, it)
                }
                load(app, keyFor(app))
            }
        }

    private fun blurRadius(context: Context): Int =
        ClockGlassMaterial.BLUR_RADIUS *
            Settings.Secure.getIntForUser(
                    context.contentResolver,
                    LiquidGlass.LOCK_BLUR,
                    100,
                    ActivityManager.getCurrentUser(),
                )
                .coerceIn(0, 200) / 100

    fun listen(context: Context, listener: Runnable) {
        val app = context.applicationContext ?: context
        if (manager == null) {
            appContext = app
            manager = app.getSystemService(WallpaperManager::class.java)
            runCatching { manager?.addOnColorsChangedListener(changed, main, UserHandle.USER_ALL) }
                .onFailure { Log.w(TAG, "Cannot watch wallpaper changes", it) }
            runCatching {
                    app.contentResolver.registerContentObserver(
                        GALLERY_URI,
                        true,
                        galleryChanged,
                        UserHandle.USER_ALL,
                    )
                }
                .onFailure { Log.w(TAG, "Cannot watch the gallery wallpaper", it) }
            app.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(LiquidGlass.LOCK_BLUR),
                false,
                blurChanged,
                UserHandle.USER_ALL,
            )
        }
        listeners.add(listener)
    }

    fun unlisten(listener: Runnable) {
        listeners.remove(listener)
    }

    /**
     * Fills the glass with [bitmap] while media artwork covers the wallpaper; null returns to the
     * wallpaper.
     */
    fun setArtwork(context: Context, bitmap: Bitmap?) {
        if (bitmap === artwork) return
        artwork = bitmap
        artworkMaterial = null
        CustomClockGlassWallpaper.setArtwork(bitmap)
        if (bitmap == null) {
            listeners.toList().forEach { it.run() }
            return
        }
        val key = keyFor(context)
        worker.execute {
            val result =
                runCatching {
                        ClockGlassMaterial.prepare(
                                centerCrop(bitmap, key.width, key.height),
                                key.width,
                                key.height,
                                maxOf(blurRadius(context), ClockGlassMaterial.BLUR_RADIUS),
                            )
                            .frosted()
                    }
                    .onFailure { Log.w(TAG, "Cannot prepare the clock glass from artwork", it) }
                    .getOrNull()
            main.post {
                if (artwork !== bitmap) return@post
                artworkMaterial = result
                listeners.toList().forEach { it.run() }
            }
        }
    }

    /** The material for the screen as it is now, or null while it loads or without one. */
    fun current(context: Context): ClockGlassMaterial? {
        if (artwork != null) artworkMaterial?.let { return it }
        val key = keyFor(context)
        if (key != materialKey || materialGeneration != generation) load(context, key)
        return material.takeIf { key == materialKey }
    }

    fun currentHome(context: Context): ClockGlassMaterial? {
        val key = keyFor(context)
        if (key != homeKey || homeGeneration != generation) loadHome(context, key)
        return homeMaterial.takeIf { key == homeKey }
    }

    private fun loadHome(context: Context, key: Key) {
        if (homeLoading == key) return
        homeLoading = key
        val version = generation
        val app = context.applicationContext ?: context
        val radius = blurRadius(app)
        worker.execute {
            val result =
                runCatching {
                        val userContext = app.createContextAsUser(UserHandle.of(key.user), 0)
                        val picture =
                            runCatching { decode(userContext, key.width, key.height, home = true) }
                                .onFailure { Log.w(TAG, "Cannot read the home wallpaper", it) }
                                .getOrNull()
                                ?: glassFallbackPicture(userContext, key.width, key.height)
                        ClockGlassMaterial.prepare(picture, key.width, key.height, radius)
                    }
                    .onFailure { Log.w(TAG, "Cannot prepare the home clock glass", it) }
                    .getOrNull()
            main.post {
                if (homeLoading == key) homeLoading = null
                homeMaterial = result
                homeKey = key
                homeGeneration = version
                listeners.toList().forEach { it.run() }
            }
        }
    }

    private fun keyFor(context: Context): Key {
        val bounds =
            context.getSystemService(WindowManager::class.java)?.maximumWindowMetrics?.bounds
        val metrics = context.resources.displayMetrics
        return Key(
            ActivityManager.getCurrentUser(),
            (bounds?.width() ?: metrics.widthPixels).coerceAtLeast(1),
            (bounds?.height() ?: metrics.heightPixels).coerceAtLeast(1),
        )
    }

    private fun load(context: Context, key: Key) {
        if (loading == key) return
        loading = key
        val version = generation
        val app = context.applicationContext ?: context
        val radius = blurRadius(app)
        worker.execute {
            val result =
                runCatching {
                        val userContext = app.createContextAsUser(UserHandle.of(key.user), 0)
                        val picture =
                            runCatching { decode(userContext, key.width, key.height) }
                                .onFailure { Log.w(TAG, "Cannot read the wallpaper", it) }
                                .getOrNull()
                                ?: glassFallbackPicture(userContext, key.width, key.height)
                        ClockGlassMaterial.prepare(picture, key.width, key.height, radius)
                    }
                    .onFailure { Log.w(TAG, "Cannot prepare the clock glass", it) }
                    .getOrNull()
            main.post {
                if (loading == key) loading = null
                material = result
                materialKey = key
                materialGeneration = version
                listeners.toList().forEach { it.run() }
            }
        }
    }

    private fun decode(context: Context, width: Int, height: Int, home: Boolean = false): Bitmap? {
        val wm = context.getSystemService(WallpaperManager::class.java) ?: return null
        val which =
            if (home) WallpaperManager.FLAG_SYSTEM
            else if (wm.getWallpaperId(WallpaperManager.FLAG_LOCK) >= 0) WallpaperManager.FLAG_LOCK
            else WallpaperManager.FLAG_SYSTEM
        // A live wallpaper has no picture to sample, but the gallery's ones draw one for the glass.
        val live = wm.getWallpaperInfo(which)
        if (LightSweepWallpaper.isShownBy(live)) {
            return LightSweepWallpaper.clockPicture(lock = !home, width, height)
        }
        if (live != null) {
            if (live.packageName != "com.android.wallpaper" ||
                (!live.serviceName.endsWith(".GalleryWallpaperService") &&
                    !live.serviceName.endsWith(".GalleryEffectService"))) return null
            val uri = GALLERY_URI.buildUpon()
                .appendQueryParameter("width", width.toString())
                .appendQueryParameter("height", height.toString())
                .appendQueryParameter("lock", if (which == WallpaperManager.FLAG_LOCK) "1" else "0")
                .build()
            return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        }
        fun open() = wm.getWallpaperFile(which)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open()?.use { BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options =
            BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inSampleSize = 1
                while (
                    bounds.outWidth / (inSampleSize * 2) >= width &&
                        bounds.outHeight / (inSampleSize * 2) >= height
                ) inSampleSize *= 2
            }
        val raw =
            open()?.use { BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, options) }
                ?: return null
        try {
            val region = glassWallpaperRegion(wm, which, width, height)?.let {
                val k = raw.width.toFloat() / bounds.outWidth
                RectF(it.left * k, it.top * k, it.right * k, it.bottom * k)
            }
            return litForClock(glassCropToFill(raw, width, height, region))
        } finally {
            raw.recycle()
        }
    }
}

/** 1 while the Liquid lens is on, else 0. */
fun clockLensAmount(): Float = com.android.systemui.shared.clocks.clockLensAmount()

/** [source] cropped to fill [width] x [height] around its centre, as the wallpaper is shown. */
private fun centerCrop(source: Bitmap, width: Int, height: Int): Bitmap {
    val raw =
        if (source.config == Bitmap.Config.HARDWARE) source.copy(Bitmap.Config.ARGB_8888, false)
        else source
    val scale = maxOf(width.toFloat() / raw.width, height.toFloat() / raw.height)
    val w = raw.width * scale
    val h = raw.height * scale
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
        Canvas(it).apply {
            drawColor(Color.BLACK)
            drawBitmap(
                raw,
                null,
                RectF((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
        }
        if (raw !== source) raw.recycle()
    }
}
