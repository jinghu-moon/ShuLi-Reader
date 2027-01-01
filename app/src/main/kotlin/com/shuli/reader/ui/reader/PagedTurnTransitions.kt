package com.shuli.reader.ui.reader

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shuli.reader.data.PageMode
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs

/**
 * 分页切换转场渲染器（覆盖 / 左右平移 / 上下平移 / 卡片堆叠 / 淡入淡出 / 仿真卷曲 / 瞬切）。
 * 动画进度仅在 `graphicsLayer` 与 `draw` 阶段通过 [currentFrac] 读取，避免逐帧重组。
 */
@Composable
internal fun PagedTurnContent(
    effectiveMode: PageMode,
    cur: PageSlot,
    prevSlot: PageSlot?,
    nextSlot: PageSlot?,
    showNext: Boolean,
    showPrev: Boolean,
    currentFrac: () -> Float,
    curlTouchY: () -> Float,
    curlHolder: PaperCurlSupport.ShaderHolder?,
    paperBackground: Color,
    isDark: Boolean,
    eInkFlashAlpha: Float,
    drawSlot: @Composable (PageSlot) -> Unit,
) {
    val maxShadowAlpha = if (isDark) 0.42f else 0.16f
    val maxDimAlpha = if (isDark) 0.28f else 0.11f
    val seamColor = if (isDark) Color.White.copy(alpha = 0.09f) else Color.Black.copy(alpha = 0.06f)

    when (effectiveMode) {
        PageMode.CoverHorizontal -> when {
            showNext -> {
                nextSlot?.let { nxt ->
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val p = abs(currentFrac()).coerceIn(0f, 1f)
                                val scale = 0.97f + 0.03f * p
                                scaleX = scale
                                scaleY = scale
                                translationX = size.width * 0.06f * (1f - p)
                            },
                    ) {
                        drawSlot(nxt)
                    }
                    CoverUnderShadow(
                        xFraction = { 1f + currentFrac() },
                        alpha = { maxDimAlpha * (1f - abs(currentFrac())) },
                    )
                }
                Box(Modifier.fillMaxSize().graphicsLayer { translationX = currentFrac() * size.width }) {
                    drawSlot(cur)
                }
                EdgeShadowVertical(
                    xFraction = { 1f + currentFrac() },
                    alpha = { maxShadowAlpha * (1f - abs(currentFrac()) * 0.30f) },
                    isDark = isDark,
                )
            }
            showPrev -> {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val p = abs(currentFrac()).coerceIn(0f, 1f)
                            val scale = 1f - 0.03f * p
                            scaleX = scale
                            scaleY = scale
                            translationX = size.width * 0.06f * p
                        },
                ) {
                    drawSlot(cur)
                }
                CoverUnderShadow(
                    xFraction = currentFrac,
                    alpha = { maxDimAlpha * abs(currentFrac()) },
                )
                prevSlot?.let { prv ->
                    Box(Modifier.fillMaxSize().graphicsLayer { translationX = (currentFrac() - 1f) * size.width }) {
                        drawSlot(prv)
                    }
                    EdgeShadowVertical(
                        xFraction = currentFrac,
                        alpha = { maxShadowAlpha * (1f - (1f - abs(currentFrac())) * 0.25f) },
                        isDark = isDark,
                    )
                }
            }
            else -> drawSlot(cur)
        }

        PageMode.SlideHorizontal -> {
            Box(Modifier.fillMaxSize().graphicsLayer { translationX = currentFrac() * size.width }) {
                drawSlot(cur)
            }
            if (showNext) {
                nextSlot?.let { nxt ->
                    Box(Modifier.fillMaxSize().graphicsLayer { translationX = (1f + currentFrac()) * size.width }) {
                        drawSlot(nxt)
                    }
                    SeamLineVertical({ 1f + currentFrac() }, seamColor)
                }
            } else if (showPrev) {
                prevSlot?.let { prv ->
                    Box(Modifier.fillMaxSize().graphicsLayer { translationX = (currentFrac() - 1f) * size.width }) {
                        drawSlot(prv)
                    }
                    SeamLineVertical(currentFrac, seamColor)
                }
            }
        }

        PageMode.SlideVertical -> {
            Box(Modifier.fillMaxSize().graphicsLayer { translationY = currentFrac() * size.height }) {
                drawSlot(cur)
            }
            if (showNext) {
                nextSlot?.let { nxt ->
                    Box(Modifier.fillMaxSize().graphicsLayer { translationY = (1f + currentFrac()) * size.height }) {
                        drawSlot(nxt)
                    }
                    SeamLineHorizontal({ 1f + currentFrac() }, seamColor)
                }
            } else if (showPrev) {
                prevSlot?.let { prv ->
                    Box(Modifier.fillMaxSize().graphicsLayer { translationY = (currentFrac() - 1f) * size.height }) {
                        drawSlot(prv)
                    }
                    SeamLineHorizontal(currentFrac, seamColor)
                }
            }
        }

        PageMode.StackCard -> {
            val cardShape = RoundedCornerShape(14.dp)
            when {
                showNext -> {
                    nextSlot?.let { nxt ->
                        Box(Modifier.fillMaxSize()) { drawSlot(nxt) }
                    }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val p = abs(currentFrac()).coerceIn(0f, 1f)
                                val scale = 1f - 0.045f * p
                                translationX = currentFrac() * size.width
                                scaleX = scale
                                scaleY = scale
                                shadowElevation = 24f * (1f - p * 0.4f)
                                shape = cardShape
                                clip = true
                            },
                    ) {
                        drawSlot(cur)
                        Box(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = maxDimAlpha * 0.65f * abs(currentFrac()) }
                                .background(Color.Black),
                        )
                    }
                }
                showPrev -> {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val p = abs(currentFrac()).coerceIn(0f, 1f)
                                val scale = 0.955f + 0.045f * (1f - p)
                                scaleX = scale
                                scaleY = scale
                            },
                    ) {
                        drawSlot(cur)
                        Box(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = maxDimAlpha * 0.65f * abs(currentFrac()) }
                                .background(Color.Black),
                        )
                    }
                    prevSlot?.let { prv ->
                        Box(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val p = abs(currentFrac()).coerceIn(0f, 1f)
                                    translationX = (currentFrac() - 1f) * size.width
                                    shadowElevation = 24f * (0.6f + 0.4f * p)
                                    shape = cardShape
                                    clip = true
                                },
                        ) {
                            drawSlot(prv)
                        }
                    }
                }
                else -> drawSlot(cur)
            }
        }

        PageMode.Crossfade -> when {
            showNext -> {
                nextSlot?.let { nxt ->
                    Box(Modifier.fillMaxSize().graphicsLayer { alpha = abs(currentFrac()).coerceIn(0f, 1f) }) {
                        drawSlot(nxt)
                    }
                }
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = (1f - abs(currentFrac())).coerceIn(0f, 1f) }) {
                    drawSlot(cur)
                }
            }
            showPrev -> {
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = (1f - abs(currentFrac())).coerceIn(0f, 1f) }) {
                    drawSlot(cur)
                }
                prevSlot?.let { prv ->
                    Box(Modifier.fillMaxSize().graphicsLayer { alpha = abs(currentFrac()).coerceIn(0f, 1f) }) {
                        drawSlot(prv)
                    }
                }
            }
            else -> drawSlot(cur)
        }

        PageMode.PaperCurl -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && curlHolder != null) {
                when {
                    showNext -> {
                        nextSlot?.let { nxt -> Box(Modifier.fillMaxSize()) { drawSlot(nxt) } }
                        Box(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val p = abs(currentFrac()).coerceIn(0f, 1f)
                                    // p 接近 1 时直接透明，避免最后一帧切换 slot 时旧页闪回
                                    if (p >= 0.996f) {
                                        alpha = 0f
                                        renderEffect = null
                                    } else {
                                        alpha = 1f
                                        renderEffect = curlHolder.buildEffect(
                                            widthPx = size.width,
                                            heightPx = size.height,
                                            progress = p,
                                            touchYFraction = curlTouchY(),
                                            paperColor = paperBackground,
                                            isDark = isDark,
                                        )
                                    }
                                },
                        ) {
                            drawSlot(cur)
                        }
                    }
                    showPrev -> {
                        Box(Modifier.fillMaxSize()) { drawSlot(cur) }
                        prevSlot?.let { prv ->
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        val p = (1f - abs(currentFrac())).coerceIn(0f, 1f)
                                        if (p >= 0.996f) {
                                            alpha = 0f
                                            renderEffect = null
                                        } else {
                                            alpha = 1f
                                            renderEffect = curlHolder.buildEffect(
                                                widthPx = size.width,
                                                heightPx = size.height,
                                                progress = p,
                                                touchYFraction = curlTouchY(),
                                                paperColor = paperBackground,
                                                isDark = isDark,
                                            )
                                        }
                                    },
                            ) {
                                drawSlot(prv)
                            }
                        }
                    }
                    else -> drawSlot(cur)
                }
            } else {
                drawSlot(cur)
            }
        }

        PageMode.Instant -> {
            drawSlot(cur)
            if (eInkFlashAlpha > 0f) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background((if (isDark) Color.White else Color.Black).copy(alpha = eInkFlashAlpha)),
                )
            }
        }

        PageMode.ScrollVertical -> Unit
    }
}

/** 跨章过渡轻提示胶囊。 */
@Composable
internal fun BoxScope.ChapterTransitionBanner(
    text: String?,
    isDark: Boolean,
) {
    AnimatedVisibility(
        visible = text != null,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(320)),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(bottom = 44.dp, start = 24.dp, end = 24.dp),
    ) {
        Box(
            modifier = Modifier
                .shadow(4.dp, RoundedCornerShape(50))
                .clip(RoundedCornerShape(50))
                .background(if (isDark) Color(0xCC2C2C2E) else Color(0xCC1E1E22))
                .padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            Text(
                text = text.orEmpty(),
                style = MiuixTheme.textStyles.footnote2,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
