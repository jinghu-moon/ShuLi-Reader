package com.shuli.reader.ui.reader

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import androidx.compose.ui.graphics.RenderEffect as ComposeRenderEffect

/**
 * Android 13+（API 33+）实时 GPU AGSL 几何反射仿真翻页着色器（对齐 Apple Books / 微信读书仿真质感）。
 *
 * - 真正按二维镜像反射 `src = coord - 2d·n` 计算翻起纸背区域：
 *   只要 `src` 落在 `[0, W] × [0, H]` 内即属于被折回的纸页背面，天然形成
 *   **上窄下宽（或点右上时上宽下窄）的梯形纸页翻折面**与真实的斜切底边/右边缘；
 * - 纸背透字为 100% 几何精确的镜像反字（无拉伸挤压），透明度克制柔和；
 * - 折缝右侧为宽而柔和的落地投影露出下一页；翻起纸面外缘在左侧正文上投下轻柔边缘影；
 * - `p → 1.0` 时折缝完全扫过最远角，无闪烁。
 */
internal object PaperCurlSupport {

    private const val TAG = "PaperCurl"

    val isSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    private const val CURL_AGSL = """
        uniform shader content;
        uniform float2 resolution;
        uniform float2 foldOrigin;
        uniform float2 foldNormal;
        uniform float shadowWidth;
        uniform float flapEdgeShadowW;
        uniform float maxShadowAlpha;
        uniform float4 paperBackColor;
        uniform float isDark;

        half4 main(float2 coord) {
            float w = max(resolution.x, 1.0);
            float h = max(resolution.y, 1.0);

            // 有向法线距离：d > 0 位于已被翻开的右侧（透明露出下一页），d < 0 位于左侧
            float d = dot(coord - foldOrigin, foldNormal);

            // 1) 折缝右侧：透明区域露出下一页 + 宽柔落地投影（premultiplied alpha）
            if (d > 0.0) {
                if (d >= shadowWidth) {
                    return half4(0.0);
                }
                float t = 1.0 - clamp(d / max(shadowWidth, 1.0), 0.0, 1.0);
                float softShadow = t * t * t * maxShadowAlpha;
                float edgeLine = exp(-d / 5.0) * (maxShadowAlpha * 0.55);
                float a = clamp(softShadow + edgeLine, 0.0, 0.62);
                return half4(0.0, 0.0, 0.0, half(a));
            }

            // 2) 计算 coord 关于折缝的精确镜像反射源点 src（原页中 d > 0 被折过来的部分）
            float2 src = coord - (2.0 * d) * foldNormal;

            // 判断镜像点是否落在原纸页边界 [0, w] × [0, h] 内（留 1.5px 抗锯齿羽化）
            float insideX = min(src.x, w - src.x);
            float insideY = min(src.y, h - src.y);
            float distInside = min(insideX, insideY);

            // 3) 翻起的纸页背面区域（上窄下宽的真实几何折面）
            if (distInside >= 0.0) {
                float2 clampedSrc = float2(clamp(src.x, 0.0, w - 1.0), clamp(src.y, 0.0, h - 1.0));
                half4 mirrored = content.eval(clampedSrc);

                // 哑光纸背底色 + 精确镜像透字（如薄纸背透出的反字）
                half3 backBase = half3(paperBackColor.rgb);
                half inkGhost = half(isDark > 0.5 ? 0.30 : 0.27);
                half3 paper = mix(backBase, mirrored.rgb, inkGhost);

                // 贴近右侧折脊处自然渐暗、向左翻开处明亮柔和，营造真实薄纸弯折受光
                float foldDist = abs(d);
                float spineShade = exp(-foldDist / max(w * 0.095, 42.0)) * (isDark > 0.5 ? 0.26 : 0.16);
                float rimShadow = exp(-foldDist / 3.5) * (isDark > 0.5 ? 0.18 : 0.12);
                // 纸面中段微弱的漫反光过渡（绝非刺眼塑料高光管）
                float broadLift = exp(-pow((foldDist - w * 0.11) / max(w * 0.10, 48.0), 2.0)) * (isDark > 0.5 ? 0.06 : 0.045);

                half3 shaded = paper * half(1.0 - spineShade - rimShadow) + half3(half(broadLift));

                // 切边极细抗锯齿过渡到左侧正文，避免硬锯齿
                if (distInside < 1.5) {
                    half4 front = content.eval(coord);
                    float blend = clamp(distInside / 1.5, 0.0, 1.0);
                    return half4(mix(front.rgb, clamp(shaded, half3(0.0), half3(1.0)), half(blend)), half(1.0));
                }
                return half4(clamp(shaded, half3(0.0), half3(1.0)), half(1.0));
            }

            // 4) 左侧未翻开正文：靠近翻起纸背切边处叠加极轻柔的悬浮阴影
            half4 front = content.eval(coord);
            float outDist = -distInside;
            if (outDist < flapEdgeShadowW) {
                float s = 1.0 - clamp(outDist / max(flapEdgeShadowW, 1.0), 0.0, 1.0);
                float flapShadow = s * s * (isDark > 0.5 ? 0.22 : 0.085);
                return half4(front.rgb * half(1.0 - flapShadow), front.a);
            }
            return front;
        }
    """

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    class ShaderHolder {
        private val shader: RuntimeShader? = try {
            RuntimeShader(CURL_AGSL)
        } catch (t: Throwable) {
            Log.e(TAG, "AGSL RuntimeShader compile failed", t)
            null
        }

        fun buildEffect(
            widthPx: Float,
            heightPx: Float,
            progress: Float,
            touchYFraction: Float,
            paperColor: Color,
            isDark: Boolean,
        ): ComposeRenderEffect? {
            val s = shader ?: return null
            if (widthPx <= 1f || heightPx <= 1f) return null
            val p = progress.coerceIn(0f, 1f)
            if (p <= 0.0005f) return null

            val ty = touchYFraction.coerceIn(0.08f, 0.92f)
            val centeredY = (ty - 0.5f) * 2f // -1 (top) .. +1 (bottom)
            // 约 16° 自然书角倾角：点右下角 → 上窄下宽；点右上角 → 上宽下窄；翻向书脊逐渐回正
            val maxTiltRad = (17.0 * PI / 180.0).toFloat()
            val tiltRad = centeredY * maxTiltRad * (1f - p * 0.55f)
            val nx = cos(tiltRad)
            val ny = sin(tiltRad)

            val p00 = 0f
            val p10 = widthPx * nx
            val p01 = heightPx * ny
            val p11 = widthPx * nx + heightPx * ny
            val minProj = min(min(p00, p10), min(p01, p11))
            val maxProj = max(max(p00, p10), max(p01, p11))

            // 折缝从画面最右角外扫至最左角外，保证 p=1 时整页透明无残留闪烁
            val startD = maxProj + 2f
            val endD = minProj - 8f
            val targetD = startD + (endD - startD) * p
            val originX = targetD * nx
            val originY = targetD * ny

            val shadowWidth = (widthPx * 0.16f).coerceIn(48f, 180f)
            val flapEdgeShadowW = (widthPx * 0.045f).coerceIn(14f, 44f)
            val maxShadowAlpha = if (isDark) 0.44f else 0.18f

            // 纸背色比正面略洁白清透（对齐参考图的真实纸张背面观感）
            val backTint = if (isDark) {
                Color(
                    red = (paperColor.red + 0.055f).coerceAtMost(1f),
                    green = (paperColor.green + 0.055f).coerceAtMost(1f),
                    blue = (paperColor.blue + 0.055f).coerceAtMost(1f),
                )
            } else {
                Color(
                    red = (paperColor.red * 0.992f).coerceIn(0f, 1f),
                    green = (paperColor.green * 0.990f).coerceIn(0f, 1f),
                    blue = (paperColor.blue * 0.985f).coerceIn(0f, 1f),
                )
            }

            s.setFloatUniform("resolution", widthPx, heightPx)
            s.setFloatUniform("foldOrigin", originX, originY)
            s.setFloatUniform("foldNormal", nx, ny)
            s.setFloatUniform("shadowWidth", shadowWidth)
            s.setFloatUniform("flapEdgeShadowW", flapEdgeShadowW)
            s.setFloatUniform("maxShadowAlpha", maxShadowAlpha)
            s.setFloatUniform("paperBackColor", backTint.red, backTint.green, backTint.blue, 1f)
            s.setFloatUniform("isDark", if (isDark) 1f else 0f)
            return RenderEffect.createRuntimeShaderEffect(s, "content").asComposeRenderEffect()
        }
    }
}
