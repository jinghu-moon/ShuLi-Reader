package com.shuli.reader.data

import android.graphics.Typeface
import android.os.Build

enum class ThemeMode {
    System,
    Light,
    Dark,
}

/**
 * 阅读主题配色单一数据源（对齐「书里 · 书架与阅读界面」原型：跟随 + 8 浅色 + 4 深色，配合自定义底色共 14 档）。
 * 保持 `Default` / `Parchment` / `Green` / `Black` 枚举名不变以兼容已有预设与测试。
 */
enum class ReaderBackground(
    val label: String,
    val paperArgb: Int,
    val inkArgb: Int,
    val chromeArgb: Int,
    val controlArgb: Int,
    val lineArgb: Int,
    val isDark: Boolean,
) {
    Default("跟随", 0xFFFFFFFF.toInt(), 0xFF1F1F1F.toInt(), 0xFF737373.toInt(), 0xFFEEEEEE.toInt(), 0xFFE0E0E0.toInt(), false),
    PaperWhite("纸白", 0xFFFFFFFF.toInt(), 0xFF1F1F1F.toInt(), 0xFF737373.toInt(), 0xFFEEEEEE.toInt(), 0xFFE0E0E0.toInt(), false),
    Cream("米黄", 0xFFF6F2EA.toInt(), 0xFF2B2926.toInt(), 0xFF6F6A60.toInt(), 0xFFEBE5D8.toInt(), 0xFFE2DCCF.toInt(), false),
    Paper("仿纸", 0xFFF6F4EE.toInt(), 0xFF2B2824.toInt(), 0xFF6B665D.toInt(), 0xFFECE9DF.toInt(), 0xFFE2DDD2.toInt(), false),
    Green("护眼", 0xFFDDE8D4.toInt(), 0xFF243020.toInt(), 0xFF566850.toInt(), 0xFFCDDCC3.toInt(), 0xFFC3D3B8.toInt(), false),
    MistBlue("雾蓝", 0xFFE3ECF4.toInt(), 0xFF1F2933.toInt(), 0xFF566472.toInt(), 0xFFD3DEE9.toInt(), 0xFFC8D5E1.toInt(), false),
    CoolGray("冷灰", 0xFFE8EAED.toInt(), 0xFF25282C.toInt(), 0xFF5E6369.toInt(), 0xFFD9DCE0.toInt(), 0xFFCFD3D8.toInt(), false),
    Rose("豆沙", 0xFFF1E2DE.toInt(), 0xFF3A2A28.toInt(), 0xFF6E5753.toInt(), 0xFFE6D2CD.toInt(), 0xFFDCC6C0.toInt(), false),
    Parchment("羊皮纸", 0xFFE6D5B8.toInt(), 0xFF3B2F22.toInt(), 0xFF5F4F3B.toInt(), 0xFFD9C6A4.toInt(), 0xFFCFBA94.toInt(), false),
    Night("夜间", 0xFF1B1B1B.toInt(), 0xFFBDBAB2.toInt(), 0xFF8A877F.toInt(), 0xFF2B2B2B.toInt(), 0xFF333333.toInt(), true),
    Black("纯黑", 0xFF000000.toInt(), 0xFFA8A59D.toInt(), 0xFF77746D.toInt(), 0xFF1C1C1C.toInt(), 0xFF2A2A2A.toInt(), true),
    WarmDark("暖暗", 0xFF1E1A16.toInt(), 0xFFC4B8A6.toInt(), 0xFF8F8473.toInt(), 0xFF2E2822.toInt(), 0xFF3A332B.toInt(), true),
    DeepBlue("深蓝", 0xFF0F1722.toInt(), 0xFFAAB4C0.toInt(), 0xFF7A8694.toInt(), 0xFF1B2634.toInt(), 0xFF26323F.toInt(), true),
    ;

    companion object {
        val lightPresets: List<ReaderBackground> = listOf(
            PaperWhite, Cream, Paper, Green, MistBlue, CoolGray, Rose, Parchment,
        )
        val darkPresets: List<ReaderBackground> = listOf(
            Night, Black, WarmDark, DeepBlue,
        )
    }
}

enum class PaperTexture(val label: String) {
    None("纯色"),
    Xuan("宣纸"),
    Kraft("牛皮纸"),
    Grain("微噪点"),
    Image("图片"),
}

enum class ChineseConversion(val label: String) {
    Off("原样"),
    ToSimplified("繁→简"),
    ToTraditional("简→繁"),
}

enum class PunctStyle(val label: String) {
    Mainland("大陆左下"),
    TraditionalCenter("港台居中"),
}

enum class ReaderFontFamily(val id: String, val label: String) {
    Default("system", "系统"),
    Serif("serif", "宋体"),
    Sans("sans", "黑体"),
    Mono("mono", "等宽");

    fun toTypeface(weight: Int = ReaderSettings.DEFAULT_BODY_FONT_WEIGHT): Typeface {
        val base = when (this) {
            Default -> Typeface.DEFAULT
            Serif -> Typeface.SERIF
            Sans -> Typeface.SANS_SERIF
            Mono -> Typeface.MONOSPACE
        }
        return applyFontWeight(base, weight)
    }

    companion object {
        fun fromId(id: String): ReaderFontFamily? = entries.firstOrNull { it.id == id }
    }
}

/** 按 OpenType 字重（100..900）派生 Typeface；API < 28 回退为 Regular / Bold。 */
fun applyFontWeight(base: Typeface, weight: Int): Typeface {
    val w = ReaderSettings.normalizeFontWeight(weight)
    if (w == ReaderSettings.DEFAULT_BODY_FONT_WEIGHT) return base
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        Typeface.create(base, w, false)
    } else {
        Typeface.create(base, if (w >= 600) Typeface.BOLD else Typeface.NORMAL)
    }
}

enum class BodyAlign(val label: String) {
    Justify("两端"),
    Start("左对齐"),
    Center("居中"),
    End("右对齐"),
}

enum class TitleAlign(val label: String) {
    Start("左对齐"),
    Center("居中"),
    End("右对齐"),
}

enum class PageMode(val label: String) {
    CoverHorizontal("覆盖"),
    SlideHorizontal("平移"),
    SlideVertical("上下"),
    ScrollVertical("滚动"),
    StackCard("叠层"),
    Crossfade("淡化"),
    PaperCurl("仿真"),
    Instant("无动画"),
}

enum class PageTurnSpeed(
    val label: String,
    val baseDragMs: Float,
    val baseFlingMs: Float,
    val minDragMs: Int,
    val minFlingMs: Int,
    val maxDragMs: Int,
    val maxFlingMs: Int,
) {
    Fast("轻快", 300f, 230f, 160, 140, 320, 260),
    Medium("适中", 400f, 320f, 210, 180, 420, 340),
    Slow("舒缓", 520f, 410f, 260, 220, 550, 450),
}

enum class AutoScrollSpeed(val label: String, val intervalMs: Long, val stepPx: Float, val dpPerSec: Float) {
    Off("关", 0L, 0f, 0f),
    Slow("慢", 80L, 4f, 34f),
    Normal("中", 60L, 6f, 60f),
    Fast("快", 40L, 10f, 96f),
}

enum class ShelfViewMode {
    Grid,
    List,
}

enum class ShelfSort(val label: String, val defaultAscending: Boolean = false) {
    RecentRead("最近阅读", defaultAscending = false),
    RecentImport("最近导入", defaultAscending = false),
    RecentEdit("最近编辑", defaultAscending = false),
    Title("书名", defaultAscending = true),
    Author("作者", defaultAscending = true),
    Progress("阅读进度", defaultAscending = false),
    Size("文件大小", defaultAscending = false),
    Manual("手动排序", defaultAscending = true),
}

enum class ShelfListDensity(val label: String) {
    Standard("标准"),
    Compact("紧凑"),
}

enum class ShelfGroupDisplay(val label: String) {
    Mixed("混合排序"),
    GroupsFirst("分组置顶"),
    Flat("平铺全部"),
}

enum class ProgressDisplayMode(val label: String) {
    ChapterAndPercent("章页+百分比"),
    ChapterOnly("仅章页"),
    PercentOnly("仅百分比"),
    BookPagesAndPercent("书页+百分比"),
}

enum class TapZoneAction(val label: String, val code: String) {
    Prev("上页", "P"),
    Next("下页", "N"),
    Menu("菜单", "M"),
    None("无", "X");

    fun nextInCycle(): TapZoneAction = when (this) {
        Prev -> Next
        Next -> Menu
        Menu -> None
        None -> Prev
    }

    companion object {
        fun fromCode(raw: String): TapZoneAction =
            entries.firstOrNull { it.code.equals(raw.trim(), ignoreCase = true) } ?: Next
    }
}

enum class TapZoneMode(val label: String) {
    Standard("标准"),
    LeftHanded("左手"),
    FullNext("全下"),
    Custom("自定义"),
}

enum class HeaderFooterMode(val label: String) {
    Always("常显"),
    MenuOnly("仅菜单"),
    Hidden("隐藏"),
}

enum class SlotContent(val label: String) {
    Empty("留白"),
    ChapterTitle("章节名"),
    BookTitle("书名"),
    Time("时间"),
    Battery("电量"),
    Date("日期"),
    ChapterPage("章页"),
    ChapterPercent("章%"),
    BookPage("书页"),
    BookPercent("书%"),
}

/**
 * 阅读设置单一契约：全局默认与单书覆写共用同一份模型与 [normalized] 规则。
 * 正文、标题、页眉、页脚四个区域各自独立持有字号、行距、字距、颜色、字体等完整排版属性。
 */
data class ReaderSettings(
    // 正文（Body）
    val fontSizeSp: Float = DEFAULT_FONT_SIZE,
    val lineHeight: Float = 1.7f,
    val letterSpacingEm: Float = 0f,
    val paragraphSpacing: Float = 0.6f,
    /** 正文自定义文本色 ARGB；`null` 表示跟随当前纸张默认墨色。 */
    val customTextColorArgb: Int? = null,
    /** 正文字体 ID：内置（`system`/`serif`/`sans`/`mono`）或已导入自定义（`custom:<hash>`）。 */
    val bodyFontId: String = ReaderFontFamily.Default.id,
    val bodyFontWeight: Int = DEFAULT_BODY_FONT_WEIGHT,
    // 正文四向边距与段落属性
    val horizontalPaddingDp: Int = 20,
    val bodyPaddingTopDp: Int = 8,
    val bodyPaddingBottomDp: Int = 8,
    /** 段首缩进（0f / 2f / 3f / 4f em；仅在左对齐与两端对齐时生效）。 */
    val firstLineIndentEm: Float = 2f,
    val bodyAlign: BodyAlign = BodyAlign.Justify,
    // 标题（Title，具备与正文对称的完整文字属性）
    val titleFontSizeSp: Float = DEFAULT_TITLE_FONT_SIZE,
    val titleLineHeight: Float = 1.4f,
    val titleLetterSpacingEm: Float = 0f,
    val titleSpacingAfterEm: Float = 1.1f,
    val titleTextColorArgb: Int? = null,
    val titleFontId: String = ReaderFontFamily.Default.id,
    val titleFontWeight: Int = DEFAULT_TITLE_FONT_WEIGHT,
    val titleAlign: TitleAlign = TitleAlign.Center,
    // 中文微排版（reader.layout）
    val compactPunct: Boolean = true,
    val elasticSqueeze: Boolean = true,
    val hangPunct: Boolean = true,
    val autoSpace: Boolean = true,
    val autoSpaceNumberUnits: Boolean = true,
    val minLastLineGlyphs: Int = 2,
    val strictBreakDashEllipsis: Boolean = false,
    val allowShortAsciiBreak: Boolean = true,
    val widowOrphanControl: Boolean = true,
    val mergeHardWraps: Boolean = true,
    // 主题与显示
    val themeMode: ThemeMode = ThemeMode.System,
    val background: ReaderBackground = ReaderBackground.Default,
    /** 自定义纸张底色 ARGB；`null` 表示使用 [background] 预设底色。 */
    val customBackgroundArgb: Int? = null,
    val paperTexture: PaperTexture = PaperTexture.None,
    /** 自定义背景图片文件路径（位于 App 私有目录 `backgrounds/`）。 */
    val paperImagePath: String? = null,
    /** 背景图暗色压暗遮罩不透明度（0f..0.75f）。 */
    val paperImageDimAlpha: Float = 0.25f,
    /** 色温护眼叠层强度（0f..0.28f）。 */
    val warmthTintAlpha: Float = 0f,
    /** 跟随系统深浅色自动切换日/夜双方案预设。 */
    val autoSwitchDayNight: Boolean = false,
    val dayPresetId: String = "builtin_day_serif",
    val nightPresetId: String = "builtin_night",
    val chineseConversion: ChineseConversion = ChineseConversion.Off,
    val punctStyle: PunctStyle = PunctStyle.Mainland,
    val immersive: Boolean = true,
    val keepScreenOn: Boolean = false,
    val brightness: Float = -1f,
    val xrayDebug: Boolean = false,
    // 页眉（Header，独立文字属性 + 槽位 + 上下边距 + 分割线）
    val headerFooterMode: HeaderFooterMode = HeaderFooterMode.Always,
    val headerLeft: SlotContent = SlotContent.ChapterTitle,
    val headerCenter: SlotContent = SlotContent.Empty,
    val headerRight: SlotContent = SlotContent.Empty,
    val headerFontSizeSp: Float = 11f,
    val headerLineHeight: Float = 1.6f,
    val headerLetterSpacingEm: Float = 0f,
    val headerTextColorArgb: Int? = null,
    val headerAlpha: Float = 0.6f,
    val headerFontId: String = ReaderFontFamily.Default.id,
    val headerFontWeight: Int = DEFAULT_BODY_FONT_WEIGHT,
    val showHeaderDivider: Boolean = false,
    val headerPaddingTopDp: Int = 22,
    val headerPaddingBottomDp: Int = 6,
    // 页脚（Footer，独立文字属性 + 槽位 + 上下边距 + 分割线）
    val footerLeft: SlotContent = SlotContent.Time,
    val footerCenter: SlotContent = SlotContent.Empty,
    val footerRight: SlotContent = SlotContent.ChapterPage,
    val footerFontSizeSp: Float = 11f,
    val footerLineHeight: Float = 1.6f,
    val footerLetterSpacingEm: Float = 0f,
    val footerTextColorArgb: Int? = null,
    val footerAlpha: Float = 0.6f,
    val footerFontId: String = ReaderFontFamily.Default.id,
    val footerFontWeight: Int = DEFAULT_BODY_FONT_WEIGHT,
    val showFooterDivider: Boolean = false,
    val footerPaddingTopDp: Int = 6,
    val footerPaddingBottomDp: Int = 14,
    // 翻页与操作
    val pageMode: PageMode = PageMode.CoverHorizontal,
    val pageTurnSpeed: PageTurnSpeed = PageTurnSpeed.Medium,
    val eInkFlash: Boolean = false,
    val tapZoneMode: TapZoneMode = TapZoneMode.Standard,
    /** 行优先 3×3 自定义点击热区（9 个代码：`P`=上页、`N`=下页、`M`=菜单、`X`=无）。 */
    val customTapZones: String = ReaderSettings.DEFAULT_CUSTOM_TAP_ZONES,
    val progressDisplayMode: ProgressDisplayMode = ProgressDisplayMode.ChapterAndPercent,
    val volumeKeys: Boolean = false,
    val volumeKeysInvert: Boolean = false,
    val edgeBrightnessGesture: Boolean = true,
    val tapToPage: Boolean = true,
    val autoScroll: AutoScrollSpeed = AutoScrollSpeed.Off,
    /** 翻页模式自动阅读间隔（秒，5..60）。 */
    val autoPageIntervalSec: Int = 12,
    // 书架
    val shelfViewMode: ShelfViewMode = ShelfViewMode.Grid,
    val shelfSort: ShelfSort = ShelfSort.RecentRead,
    val shelfSortAscending: Boolean = false,
    val shelfPinFirst: Boolean = true,
    val shelfGridColumns: Int = 3,
    val shelfListDensity: ShelfListDensity = ShelfListDensity.Standard,
    val shelfGroupDisplay: ShelfGroupDisplay = ShelfGroupDisplay.Mixed,
    val shelfShowContinueCard: Boolean = true,
    val shelfShowFilterTabs: Boolean = true,
    val shelfShowProgress: Boolean = true,
    val shelfShowRevisionBadge: Boolean = true,
    // 书架显示（对齐「书架显示」重设计 demo）
    val shelfPureCover: Boolean = false,
    val shelfShowCover: Boolean = true,
    val shelfCompactHeader: Boolean = false,
    val shelfGroupSource: ShelfGroupSource = ShelfGroupSource.Manual,
    val shelfHideZeroFilters: Boolean = true,
    val shelfEnabledFilters: Set<String> = DEFAULT_SHELF_ENABLED_FILTERS,
    val shelfListMeta: Set<String> = DEFAULT_SHELF_LIST_META,
    val shelfListBadges: Set<String> = DEFAULT_SHELF_LIST_BADGES,
    val shelfGridBadges: Set<String> = DEFAULT_SHELF_GRID_BADGES,
    val shelfGridSubField: String = "progress",
    val shelfCustomCategories: List<ShelfCustomCategory> = emptyList(),
) {
    val autoScrollEnabled: Boolean get() = pageMode == PageMode.ScrollVertical && autoScroll != AutoScrollSpeed.Off

    /** 页眉单行内容区高度（dp）：由字号 × 行距直接派生，避免重复控件。 */
    val headerContentHeightDp: Float get() = (headerFontSizeSp * headerLineHeight).coerceAtLeast(14f)

    /** 页脚单行内容区高度（dp）：由字号 × 行距直接派生，避免重复控件。 */
    val footerContentHeightDp: Float get() = (footerFontSizeSp * footerLineHeight).coerceAtLeast(14f)

    /** 当前正文对齐方式下首行缩进是否生效（居中与右对齐自动禁用缩进）。 */
    val bodyIndentApplies: Boolean
        get() = bodyAlign == BodyAlign.Start || bodyAlign == BodyAlign.Justify

    /** 当前正文对齐方式下是否允许行末标点悬挂（仅两端对齐与右对齐右缘齐平时有效）。 */
    val bodyHangAllowed: Boolean
        get() = bodyAlign == BodyAlign.Justify || bodyAlign == BodyAlign.End

    /** 窄边距（< 0.6em）自动关闭悬挂，防止曲面屏或贴边裁切。 */
    val effectiveHangPunct: Boolean
        get() = hangPunct && horizontalPaddingDp >= (fontSizeSp * 0.6f)

    companion object {
        const val DEFAULT_FONT_SIZE = 18f
        const val MIN_FONT_SIZE = 13f
        const val MAX_FONT_SIZE = 28f
        const val DEFAULT_TITLE_FONT_SIZE = 22f
        const val MIN_FONT_WEIGHT = 100
        const val MAX_FONT_WEIGHT = 900
        const val DEFAULT_BODY_FONT_WEIGHT = 400
        const val DEFAULT_TITLE_FONT_WEIGHT = 700
        val TITLE_FONT_SIZE_RANGE = 14f..40f

        /** 钳制并按 100 步长对齐 OpenType 字重（100..900）。 */
        fun normalizeFontWeight(weight: Int): Int =
            ((weight.coerceIn(MIN_FONT_WEIGHT, MAX_FONT_WEIGHT) + 50) / 100) * 100

        val LINE_HEIGHT_RANGE = 1.25f..2.2f
        val TITLE_LINE_HEIGHT_RANGE = 1.0f..2.2f
        val PARAGRAPH_SPACING_RANGE = 0f..1.5f
        val TITLE_SPACING_AFTER_RANGE = 0f..2.5f
        val LETTER_SPACING_RANGE = -0.02f..0.10f
        val WIDE_LETTER_SPACING_RANGE = -0.02f..0.20f
        const val MIN_HORIZONTAL_PADDING = 10
        const val MAX_HORIZONTAL_PADDING = 40
        val SECTION_PADDING_RANGE = 0..48
        val HF_SIZE_RANGE = 9f..18f
        val HF_LINE_HEIGHT_RANGE = 1.0f..2.5f
        val HF_ALPHA_RANGE = 0.2f..1.0f
        val PAPER_DIM_RANGE = 0f..0.75f
        val WARMTH_TINT_RANGE = 0f..0.28f
        val AUTO_PAGE_INTERVAL_RANGE = 5..60
        const val DEFAULT_CUSTOM_TAP_ZONES = "P,M,N,P,M,N,P,N,N"
        val INDENT_OPTIONS = listOf(0f, 2f, 3f, 4f)

        /** 解析 3×3 自定义热区配置，异常或长度不足时安全补齐默认布局。 */
        fun parseCustomTapZones(raw: String): List<TapZoneAction> {
            val defaults = DEFAULT_CUSTOM_TAP_ZONES.split(',').map { TapZoneAction.fromCode(it) }
            val parts = raw.split(',').filter { it.isNotBlank() }
            return List(9) { idx ->
                parts.getOrNull(idx)?.let { TapZoneAction.fromCode(it) } ?: defaults[idx]
            }
        }

        fun encodeCustomTapZones(zones: List<TapZoneAction>): String =
            List(9) { idx -> (zones.getOrNull(idx) ?: TapZoneAction.Next).code }.joinToString(",")

        fun cycleCustomTapZone(raw: String, index: Int): String {
            val cur = parseCustomTapZones(raw).toMutableList()
            if (index in cur.indices) {
                cur[index] = cur[index].nextInCycle()
            }
            return encodeCustomTapZones(cur)
        }

        /** 根据归一化点击坐标 `(0..1, 0..1)` 与热区模式解析最终动作。 */
        fun resolveTapZoneAction(
            mode: TapZoneMode,
            customZones: String,
            xFraction: Float,
            yFraction: Float,
        ): TapZoneAction {
            val x = xFraction.coerceIn(0f, 0.9999f)
            val y = yFraction.coerceIn(0f, 0.9999f)
            val col = (x * 3f).toInt().coerceIn(0, 2)
            val row = (y * 3f).toInt().coerceIn(0, 2)
            return when (mode) {
                TapZoneMode.Standard -> when (col) {
                    0 -> TapZoneAction.Prev
                    1 -> TapZoneAction.Menu
                    else -> TapZoneAction.Next
                }
                TapZoneMode.LeftHanded -> when (col) {
                    0 -> TapZoneAction.Next
                    1 -> TapZoneAction.Menu
                    else -> TapZoneAction.Prev
                }
                TapZoneMode.FullNext -> if (col == 1 && row == 1) TapZoneAction.Menu else TapZoneAction.Next
                TapZoneMode.Custom -> parseCustomTapZones(customZones)[row * 3 + col]
            }
        }

        /** 预设文字颜色（null = 跟随纸张默认墨色）。 */
        val TEXT_COLOR_PRESETS: List<Pair<String, Int?>> = listOf(
            "跟随" to null,
            "玄墨" to 0xFF1F2329.toInt(),
            "松烟" to 0xFF1D2C22.toInt(),
            "焦褐" to 0xFF3B3225.toInt(),
            "黛蓝" to 0xFF1E3246.toInt(),
            "铅灰" to 0xFF4A4D52.toInt(),
            "银灰" to 0xFFB8BCC2.toInt(),
        )
    }
}

fun ReaderSettings.normalized(): ReaderSettings {
    val nFont = fontSizeSp.coerceIn(ReaderSettings.MIN_FONT_SIZE, ReaderSettings.MAX_FONT_SIZE)
    val nBodyWeight = ReaderSettings.normalizeFontWeight(bodyFontWeight)
    val nLine = lineHeight.coerceIn(ReaderSettings.LINE_HEIGHT_RANGE)
    val nLetter = letterSpacingEm.coerceIn(ReaderSettings.LETTER_SPACING_RANGE)
    val nPara = paragraphSpacing.coerceIn(ReaderSettings.PARAGRAPH_SPACING_RANGE)
    val nHP = horizontalPaddingDp.coerceIn(ReaderSettings.MIN_HORIZONTAL_PADDING, ReaderSettings.MAX_HORIZONTAL_PADDING)
    val nBPT = bodyPaddingTopDp.coerceIn(ReaderSettings.SECTION_PADDING_RANGE)
    val nBPB = bodyPaddingBottomDp.coerceIn(ReaderSettings.SECTION_PADDING_RANGE)
    val nIndent = firstLineIndentEm.coerceIn(0f, 4f)

    val nTitleFont = titleFontSizeSp.coerceIn(ReaderSettings.TITLE_FONT_SIZE_RANGE)
    val nTitleWeight = ReaderSettings.normalizeFontWeight(titleFontWeight)
    val nTitleLine = titleLineHeight.coerceIn(ReaderSettings.TITLE_LINE_HEIGHT_RANGE)
    val nTitleLetter = titleLetterSpacingEm.coerceIn(ReaderSettings.WIDE_LETTER_SPACING_RANGE)
    val nTitleAfter = titleSpacingAfterEm.coerceIn(ReaderSettings.TITLE_SPACING_AFTER_RANGE)

    val nMinLast = minLastLineGlyphs.coerceIn(0, 4)
    val nBright = brightness.coerceIn(-1f, 1f)
    val nPaperDim = paperImageDimAlpha.coerceIn(ReaderSettings.PAPER_DIM_RANGE)
    val nWarmth = warmthTintAlpha.coerceIn(ReaderSettings.WARMTH_TINT_RANGE)

    val nHSize = headerFontSizeSp.coerceIn(ReaderSettings.HF_SIZE_RANGE)
    val nHWeight = ReaderSettings.normalizeFontWeight(headerFontWeight)
    val nHLine = headerLineHeight.coerceIn(ReaderSettings.HF_LINE_HEIGHT_RANGE)
    val nHLetter = headerLetterSpacingEm.coerceIn(ReaderSettings.WIDE_LETTER_SPACING_RANGE)
    val nHAlpha = headerAlpha.coerceIn(ReaderSettings.HF_ALPHA_RANGE)
    val nHPT = headerPaddingTopDp.coerceIn(ReaderSettings.SECTION_PADDING_RANGE)
    val nHPB = headerPaddingBottomDp.coerceIn(ReaderSettings.SECTION_PADDING_RANGE)

    val nFSize = footerFontSizeSp.coerceIn(ReaderSettings.HF_SIZE_RANGE)
    val nFWeight = ReaderSettings.normalizeFontWeight(footerFontWeight)
    val nFLine = footerLineHeight.coerceIn(ReaderSettings.HF_LINE_HEIGHT_RANGE)
    val nFLetter = footerLetterSpacingEm.coerceIn(ReaderSettings.WIDE_LETTER_SPACING_RANGE)
    val nFAlpha = footerAlpha.coerceIn(ReaderSettings.HF_ALPHA_RANGE)
    val nFPT = footerPaddingTopDp.coerceIn(ReaderSettings.SECTION_PADDING_RANGE)
    val nFPB = footerPaddingBottomDp.coerceIn(ReaderSettings.SECTION_PADDING_RANGE)

    val nAutoInterval = autoPageIntervalSec.coerceIn(ReaderSettings.AUTO_PAGE_INTERVAL_RANGE)
    val nCustomZones = ReaderSettings.encodeCustomTapZones(ReaderSettings.parseCustomTapZones(customTapZones))
    val nGridCols = shelfGridColumns.coerceIn(2, 5)
    val nGridSub = shelfGridSubField.takeIf { key -> SHELF_GRID_SUB_FIELDS.any { it.first == key } } ?: "progress"

    if (nFont == fontSizeSp && nBodyWeight == bodyFontWeight && nLine == lineHeight && nLetter == letterSpacingEm && nPara == paragraphSpacing &&
        nHP == horizontalPaddingDp && nBPT == bodyPaddingTopDp && nBPB == bodyPaddingBottomDp &&
        nIndent == firstLineIndentEm &&
        nTitleFont == titleFontSizeSp && nTitleWeight == titleFontWeight && nTitleLine == titleLineHeight &&
        nTitleLetter == titleLetterSpacingEm && nTitleAfter == titleSpacingAfterEm &&
        nMinLast == minLastLineGlyphs && nBright == brightness &&
        nPaperDim == paperImageDimAlpha && nWarmth == warmthTintAlpha &&
        nHSize == headerFontSizeSp && nHWeight == headerFontWeight && nHLine == headerLineHeight && nHLetter == headerLetterSpacingEm &&
        nHAlpha == headerAlpha && nHPT == headerPaddingTopDp && nHPB == headerPaddingBottomDp &&
        nFSize == footerFontSizeSp && nFWeight == footerFontWeight && nFLine == footerLineHeight && nFLetter == footerLetterSpacingEm &&
        nFAlpha == footerAlpha && nFPT == footerPaddingTopDp && nFPB == footerPaddingBottomDp &&
        nAutoInterval == autoPageIntervalSec && nCustomZones == customTapZones &&
        nGridCols == shelfGridColumns && nGridSub == shelfGridSubField
    ) {
        return this
    }
    return copy(
        fontSizeSp = nFont,
        bodyFontWeight = nBodyWeight,
        lineHeight = nLine,
        letterSpacingEm = nLetter,
        paragraphSpacing = nPara,
        horizontalPaddingDp = nHP,
        bodyPaddingTopDp = nBPT,
        bodyPaddingBottomDp = nBPB,
        firstLineIndentEm = nIndent,
        titleFontSizeSp = nTitleFont,
        titleFontWeight = nTitleWeight,
        titleLineHeight = nTitleLine,
        titleLetterSpacingEm = nTitleLetter,
        titleSpacingAfterEm = nTitleAfter,
        minLastLineGlyphs = nMinLast,
        brightness = nBright,
        paperImageDimAlpha = nPaperDim,
        warmthTintAlpha = nWarmth,
        headerFontSizeSp = nHSize,
        headerFontWeight = nHWeight,
        headerLineHeight = nHLine,
        headerLetterSpacingEm = nHLetter,
        headerAlpha = nHAlpha,
        headerPaddingTopDp = nHPT,
        headerPaddingBottomDp = nHPB,
        footerFontSizeSp = nFSize,
        footerFontWeight = nFWeight,
        footerLineHeight = nFLine,
        footerLetterSpacingEm = nFLetter,
        footerAlpha = nFAlpha,
        footerPaddingTopDp = nFPT,
        footerPaddingBottomDp = nFPB,
        autoPageIntervalSec = nAutoInterval,
        customTapZones = nCustomZones,
        shelfGridColumns = nGridCols,
        shelfGridSubField = nGridSub,
    )
}
