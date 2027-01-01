package com.shuli.reader.ui.reader

import android.content.Context
import android.os.BatteryManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.iconkit.tabler.outline.ArrowLeft
import com.iconkit.tabler.outline.Bookmark
import com.iconkit.tabler.outline.Edit
import com.iconkit.tabler.outline.ListDetails
import com.iconkit.tabler.outline.Settings
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.shuli.reader.data.ReaderBackground
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ReaderPalette(
    val background: Color,
    val content: Color,
    val secondary: Color,
    val isDark: Boolean,
    val control: Color = if (isDark) Color.White.copy(alpha = 0.09f) else Color.Black.copy(alpha = 0.055f),
    val line: Color = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.10f),
    val thumb: Color = if (isDark) Color(0xFF454545) else Color(0xFFFFFFFF),
)

@Composable
fun readerPalette(
    background: ReaderBackground,
    customBackgroundArgb: Int? = null,
): ReaderPalette {
    if (customBackgroundArgb != null) {
        val bg = Color(customBackgroundArgb)
        val dark = bg.luminance() < 0.5f
        return ReaderPalette(
            background = bg,
            content = if (dark) Color(0xFFD8DAE0) else Color(0xFF1F2329),
            secondary = if (dark) Color(0xFF969AA3) else Color(0xFF646A73),
            isDark = dark,
        )
    }
    return if (background == ReaderBackground.Default) {
        val surface = MiuixTheme.colorScheme.surface
        val dark = surface.luminance() < 0.5f
        ReaderPalette(
            background = surface,
            content = MiuixTheme.colorScheme.onSurface,
            secondary = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            isDark = dark,
            control = MiuixTheme.colorScheme.surfaceContainerHigh,
            line = MiuixTheme.colorScheme.dividerLine,
            thumb = if (dark) Color(0xFF454545) else Color.White,
        )
    } else {
        ReaderPalette(
            background = Color(background.paperArgb),
            content = Color(background.inkArgb),
            secondary = Color(background.chromeArgb),
            isDark = background.isDark,
            control = Color(background.controlArgb),
            line = Color(background.lineArgb),
            thumb = if (background.isDark) Color(0xFF454545) else Color.White,
        )
    }
}

class ReaderNavigator {
    var forward: () -> Unit = {}
    var backward: () -> Unit = {}
    /** 触发本次翻页的纵向位置（0=顶部，0.5=中部，1=底部），供仿真模式动态斜卷起角使用。 */
    var nextTurnTouchY: Float = 0.72f
    var jumpToChapter: (Int) -> Unit = {}
    var jumpToChapterOffset: (chapterIndex: Int, charOffset: Int) -> Unit = { _, _ -> }
    var jumpToChapterPage: (chapterIndex: Int, pageInChapter: Int) -> Unit = { _, _ -> }
}

@Composable
internal fun BoxScope.ReaderTopBar(
    visible: Boolean,
    showToc: Boolean,
    immersive: Boolean,
    bookTitle: String,
    subtitle: String,
    hasLoadedFile: Boolean,
    isBookmarked: Boolean,
    palette: ReaderPalette,
    chromeBarColor: Color,
    barDividerColor: Color,
    onBackClick: () -> Unit,
    onToggleBookmark: () -> Unit,
    onOpenFullEditor: () -> Unit,
    onToggleToc: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)) + slideInVertically { -it },
        exit = fadeOut(tween(150)) + slideOutVertically { -it },
        modifier = Modifier.align(Alignment.TopCenter),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(chromeBarColor)
                .statusBarsPadding()
                .padding(top = if (immersive) 14.dp else 0.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBackClick) {
                    Icon(TablerOutlineIcons.ArrowLeft, contentDescription = "返回", tint = palette.content)
                }
                Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
                    Text(
                        text = if (showToc) "目录" else bookTitle,
                        style = MiuixTheme.textStyles.title4,
                        color = palette.content,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MiuixTheme.textStyles.footnote2,
                        color = palette.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!showToc && hasLoadedFile) {
                    IconButton(onClick = onToggleBookmark) {
                        Icon(
                            TablerOutlineIcons.Bookmark,
                            contentDescription = "书签",
                            tint = if (isBookmarked) MiuixTheme.colorScheme.primary else palette.content,
                        )
                    }
                    IconButton(onClick = onOpenFullEditor) {
                        Icon(TablerOutlineIcons.Edit, contentDescription = "编辑本章", tint = palette.content)
                    }
                }
                IconButton(onClick = onToggleToc) {
                    Icon(TablerOutlineIcons.ListDetails, contentDescription = "目录", tint = palette.content)
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(TablerOutlineIcons.Settings, contentDescription = "阅读设置", tint = palette.content)
                }
            }
            HorizontalDivider(thickness = 1.dp, color = barDividerColor)
        }
    }
}

private val timeFormatter = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
}

private val dateFormatter = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("MM-dd", Locale.getDefault())
}

internal fun currentTimeStr(): String = timeFormatter.get()!!.format(Date())

internal fun currentDateStr(): String = dateFormatter.get()!!.format(Date())

internal fun currentBatteryStr(context: Context): String {
    val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return ""
    val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    return if (level in 0..100) "$level%" else ""
}
