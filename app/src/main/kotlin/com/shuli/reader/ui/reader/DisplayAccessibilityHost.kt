package com.shuli.reader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shuli.reader.data.PaperTexture
import com.shuli.reader.data.ReaderBackground
import top.yukonga.miuix.kmp.basic.TextButton

/** State for V04 interactive display/reflow evidence host. */
class DisplayEnvironmentHostState(
    val bookId: String = "v04-book",
    initialAppearance: DisplayAppearance = DisplayAppearance(),
    initialGeometry: DisplayGeometry = DisplayGeometry(widthPx = 1080, heightPx = 2200, density = 2.75f),
) {
    val presets = DisplayPresetStore(initialAppearance)
    val session = DisplayReflowSession(initialAppearance, initialGeometry)
    var appearance by mutableStateOf(initialAppearance)
        private set
    var geometry by mutableStateOf(initialGeometry)
        private set
    var counts by mutableStateOf(DisplayReflowCounts())
        private set
    var systemApplied by mutableStateOf(false)
        private set
    var systemRestored by mutableStateOf(false)
        private set
    var lastAction by mutableStateOf("initial")
        private set

    fun update(nextAppearance: DisplayAppearance = appearance, nextGeometry: DisplayGeometry = geometry, action: String) {
        val delta = session.update(nextAppearance, nextGeometry)
        appearance = nextAppearance
        geometry = nextGeometry
        counts = session.counts
        lastAction = "$action:body=${delta.bodyReflowed},title=${delta.titleReflowed},repag=${delta.repaginated},redraw=${delta.redrawn}"
    }

    fun effectiveAppearance(): DisplayAppearance = presets.effectiveFor(bookId)

    fun markSystemApplied(applied: Boolean) {
        systemApplied = applied
        if (applied) systemRestored = false else systemRestored = true
        lastAction = if (applied) "systemApplied" else "systemRestored"
    }
}

/**
 * V04 independent Compose host using Miuix buttons: each control performs one named appearance/
 * geometry change through [DisplayReflowCounts]. Text, background and paper label are drawn from
 * the effective appearance; system attributes are owned by [DisplaySystemController].
 */
@Composable
fun DisplayEnvironmentHost(
    state: DisplayEnvironmentHostState,
    systemController: DisplaySystemController,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val app = state.appearance
    DisposableEffect(state) {
        onDispose { systemController.restore() }
    }
    Column(
        modifier
            .fillMaxSize()
            .background(Color(app.theme.paperArgb))
            .safeDrawingPadding()
            .padding(12.dp),
    ) {
        BasicText(
            text = "V04 DISPLAY HOST",
            style = TextStyle(fontSize = 16.sp, color = Color(app.theme.inkArgb)),
            modifier = Modifier.testTag("display-title"),
        )
        BasicText(
            text = "V04 body=${state.counts.bodyReflows} title=${state.counts.titleReflows} " +
                "repag=${state.counts.repaginations} redraw=${state.counts.redraws} " +
                "width=${state.geometry.contentWidthPx} left=${state.geometry.contentLeftPx} " +
                "theme=${app.theme.name} texture=${app.paperTexture.name} " +
                "titleSize=${app.titleFontSizeSp} scale=${state.geometry.fontScale} " +
                "bright=${app.brightness ?: "auto"} keepOn=${app.keepScreenOn} bars=${app.systemBarsVisible} " +
                "systemApplied=${state.systemApplied} systemRestored=${state.systemRestored} last=${state.lastAction}",
            style = TextStyle(fontSize = 11.sp, color = Color(app.theme.inkArgb)),
            modifier = Modifier.testTag("display-status"),
        )
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .background(Color(app.theme.controlArgb))
                .padding(8.dp),
        ) {
            BasicText(
                text = "正文样本：昼夜、纸纹与色彩只触发重绘；标题独立；宽度与字体改变才重排。",
                style = TextStyle(fontSize = 18.sp, color = Color(app.theme.inkArgb)),
                modifier = Modifier.testTag("display-body"),
            )
        }
        Row(Modifier.fillMaxWidth()) {
            HostButton("切换日夜", "display-toggle-night") {
                val nextTheme = if (state.appearance.theme.isDark) ReaderBackground.PaperWhite else ReaderBackground.Night
                state.update(nextAppearance = state.appearance.copy(theme = nextTheme, autoDayNight = true), action = "dayNight")
            }
            HostButton("切换纸纹", "display-toggle-texture") {
                val next = if (state.appearance.paperTexture == PaperTexture.None) PaperTexture.Image else PaperTexture.Xuan
                state.update(
                    nextAppearance = state.appearance.copy(
                        paperTexture = next,
                        paperImagePath = if (next == PaperTexture.Image) "/tmp/v04-paper.png" else state.appearance.paperImagePath,
                    ),
                    action = "texture",
                )
            }
            HostButton("仅改标题", "display-toggle-title") {
                state.update(nextAppearance = state.appearance.copy(titleFontSizeSp = state.appearance.titleFontSizeSp + 4f), action = "title")
            }
        }
        Row(Modifier.fillMaxWidth()) {
            HostButton("改宽度", "display-toggle-width") {
                state.update(nextGeometry = state.geometry.copy(widthPx = state.geometry.widthPx - 160), action = "width")
            }
            HostButton("仅改高度", "display-toggle-height") {
                state.update(nextGeometry = state.geometry.copy(heightPx = state.geometry.heightPx - 180), action = "height")
            }
            HostButton("放大字体", "display-toggle-fontscale") {
                state.update(nextGeometry = state.geometry.copy(fontScale = 1.3f), action = "fontScale")
            }
        }
        Row(Modifier.fillMaxWidth()) {
            HostButton("应用系统属性", "display-apply-system") {
                val effective = state.appearance.copy(
                    brightness = 0.4f,
                    keepScreenOn = true,
                    systemBarsVisible = false,
                )
                state.update(nextAppearance = effective, action = "brightnessKeepOn")
                systemController.apply(effective)
                state.markSystemApplied(true)
            }
            HostButton("恢复系统属性", "display-restore-system") {
                systemController.restore()
                state.markSystemApplied(false)
            }
        }
        BasicText(
            text = "大屏单栏限宽与刘海/手势安全区由同一几何模型约束；密度=${density.density}",
            style = TextStyle(fontSize = 12.sp, color = Color(app.theme.inkArgb)),
            modifier = Modifier.testTag("display-note"),
        )
    }
}

@Composable
private fun HostButton(text: String, tag: String, onClick: () -> Unit) {
    TextButton(
        text = text,
        onClick = onClick,
        modifier = Modifier.testTag(tag).sizeIn(minWidth = 48.dp, minHeight = 48.dp),
    )
}

/** State for the V05 accessible reader semantics host. */
class AccessibleReaderHostState(
    initialDark: Boolean = false,
    initialFontScale: Float = 1f,
    initialPrefs: AccessibilityPreferences = AccessibilityPreferences(),
) {
    var dark by mutableStateOf(initialDark)
    var fontScale by mutableStateOf(initialFontScale)
    var prefs by mutableStateOf(initialPrefs)
    var page by mutableIntStateOf(0)
}

/**
 * V05 independent Compose host: only the current visible page/rows are composed and carry
 * semantics; prefetch/offscreen rows are never composed (so they cannot be focused or
 * announced). Actions are >=48dp and live inside the safeDrawing inset area.
 */
@Composable
fun AccessibleReaderHost(
    state: AccessibleReaderHostState,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val theme = if (state.dark) ReaderBackground.Night else ReaderBackground.PaperWhite
    val insets = WindowInsets.safeDrawing
    val padding = insets.asPaddingValues()
    val safeLeft = with(density) { padding.calculateLeftPadding(layoutDirection).toPx() }.toInt()
    val safeTop = with(density) { padding.calculateTopPadding().toPx() }.toInt()
    val safeRight = with(density) { padding.calculateRightPadding(layoutDirection).toPx() }.toInt()
    val safeBottom = with(density) { padding.calculateBottomPadding().toPx() }.toInt()
    val pageText = if (state.page == 0) {
        listOf(
            SemanticSourceRow("visible-heading", "第一章 江桥灯火", 0, 8, true, isHeading = true),
            SemanticSourceRow("visible-body-1", "江面起雾，归舟未还。", 9, 19, true),
            SemanticSourceRow("prefetch-next-page", "预取下一页正文，不应被朗读。", 100, 114, false),
        )
    } else {
        listOf(
            SemanticSourceRow("visible-body-2", "第二页可见正文：山桥在身后远去。", 200, 216, true),
            SemanticSourceRow("prefetch-prev-page", "预取上一页正文，不应被朗读。", 20, 34, false),
        )
    }
    val nodes = ReaderAccessibility.visibleNodes(pageText)
    val hidden = ReaderAccessibility.hiddenRows(pageText)
    val bodyContrast = ReaderAccessibility.bodyContrastFor(theme)
    val minTouchPx = ReaderAccessibility.minimumTouchTargetPx(density.density, state.fontScale)
    val viewportW = with(density) { 360.dp.toPx() }.toInt()
    val viewportH = with(density) { 640.dp.toPx() }.toInt()
    val safeAction = ReaderAccessibility.safeActionBounds(
        viewportW, viewportH,
        DisplayInsets(safeLeft, safeTop, safeRight, safeBottom),
        density.density,
    )
    Box(
        modifier
            .fillMaxSize()
            .background(Color(theme.paperArgb))
            .safeDrawingPadding(),
    ) {
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            BasicText(
                text = "V05 ACCESSIBLE READER page=${state.page} visibleNodes=${nodes.size} hiddenRows=${hidden.size} " +
                    "contrast=${"%.2f".format(bodyContrast)} minTouchPx=${minTouchPx.toInt()} " +
                    "fontScale=${state.fontScale} dayNight=${if (state.dark) "dark" else "light"} " +
                    "reduceMotion=${state.prefs.reduceMotion} touch=${state.prefs.touchFeedback} haptics=${state.prefs.haptics} " +
                    "safeInsets=$safeLeft/$safeTop/$safeRight/$safeBottom " +
                    "safeActionPx=${safeAction.left.toInt()},${safeAction.top.toInt()},${safeAction.right.toInt()},${safeAction.bottom.toInt()}",
                style = TextStyle(fontSize = 10.sp, color = Color(theme.inkArgb)),
                modifier = Modifier.testTag("accessible-status"),
            )
            Column(Modifier.fillMaxWidth().heightIn(min = 120.dp)) {
                for (node in nodes) {
                    BasicText(
                        text = node.contentDescription,
                        style = TextStyle(
                            fontSize = ((if (node.isHeading) 22f else 18f) * state.fontScale).sp,
                            color = Color(theme.inkArgb),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("accessible-node-${node.key}")
                            .semantics {
                                contentDescription = node.contentDescription
                                if (node.isHeading) heading()
                            },
                    )
                }
            }
            Row(Modifier.fillMaxWidth()) {
                ActionNode("上一页", "accessible-prev", state) {
                    if (state.page > 0) state.page -= 1
                }
                ActionNode("下一页", "accessible-next", state) {
                    if (state.page < 1) state.page += 1
                }
                ActionNode("菜单", "accessible-menu", state) {
                    state.prefs = state.prefs.copy(touchFeedback = !state.prefs.touchFeedback)
                }
            }
            Row(Modifier.fillMaxWidth()) {
                ActionNode("日夜", "accessible-toggle-theme", state) { state.dark = !state.dark }
                ActionNode("放大字体", "accessible-toggle-font", state) {
                    state.fontScale = if (state.fontScale < 1.5f) 1.5f else 2.0f
                }
                ActionNode("减少动态", "accessible-toggle-motion", state) {
                    state.prefs = state.prefs.copy(reduceMotion = !state.prefs.reduceMotion)
                }
                ActionNode("振动", "accessible-toggle-haptics", state) {
                    state.prefs = state.prefs.copy(haptics = !state.prefs.haptics)
                }
            }
            BasicText(
                text = "正文对比度 ${"%.2f".format(bodyContrast)}:1；仅当前可见页进入语义树。",
                style = TextStyle(fontSize = 12.sp, color = Color(theme.inkArgb)),
                modifier = Modifier.testTag("accessible-contrast"),
            )
        }
    }
}

@Composable
private fun ActionNode(
    label: String,
    tag: String,
    state: AccessibleReaderHostState,
    onClick: () -> Unit,
) {
    BasicText(
        text = label,
        style = TextStyle(fontSize = 14.sp),
        modifier = Modifier
            .testTag(tag)
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = label
                role = Role.Button
            }
            .padding(8.dp),
    )
}
