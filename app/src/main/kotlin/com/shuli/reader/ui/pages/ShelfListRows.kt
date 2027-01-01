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

@Composable
internal fun BookListRow(
    book: LocalBook,
    groupNameHint: String?,
    multiSelectMode: Boolean,
    isSelected: Boolean,
    compact: Boolean = false,
    metaFields: Set<String> = DEFAULT_SHELF_LIST_META,
    badges: Set<String> = DEFAULT_SHELF_LIST_BADGES,
    showCover: Boolean = true,
    pendingSync: Boolean = false,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val palette = remember(book.title) { BookCoverPalettes.forTitle(book.title) }
    val barColor = if (isDark) palette.coverTop else palette.progressFill
    val trackColor = if (isDark) Color(0xFF333333) else Color(0xFFE8E8E8)
    val finishedGreen = if (isDark) FinishedGreenDark else FinishedGreenLight
    val showProgress = "progress" in badges
    val showRevision = "revised" in badges
    val showPin = "pin" in badges
    val showSync = "pendingSync" in badges && pendingSync
    val isReading = book.progress > 0f && book.progress < 1f
    val isDone = book.progress >= 1f
    val pct = Math.round(book.progress * 100)
    val metaText = buildString {
        fun part(value: String) {
            if (value.isBlank()) return
            if (isNotEmpty()) append(" · ")
            append(value)
        }
        if ("author" in metaFields) part(book.author)
        if ("tag" in metaFields && book.tags.isNotEmpty()) part(book.tags.take(2).joinToString(" · "))
        if ("chapters" in metaFields) part("${book.chapterCount} 章")
        if ("size" in metaFields) part(book.byteSize.formatSize())
        if ("encoding" in metaFields) part(book.charset)
        if ("lastRead" in metaFields) part(formatLastReadLabel(book.lastReadAt))
        if (groupNameHint != null) part(groupNameHint)
    }

    if (compact) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onOpen, onLongClick = onLongPress)
                .padding(start = if (showCover) 15.dp else 16.dp, end = 15.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showCover) {
                BookCoverOrImage(
                    book = book,
                    progress = 0f,
                    palette = palette,
                    modifier = Modifier.width(30.dp),
                    showWatermark = false,
                )
                Spacer(modifier = Modifier.width(11.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (showPin && book.isPinned) MiniBadge(text = "置顶")
                    Text(
                        text = book.title,
                        style = MiuixTheme.textStyles.body2.copy(fontSize = 13.5.sp),
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (book.isIndexing) MiniBadge(text = "建库中")
                    if (showRevision && book.editCount > 0) MiniBadge(text = "修 ${book.editCount}")
                    if (showSync) MiniBadge(text = "待写回")
                }
                if (metaText.isNotEmpty()) {
                    Text(
                        text = metaText,
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (showProgress) {
                Spacer(modifier = Modifier.width(8.dp))
                val label = when {
                    isDone -> "已读完"
                    isReading -> "$pct%"
                    else -> ""
                }
                if (label.isNotEmpty()) {
                    Text(
                        text = label,
                        style = MiuixTheme.textStyles.footnote2.copy(
                            fontSize = 11.5.sp,
                            fontFeatureSettings = "tnum",
                        ),
                        fontWeight = FontWeight.SemiBold,
                        color = if (isDone) finishedGreen else barColor,
                        maxLines = 1,
                    )
                }
            }
            if (multiSelectMode) {
                Spacer(modifier = Modifier.width(8.dp))
                SelectionCircle(selected = isSelected)
            }
        }
        return
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onOpen, onLongClick = onLongPress)
            .padding(start = if (showCover) 15.dp else 16.dp, end = 15.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showCover) {
            Box(
                modifier = Modifier.shadow(
                    elevation = if (isDark) 0.dp else 3.dp,
                    shape = RoundedCornerShape(6.dp),
                    ambientColor = Color.Black.copy(alpha = 0.14f),
                    spotColor = Color.Black.copy(alpha = 0.10f),
                ),
            ) {
                BookCoverOrImage(
                    book = book,
                    progress = 0f,
                    palette = palette,
                    modifier = Modifier.width(44.dp),
                    showWatermark = false,
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (showPin && book.isPinned) MiniBadge(text = "置顶")
                    Text(
                        text = book.title,
                        style = MiuixTheme.textStyles.body2.copy(fontSize = 14.5.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (book.isIndexing) MiniBadge(text = "建库中")
                }
                if (showProgress && isDone) {
                    Text(
                        text = "已读完",
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.5.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = finishedGreen,
                        maxLines = 1,
                    )
                } else if (showProgress && isReading) {
                    Text(
                        text = "$pct%",
                        style = MiuixTheme.textStyles.footnote2.copy(
                            fontSize = 11.5.sp,
                            fontFeatureSettings = "tnum",
                        ),
                        fontWeight = FontWeight.SemiBold,
                        color = barColor,
                        maxLines = 1,
                    )
                }
            }
            val hasMetaRow = metaText.isNotEmpty() || (showRevision && book.editCount > 0) || showSync
            if (hasMetaRow) {
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (metaText.isNotEmpty()) {
                        Text(
                            text = metaText,
                            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.5.sp),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (showRevision && book.editCount > 0) MiniBadge(text = "修 ${book.editCount}")
                    if (showSync) MiniBadge(text = "待写回")
                }
            }
            if (showProgress && isReading) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(3.5.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(trackColor),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(book.progress.coerceIn(0.02f, 1f))
                                .height(3.5.dp)
                                .clip(RoundedCornerShape(99.dp))
                                .background(barColor),
                        )
                    }
                    Text(
                        text = "$pct%",
                        style = MiuixTheme.textStyles.footnote2.copy(
                            fontSize = 11.5.sp,
                            lineHeight = 11.5.sp,
                            fontFeatureSettings = "tnum",
                        ),
                        fontWeight = FontWeight.SemiBold,
                        color = barColor,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        modifier = Modifier.widthIn(min = 30.dp),
                    )
                }
            }
        }
        if (multiSelectMode) {
            Spacer(modifier = Modifier.width(10.dp))
            SelectionCircle(selected = isSelected)
        }
    }
}

@Composable
internal fun GroupListRow(
    group: BookGroup,
    members: List<LocalBook>,
    compact: Boolean = false,
    showCover: Boolean = true,
    isVirtual: Boolean = false,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val hasReading = members.any { it.progress > 0f && it.progress < 1f }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onOpen, onLongClick = onLongPress)
            .padding(
                start = if (showCover) 15.dp else 16.dp,
                end = 15.dp,
                top = if (compact) 9.dp else 12.dp,
                bottom = if (compact) 9.dp else 12.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showCover) {
            FolderCoverTemplate(
                members = members,
                isHoverTarget = false,
                modifier = Modifier.width(if (compact) 30.dp else 44.dp),
                showWatermark = false,
            )
        } else {
            Icon(
                imageVector = TablerOutlineIcons.Folder,
                contentDescription = null,
                tint = MiuixTheme.colorScheme.primary,
                modifier = Modifier.size(17.dp),
            )
        }
        if (showCover) Spacer(modifier = Modifier.width(if (compact) 11.dp else 12.dp)) else Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (group.isPinned && !isVirtual) {
                    PinDot(isDark = isDark)
                }
                Text(
                    text = group.name,
                    style = if (compact) {
                        MiuixTheme.textStyles.body2.copy(fontSize = 13.5.sp)
                    } else {
                        MiuixTheme.textStyles.body2.copy(fontSize = 14.5.sp)
                    },
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isVirtual) MiniBadge(text = "智能")
            }
            Spacer(modifier = Modifier.height(if (compact) 1.dp else 3.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = "${members.size} 本",
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = if (compact) 11.sp else 11.5.sp),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                )
                Text(
                    text = if (isVirtual) "· 虚拟聚合分组" else "· 手动书籍分组",
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = if (compact) 11.sp else 11.5.sp),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                )
                if (hasReading) {
                    Text(
                        text = "· 在读",
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = if (compact) 11.sp else 11.5.sp),
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
            }
        }
        if (!isVirtual) {
            Spacer(modifier = Modifier.width(10.dp))
            Icon(
                imageVector = TablerOutlineIcons.ArrowRight,
                contentDescription = "打开分组",
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.72f),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
@Composable
internal fun PinDot(isDark: Boolean) {
    Box(
        modifier = Modifier
            .size(5.dp)
            .clip(CircleShape)
            .background(if (isDark) Color(0xFFC7C7C7) else Color(0xFF525252)),
    )
}

@Composable
internal fun DropBadge(
    label: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(MiuixTheme.colorScheme.primary)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
        )
    }
}

@Composable
internal fun SelectionCircle(
    selected: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(
                if (selected) MiuixTheme.colorScheme.primary else Color.Black.copy(alpha = 0.28f),
            )
            .border(
                width = 1.5.dp,
                color = Color.White,
                shape = CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                imageVector = TablerOutlineIcons.Check,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(13.dp),
            )
        }
    }
}

@Composable
internal fun MiniBadge(text: String) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (isDark) Color(0xFF333333) else Color(0xFFEEEEEE))
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote2.copy(
                fontSize = 10.5.sp,
                lineHeight = 13.sp,
            ),
            fontWeight = FontWeight.SemiBold,
            color = if (isDark) Color(0xFFA3A3A3) else Color(0xFF525252),
            maxLines = 1,
        )
    }
}

