package com.shuli.reader.ui.pages

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iconkit.tabler.outline.ArrowRight
import com.iconkit.tabler.outline.Check
import com.iconkit.tabler.outline.Folder
import com.iconkit.tabler.outline.Plus
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.shuli.reader.data.BookGroup
import com.shuli.reader.data.LocalBook
import com.shuli.reader.data.DEFAULT_SHELF_LIST_BADGES
import com.shuli.reader.data.DEFAULT_SHELF_LIST_META
import com.shuli.reader.ui.components.DecodedBitmapCache
import androidx.compose.foundation.Image
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import seeyuer.miuix.component.BookCoverPalette
import seeyuer.miuix.component.BookCoverPalettes
import seeyuer.miuix.component.BookCoverTemplate
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 书籍封面统一渲染：优先异步加载自定义封面图，否则回退至程序化 [BookCoverTemplate]。 */
@Composable
internal fun BookCoverOrImage(
    book: LocalBook,
    progress: Float,
    palette: BookCoverPalette,
    modifier: Modifier = Modifier,
    showWatermark: Boolean = true,
) {
    val context = LocalContext.current
    val effectivePalette = remember(book.coverColorArgb, palette) {
        book.coverColorArgb?.let { argb ->
            val base = Color(argb)
            palette.copy(
                coverTop = base,
                coverBottom = Color(
                    red = (base.red * 0.84f).coerceIn(0f, 1f),
                    green = (base.green * 0.84f).coerceIn(0f, 1f),
                    blue = (base.blue * 0.84f).coerceIn(0f, 1f),
                ),
                backCover = Color(
                    red = (base.red * 0.58f).coerceIn(0f, 1f),
                    green = (base.green * 0.58f).coerceIn(0f, 1f),
                    blue = (base.blue * 0.58f).coerceIn(0f, 1f),
                ),
                progressFill = Color(
                    red = (base.red * 0.46f).coerceIn(0f, 1f),
                    green = (base.green * 0.46f).coerceIn(0f, 1f),
                    blue = (base.blue * 0.46f).coerceIn(0f, 1f),
                ),
                name = "自定义",
            )
        } ?: palette
    }
    val coverFileName = book.customCoverFile
    val bmp by produceState<ImageBitmap?>(initialValue = null, key1 = coverFileName) {
        value = if (coverFileName.isNullOrBlank()) null else withContext(Dispatchers.IO) {
            runCatching {
                val f = File(File(context.applicationContext.filesDir, "library/covers"), coverFileName)
                DecodedBitmapCache.load(f.absolutePath, maxEdgePx = 420)
            }.getOrNull()
        }
    }
    if (bmp != null) {
        Box(
            modifier = modifier
                .aspectRatio(3f / 4f)
                .clip(RoundedCornerShape(6.dp)),
        ) {
            Image(
                bitmap = bmp!!,
                contentDescription = book.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (progress > 0f && progress < 1f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.25f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progress.coerceIn(0f, 1f))
                            .height(3.dp)
                            .background(effectivePalette.progressFill),
                    )
                }
            }
        }
    } else {
        BookCoverTemplate(
            title = book.title,
            progress = progress,
            palette = effectivePalette,
            modifier = modifier,
            showWatermark = showWatermark,
            minBlossRadius = 0.dp,
            coverStyle = book.coverStyle,
        )
    }
}


/**
 * 2×2 合集封面卡：与单本 [BookCoverTemplate] 严格保持相同的 3:4 比例与投影视觉语言。
 */
@Composable
internal fun FolderCoverTemplate(
    members: List<LocalBook>,
    isHoverTarget: Boolean,
    modifier: Modifier = Modifier,
    showWatermark: Boolean = true,
) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val containerBg = if (isDark) Color.White.copy(alpha = 0.08f) else MiuixTheme.colorScheme.surfaceContainer
    val slotBg = if (isDark) Color.White.copy(alpha = 0.05f) else Color(0xFFF0F0F3)
    val borderColor = if (isHoverTarget) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.outline.copy(alpha = 0.25f)
    val shape = RoundedCornerShape(8.dp)
    val previewBooks = members.take(4)

    Box(
        modifier = modifier
            .aspectRatio(3f / 4f)
            .shadow(
                elevation = if (isDark) 0.dp else 4.dp,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = 0.12f),
                spotColor = Color.Black.copy(alpha = 0.09f),
            )
            .clip(shape)
            .background(containerBg)
            .border(
                width = if (isHoverTarget) 2.dp else 0.75.dp,
                color = borderColor,
                shape = shape,
            )
            .padding(6.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            for (row in 0 until 2) {
                Row(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (col in 0 until 2) {
                        val idx = row * 2 + col
                        val member = previewBooks.getOrNull(idx)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(3f / 4f),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (member != null) {
                                BookCoverTemplate(
                                    title = member.title,
                                    progress = 0f,
                                    palette = BookCoverPalettes.forTitle(member.title),
                                    modifier = Modifier.fillMaxSize(),
                                    showWatermark = showWatermark,
                                    minBlossRadius = 0.dp,
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(slotBg),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AddBookPlaceholderCell(
    label: String,
    onClick: () -> Unit,
) {
    val borderColor = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.26f)
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .clip(RoundedCornerShape(8.dp))
                .drawWithCache {
                    val stroke = Stroke(
                        width = 1.2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f),
                    )
                    val corner = CornerRadius(8.dp.toPx(), 8.dp.toPx())
                    onDrawBehind {
                        drawRoundRect(
                            color = borderColor,
                            cornerRadius = corner,
                            style = stroke,
                        )
                    }
                }
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = TablerOutlineIcons.Plus,
                    contentDescription = label,
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = label,
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

