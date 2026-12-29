/*
 * Copyright (C) 2024-2026 Lunaris AOSP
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
package com.android.dialer.expressive

import android.content.SharedPreferences
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toIntSize
import androidx.preference.PreferenceManager

val DIALER_GLASS_BLUR: Dp = 24.dp
internal const val LIQUID_GLASS_LENS_KEY = "liquid_glass_lens"

private const val LIQUID_LENS_SHADER = """
uniform shader content;
uniform float2 size;
uniform float radius;
uniform float bevel;
uniform float refraction;
uniform float chromatic;
half4 main(float2 xy) {
  float2 hs = size * 0.5;
  float2 c = xy - hs;
  float minHalf = max(min(hs.x, hs.y), 0.0);
  float r = clamp(radius, 0.0, minHalf);
  float2 k = abs(c) - hs + r;
  float sd = length(max(k, 0.0)) + min(max(k.x, k.y), 0.0) - r;
  float h = min(bevel, minHalf * 0.5);
  half4 base = content.eval(xy);
  half3 color = base.rgb;
  if (h >= 1.0 && -sd < h) {
    float x = clamp(1.0 + min(sd, 0.0) / h, 0.0, 1.0);
    float bend = 1.0 - sqrt(max(1.0 - x * x, 0.0));
    float2 q = abs(c) - hs + min(r * 1.5, minHalf);
    float2 n = (q.x >= 0.0 || q.y >= 0.0)
        ? normalize(max(q, 0.0) + 0.0001)
        : (q.x >= q.y ? float2(1.0, 0.0) : float2(0.0, 1.0));
    n *= float2(c.x < 0.0 ? -1.0 : 1.0, c.y < 0.0 ? -1.0 : 1.0);
    float2 dir = normalize(n + c / max(length(c), 0.001));
    float disp = min(bend * refraction * h / bevel, minHalf + min(sd, 0.0));
    float2 at = xy - dir * disp;
    float2 split = dir * bend * chromatic * 0.3 * h;
    color = half3(content.eval(at + split).r, content.eval(at).g,
        content.eval(at - split).b);
  }
  half luma = dot(color, half3(0.2126, 0.7152, 0.0722));
  color = mix(half3(luma), color, 1.35);
  return half4(clamp(color, half3(0.0), half3(1.0)), base.a);
}
"""

@Composable
internal fun rememberLiquidGlassLens(): Boolean {
    val context = LocalContext.current
    val preferences = remember(context) { PreferenceManager.getDefaultSharedPreferences(context) }
    var enabled by remember(preferences) { mutableStateOf(preferences.getBoolean(LIQUID_GLASS_LENS_KEY, false)) }
    DisposableEffect(preferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == LIQUID_GLASS_LENS_KEY) {
                enabled = preferences.getBoolean(LIQUID_GLASS_LENS_KEY, false)
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        enabled = preferences.getBoolean(LIQUID_GLASS_LENS_KEY, false)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return enabled
}

@Stable
class DialerGlassBackdrop internal constructor(
    internal val layer: GraphicsLayer,
) {
    internal var sourceCoordinates: LayoutCoordinates? by mutableStateOf(null, neverEqualPolicy())
}

@Composable
fun rememberDialerGlassBackdrop(): DialerGlassBackdrop {
    val layer = rememberGraphicsLayer()
    return remember(layer) { DialerGlassBackdrop(layer) }
}

fun Modifier.dialerGlassSource(backdrop: DialerGlassBackdrop): Modifier =
    this
        .onGloballyPositioned { if (it.isAttached) backdrop.sourceCoordinates = it }
        .drawWithContent {
            val intSize = size.toIntSize()
            if (intSize.width <= 0 || intSize.height <= 0) {
                drawContent()
                return@drawWithContent
            }
            backdrop.layer.record(intSize) {
                this@drawWithContent.drawContent()
            }
            drawLayer(backdrop.layer)
        }

private class GlassDrawCache {
    var shader: RuntimeShader? = null
    var effectSize: Size = Size.Unspecified
    var effectRadiusPx: Float = Float.NaN
    var effectLiquidLens: Boolean = false
    var renderEffect: RenderEffect? = null

    var pathSize: Size = Size.Unspecified
    var pathDirection: LayoutDirection? = null
    var pathShape: Shape? = null
    val path: Path = Path()
}

fun Modifier.dialerGlass(
    backdrop: DialerGlassBackdrop,
    shape: Shape,
    blurRadius: Dp = DIALER_GLASS_BLUR,
    tint: Color = Color.Unspecified,
    highlight: Color = Color.Unspecified,
): Modifier = composed {
    val effectLayer = rememberGraphicsLayer()
    val liquidLens = rememberLiquidGlassLens()
    val cache = remember { GlassDrawCache() }
    var selfCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy()) }

    this
        .onGloballyPositioned { if (it.isAttached) selfCoordinates = it }
        .drawBehind {
            val intSize = size.toIntSize()
            if (intSize.width <= 0 || intSize.height <= 0) return@drawBehind
            val sourceCoords = backdrop.sourceCoordinates ?: return@drawBehind
            val selfCoords = selfCoordinates ?: return@drawBehind
            if (!sourceCoords.isAttached || !selfCoords.isAttached) return@drawBehind
            val sourceLayer = backdrop.layer

            val offset =
                try {
                    sourceCoords.localPositionOf(selfCoords)
                } catch (_: Throwable) {
                    selfCoords.positionInWindow() - sourceCoords.positionInWindow()
                }

            val radiusPx = blurRadius.toPx()
            if (cache.effectSize != size || cache.effectRadiusPx != radiusPx || cache.effectLiquidLens != liquidLens) {
                cache.effectSize = size
                cache.effectRadiusPx = radiusPx
                cache.effectLiquidLens = liquidLens
                cache.renderEffect =
                    if (liquidLens && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        size.width > 1f && size.height > 1f) {
                        runCatching {
                            val lens = cache.shader ?: RuntimeShader(LIQUID_LENS_SHADER).also { cache.shader = it }
                            val half = minOf(size.width, size.height) * 0.5f
                            val bevel = maxOf(1f, 9.dp.toPx())
                            lens.setFloatUniform("size", size.width, size.height)
                            lens.setFloatUniform("radius", half)
                            lens.setFloatUniform("bevel", bevel)
                            lens.setFloatUniform("refraction", 18.dp.toPx())
                            lens.setFloatUniform("chromatic", 0.16f)
                            val lensEffect = AndroidRenderEffect.createRuntimeShaderEffect(lens, "content")
                            val combined = if (radiusPx > 0f) {
                                val softBlur = AndroidRenderEffect.createBlurEffect(
                                    maxOf(1f, radiusPx * 0.42f),
                                    maxOf(1f, radiusPx * 0.42f),
                                    Shader.TileMode.CLAMP
                                )
                                AndroidRenderEffect.createChainEffect(lensEffect, softBlur)
                            } else {
                                lensEffect
                            }
                            combined.asComposeRenderEffect()
                        }.getOrElse {
                            if (radiusPx > 0f) BlurEffect(null, radiusPx, radiusPx, TileMode.Clamp) else null
                        }
                    } else if (radiusPx > 0f) {
                        BlurEffect(null, radiusPx, radiusPx, TileMode.Clamp)
                    } else {
                        null
                    }
            }
            effectLayer.renderEffect = cache.renderEffect
            effectLayer.record(intSize) {
                translate(-offset.x, -offset.y) {
                    drawLayer(sourceLayer)
                }
            }

            if (cache.pathSize != size || cache.pathDirection != layoutDirection || cache.pathShape != shape) {
                cache.pathSize = size
                cache.pathDirection = layoutDirection
                cache.pathShape = shape
                cache.path.reset()
                when (val outline = shape.createOutline(size, layoutDirection, this@drawBehind)) {
                    is Outline.Rectangle -> cache.path.addRect(outline.rect)
                    is Outline.Rounded -> cache.path.addRoundRect(outline.roundRect)
                    is Outline.Generic -> cache.path.addPath(outline.path)
                }
            }
            clipPath(cache.path) {
                drawLayer(effectLayer)
                if (tint.isSpecified) drawRect(color = tint)
            }
            if (highlight.isSpecified) {
                drawPath(cache.path, color = highlight, style = Stroke(width = 1.dp.toPx()))
            }
        }
}
