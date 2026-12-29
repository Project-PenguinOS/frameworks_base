/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-FileCopyrightText: Lunaris AOSP (glass shader)
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.shared.clocks

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RuntimeShader
import android.graphics.Shader
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// Shared by SystemUI's clocks and the launcher's home clock.

class ClockGlassMaterial(
    val clear: Bitmap,
    val blurred: Bitmap,
    val sides: Bitmap,
    val screenWidth: Int,
    val screenHeight: Int,
) {
    /** Screen pixels to [clear] pixels. */
    val scale: Float = clear.width.toFloat() / screenWidth

    /** Frosted through and through, to go over a backdrop that is itself blurred. */
    fun frosted() = ClockGlassMaterial(blurred, blurred, sides, screenWidth, screenHeight)

    fun newShader(): RuntimeShader {
        fun bitmapShader(bitmap: Bitmap) =
            BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
                setLocalMatrix(
                    Matrix().apply {
                        setScale(
                            clear.width.toFloat() / bitmap.width,
                            clear.height.toFloat() / bitmap.height,
                        )
                    }
                )
            }
        val angle = Math.toRadians(RIM_ROTATION)
        return RuntimeShader(SHADER).apply {
            setInputShader("clear", bitmapShader(clear))
            setInputShader("blurred", bitmapShader(blurred))
            setInputShader("blurSides", bitmapShader(sides))
            setFloatUniform("blurAmount", 1f)
            setFloatUniform("refraction", 0.094f)
            setFloatUniform("lens", clockLensAmount())
            setFloatUniform("refractionWidth", 0.030f)
            setFloatUniform("chromatic", 0.014f)
            setFloatUniform("contrast", 1.47f)
            setFloatUniform("rimStrength", 2.6f)
            setFloatUniform("rimTrig", cos(angle).toFloat(), sin(angle).toFloat())
            setFloatUniform("softRim", 1.05f, 0.85f, 0.49f)
            setFloatUniform("borderStrength", 0f)
            setFloatUniform("rimWidth", 0.92f)
            setFloatUniform("dateLens", 0f)
            setFloatUniform("dateFade", 1f)
            setFloatUniform("shadowStrength", 0.35f)
            setFloatUniform("shadowOffset", 0f, -3f)
            setFloatUniform("shadowRadius", 10f, 10f)
            setFloatUniform("outline", 0f)
            setFloatUniform("material", 1f)
            setColorUniform("tint", Color.WHITE)
            setFloatUniform("tintOpacity", 0.2f)
            setFloatUniform("wallpaperSize", clear.width.toFloat(), clear.height.toFloat())
            setFloatUniform("mapX", 1f, 0f, 0f)
            setFloatUniform("mapY", 0f, 1f, 0f)
            setFloatUniform("mapW", 0f, 0f, 1f)
            setFloatUniform("glyphSize", 1f, 1f)
            setFloatUniform("glyphOrigin", 0f, 0f)
        }
    }

    companion object {
        private const val RIM_ROTATION = 141.0
        const val BLUR_RADIUS = 120
        private const val MIN_SIDES_BLUR = 60
        private const val MAX_WIDTH = 540f

        fun prepare(
            background: Bitmap,
            screenWidth: Int,
            screenHeight: Int,
            blurRadius: Int = BLUR_RADIUS,
        ): ClockGlassMaterial {
            val scale = minOf(1f, MAX_WIDTH / background.width)
            val width = maxOf(1, (background.width * scale).toInt())
            val height = maxOf(1, (background.height * scale).toInt())
            val clear = Bitmap.createScaledBitmap(background, width, height, true)
            val reference = maxOf(screenWidth, screenHeight)
            val blurred = blur(clear, blurRadius, reference)
            val sidesSource =
                if (blurRadius >= MIN_SIDES_BLUR) blurred
                else blur(clear, MIN_SIDES_BLUR, reference)
            val sides =
                Bitmap.createScaledBitmap(
                    sidesSource,
                    (width / 2).coerceAtLeast(1),
                    (height / 2).coerceAtLeast(1),
                    true,
                )
            return ClockGlassMaterial(clear, blurred, sides, screenWidth, screenHeight)
        }

        private fun blur(clear: Bitmap, radius: Int, reference: Int): Bitmap {
            val width = clear.width
            val height = clear.height
            val pixels = IntArray(width * height)
            clear.getPixels(pixels, 0, width, 0, 0, width, height)
            val base = maxOf(radius * (height.toFloat() / reference) / 6f, 0.01f)
            val passes = ceil((radius / 6f) * (radius / 6f)).toInt().coerceIn(1, 8)
            val spread = base / sqrt(passes.toFloat())
            var input = pixels
            var output = IntArray(pixels.size)
            repeat(passes) {
                for (horizontal in listOf(true, false)) {
                    blurPass(input, output, width, height, spread, horizontal)
                    val swap = input
                    input = output
                    output = swap
                }
            }
            return Bitmap.createBitmap(input, width, height, Bitmap.Config.ARGB_8888)
        }

        private fun blurPass(
            input: IntArray,
            output: IntArray,
            width: Int,
            height: Int,
            spread: Float,
            horizontal: Boolean,
        ) {
            val offsets =
                floatArrayOf(
                    0f,
                    1.384615f * spread,
                    -1.384615f * spread,
                    3.230769f * spread,
                    -3.230769f * spread,
                )
            val weights = floatArrayOf(0.227027f, 0.316216f, 0.316216f, 0.070270f, 0.070270f)
            val count = if (horizontal) width else height
            val indices = Array(5) { IntArray(count) }
            val next = Array(5) { IntArray(count) }
            val fractions = Array(5) { FloatArray(count) }
            for (tap in 0..4) for (p in 0 until count) {
                val sample = (p + offsets[tap]).coerceIn(0f, (count - 1).toFloat())
                indices[tap][p] = floor(sample).toInt()
                next[tap][p] = (indices[tap][p] + 1).coerceAtMost(count - 1)
                fractions[tap][p] = sample - indices[tap][p]
            }
            for (y in 0 until height) for (x in 0 until width) {
                var red = 0f
                var green = 0f
                var blue = 0f
                var alpha = 0f
                val p = if (horizontal) x else y
                for (tap in 0..4) {
                    val a =
                        input[
                            if (horizontal) y * width + indices[tap][p]
                            else indices[tap][p] * width + x]
                    val b =
                        input[
                            if (horizontal) y * width + next[tap][p] else next[tap][p] * width + x]
                    val t = fractions[tap][p]
                    val weight = weights[tap]
                    red += (((a ushr 16) and 255) * (1f - t) + ((b ushr 16) and 255) * t) * weight
                    green += (((a ushr 8) and 255) * (1f - t) + ((b ushr 8) and 255) * t) * weight
                    blue += ((a and 255) * (1f - t) + (b and 255) * t) * weight
                    alpha += ((a ushr 24) * (1f - t) + (b ushr 24) * t) * weight
                }
                output[y * width + x] =
                    (alpha.roundToInt().coerceIn(0, 255) shl 24) or
                        (red.roundToInt().coerceIn(0, 255) shl 16) or
                        (green.roundToInt().coerceIn(0, 255) shl 8) or
                        blue.roundToInt().coerceIn(0, 255)
            }
        }
    }
}

/** The glass fill, from Lunaris AOSP's clock glass, reading its shadow from the clock itself. */
private const val SHADER =
    """
        uniform shader clear;
        uniform shader blurred;
        uniform shader blurSides;
        uniform float blurAmount;
        uniform float lens;
        uniform shader glyph;
        uniform float refraction;
        uniform float refractionWidth;
        uniform float chromatic;
        uniform float contrast;
        uniform float rimStrength;
        uniform float2 rimTrig;
        uniform float3 softRim;
        uniform float borderStrength;
        uniform float rimWidth;
        uniform float dateLens;
        uniform float dateFade;
        uniform float shadowStrength;
        uniform float2 shadowOffset;
        uniform float2 shadowRadius;
        layout(color) uniform half4 tint;
        uniform float tintOpacity;
        uniform float2 wallpaperSize;
        uniform float2 glyphSize;
        uniform float2 glyphOrigin;
        uniform float3 mapX;
        uniform float3 mapY;
        uniform float3 mapW;
        uniform float outline;
        // 1 is glass, 0 the clock's own colours.
        uniform float material;

        float alphaAt(float2 p) { return glyph.eval(p).a; }
        float shadowAt(float2 p) { return glyph.eval(p).a; }

        half3 backgroundAt(float2 p) {
            // Liquid lens: nearly clear glass.
            float f = blurAmount * (1.0 - 0.92 * lens);
            if (f <= 0.0) return clear.eval(p).rgb;
            if (f >= 1.0) return blurred.eval(p).rgb;
            return mix(clear.eval(p).rgb, blurred.eval(p).rgb, f);
        }

        // The edges squeeze a large part of the picture into a few pixels: sharp, it turns to noise.
        half3 glassAt(float2 p, float edge) {
            return mix(backgroundAt(p), blurSides.eval(p).rgb, edge);
        }

        half4 main(float2 p) {
            float spread = 1.5;
            float a = alphaAt(p);
            float2 edge = clamp(min(p - glyphOrigin, glyphSize - p + glyphOrigin) * 0.5, 0.0, 1.0);
            float coverage = smoothstep(0.05, 0.25, a) * edge.x * edge.y;
            float shadow = 0.0;
            if (outline < 0.5 && shadowStrength > 0.0 && blurAmount > 0.0) {
                float2 c = p + shadowOffset;
                float2 ir = shadowRadius * 0.5;
                float2 id = ir * 0.7071;
                shadow = shadowAt(c) * 0.28;
                shadow += (shadowAt(c + float2(ir.x, 0)) + shadowAt(c - float2(ir.x, 0))
                    + shadowAt(c + float2(0, ir.y)) + shadowAt(c - float2(0, ir.y))
                    + shadowAt(c + id) + shadowAt(c - id)
                    + shadowAt(c + float2(id.x, -id.y)) + shadowAt(c + float2(-id.x, id.y))) * 0.09;
                shadow = clamp(shadow, 0.0, 1.0) * (1.0 - a) * 0.5 * shadowStrength * blurAmount;
            }
            float alpha = coverage + shadow * (1.0 - coverage);
            if (outline < 0.5 && alpha <= 0.0) return half4(0);
            float3 pos = float3(p, 1);
            float w = dot(mapW, pos);
            w = abs(w) < 0.0001 ? 0.0001 : w;
            float2 bg = float2(dot(mapX, pos), dot(mapY, pos)) / w;
            float ar = alphaAt(p + float2(spread, 0));
            float al = alphaAt(p - float2(spread, 0));
            float au = alphaAt(p + float2(0, spread));
            float ad = alphaAt(p - float2(0, spread));
            float2 grad = float2(ar - al, au - ad);
            float magnitude = length(grad);
            float2 normal = magnitude > 0.001 ? grad / magnitude : float2(0, 1);
            float rs = max(1.0, refractionWidth * mix(35.0, 70.0, dateLens));
            float softAlpha = (a + alphaAt(p + float2(rs, 0)) + alphaAt(p - float2(rs, 0))
                + alphaAt(p + float2(0, rs)) + ad) / 5.0;
            // Only the outline bends: a translucent fill is not an edge.
            float bulge = min(1.0 - clamp(softAlpha, 0.0, 1.0), mix(1.0, 0.5, lens))
                * smoothstep(0.01, 0.06, magnitude);
            float dw = dot(mapW.xy, normal);
            float2 n = float2(dot(mapX.xy, normal) * w - dot(mapX, pos) * dw,
                dot(mapY.xy, normal) * w - dot(mapY, pos) * dw) / (w * w);
            n = length(n) > 0.0001 ? normalize(n) : float2(0, 1);
            float fade = mix(1.0, dateFade, dateLens);
            float2 offset = n * bulge * refraction * blurAmount * fade * 0.7 * wallpaperSize
                * (1.0 + 1.4 * lens);
            float2 split = n * chromatic * blurAmount * bulge * 2.0 * wallpaperSize.y;
            float bend = smoothstep(0.02, 0.2, bulge) * blurAmount;
            half3 color = glassAt(bg + offset, bend);
            if (dateLens < 0.5 && chromatic * blurAmount > 0.0001) {
                color.r = glassAt(bg + offset + split, bend).r;
                color.b = glassAt(bg + offset - split, bend).b;
            }
            color = mix(color, tint.rgb, tintOpacity * (1.0 - 0.75 * lens));
            color = clamp((color - 0.5) * mix(contrast, 1.08, lens) + 0.5, 0.0, 1.0);
            float2 rotated = float2(normal.x * rimTrig.x + normal.y * rimTrig.y,
                normal.x * rimTrig.y - normal.y * rimTrig.x);
            float light = sqrt(max(0.0, -rotated.x * rotated.y));
            float dark = sqrt(max(0.0, rotated.x * rotated.y));
            float rimAlpha = pow(clamp(a, 0.0, 1.0), 1.0 / max(rimWidth, 0.25));
            float rimMask = smoothstep(0.02, 0.08, rimAlpha) * (1.0 - smoothstep(0.3, 0.4, rimAlpha));
            float sharp = rimMask * smoothstep(0.0, 2.5, light) * 1.05;
            float glowSpread = max(spread, softRim.y * 6.0);
            float glowAlpha = (alphaAt(p + float2(glowSpread, 0)) + alphaAt(p - float2(glowSpread, 0))
                + alphaAt(p + float2(0, glowSpread)) + alphaAt(p - float2(0, glowSpread))) * 0.25;
            float glowFall = clamp(a - glowAlpha, 0.0, 1.0);
            float glow = glowFall * glowFall * glowFall * smoothstep(0.3, 1.6, light) * 0.125 * softRim.x;
            half3 surround = color / max(max(color.r, max(color.g, color.b)), 0.05);
            half3 glowColor = mix(half3(1), clamp(surround, 0.0, 1.0), softRim.z);
            float border = rimMask * smoothstep(0.0, 0.7, dark) * borderStrength * blurAmount * 0.7;
            color = mix(color, half3(0), border);
            color += (half3(sharp) + glowColor * glow * (1.0 - sharp)) * rimStrength * blurAmount * fade;
            half4 glass = half4(clamp(color, 0.0, 1.0) * coverage, alpha);
            return material < 1.0 ? mix(glyph.eval(p), glass, half(material)) : glass;
        }
    """

/** 1 while the Liquid lens is on, else 0. */
fun clockLensAmount(): Float =
    if (android.os.SystemProperties.get("persist.sys.penguin.liquid_glass_lens").isNullOrEmpty()) 0f
    else 1f

