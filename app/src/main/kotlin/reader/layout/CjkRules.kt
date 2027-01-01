package reader.layout

/**
 * 标点在字面框里"墨迹"所在的一侧，决定哪一侧留白可挤压。
 * 真实留白是否足够及是否居中由 [GlyphMetrics] / `AndroidFontMetrics` 双侧探针校验，避免非标/港台居中/回退字体错位。
 */
enum class PunctClass {
    NONE,
    OPEN,   // 开括号/开引号：墨迹偏右，左半留白   （ 《 “
    CLOSE,  // 闭括号/闭引号：墨迹偏左，右半留白   ） 》 ”
    STOP,   // 句读标点：墨迹偏左，右半留白         ， 。 、 ； ： ！ ？
}

object CjkRules {
    const val SPACE = 0x20
    const val NBSP = 0x00A0          // 不换行空格
    const val IDEO_SPACE = 0x3000    // 全角空格（上下文触发挤压，自身不挤压）
    const val SOFT_HYPHEN = 0x00AD   // 软连字符
    const val NB_HYPHEN = 0x2011     // 不换行连字符
    const val DASH = 0x2014          // —
    const val ELLIPSIS = 0x2026      // …
    const val TWO_DOT_LEADER = 0x2025 // ‥

    const val OPEN_SET = "（［｛〈《「『【〔〖〘〚〝｟‘“"
    const val CLOSE_SET = "）］｝〉》」』】〕〗〙〛〞〟｠’”"
    const val STOP_SET = "，。．、；：！？"

    private val ASCII_NO_START = BooleanArray(128).apply {
        for (c in "!),.:;?]}") this[c.code] = true
    }
    private val ASCII_NO_END = BooleanArray(128).apply {
        for (c in "([{$") this[c.code] = true
    }
    private val ASCII_SOFT_BREAK = BooleanArray(128).apply {
        for (c in "/?&=_-#.") this[c.code] = true
    }
    private val ASCII_SHORT_BREAK = BooleanArray(128).apply {
        for (c in "-/,") this[c.code] = true
    }

    fun punctClass(cp: Int): PunctClass {
        // 绝大多数字符是常见汉字或 ASCII，直接短路避免任何表扫描
        if (cp in 0x4E00..0x9FFF || cp < 128 || cp > 0xFFFF) return PunctClass.NONE
        return when (cp) {
            0xFF08, 0xFF3B, 0xFF5B, 0xFF5F, // （ ［ ｛ ｟
            0x3008, 0x300A, 0x300C, 0x300E, 0x3010, // 〈 《 「 『 【
            0x3014, 0x3016, 0x3018, 0x301A, 0x301D, // 〔 〖 〘 〚 〝
            0x2018, 0x201C -> PunctClass.OPEN // ‘ “

            0xFF09, 0xFF3D, 0xFF5D, 0xFF60, // ） ］ ｝ ｠
            0x3009, 0x300B, 0x300D, 0x300F, 0x3011, // 〉 》 」 』 】
            0x3015, 0x3017, 0x3019, 0x301B, 0x301E, 0x301F, // 〕 〗 〙 〛 〞 〟
            0x2019, 0x201D -> PunctClass.CLOSE // ’ ”

            0xFF0C, 0x3002, 0xFF0E, 0x3001, // ， 。 ． 、
            0xFF1B, 0xFF1A, 0xFF01, 0xFF1F -> PunctClass.STOP // ； ： ！ ？

            else -> PunctClass.NONE
        }
    }

    /** `chws_tool`（137 份真实字体样本）中 135/135 排除 `！`/`？` 挤压，探针阶段也直接跳过。 */
    fun isExclamOrQuestion(cp: Int): Boolean = cp == 0xFF01 || cp == 0xFF1F

    /** 居中点号/间隔号：在 `chws` 规则中自身不裁边，但作为上下文触发相邻开/闭标点挤压。 */
    fun isMiddleContext(cp: Int): Boolean =
        cp == 0x00B7 || cp == 0x2027 || cp == 0x30FB // · ‧ ・

    fun isFullwidthSpace(cp: Int): Boolean = cp == IDEO_SPACE

    fun isNoBreakSpace(cp: Int): Boolean =
        cp == NBSP || cp == 0x202F || cp == 0x2007

    fun isNoBreakDash(cp: Int): Boolean = cp == NB_HYPHEN

    fun isDefaultIgnorable(cp: Int): Boolean =
        cp == 0x200B || cp == 0x2060 || cp == 0xFEFF ||
            cp in 0x202A..0x202E || cp in 0x2066..0x2069

    /** 避头：不能出现在行首。 */
    fun isNoStart(cp: Int, strictDashEllipsis: Boolean = true): Boolean {
        if (cp in 0x4E00..0x9FFF || cp > 0xFFFF) return false
        if (cp < 128) return ASCII_NO_START[cp]
        val c = punctClass(cp)
        if (c == PunctClass.CLOSE || c == PunctClass.STOP) return true
        if (strictDashEllipsis && (cp == DASH || cp == ELLIPSIS || cp == TWO_DOT_LEADER)) return true
        return cp == 0x00B7 || cp == 0x2027 || cp == 0x30FB || // · ‧ ・
            cp == 0x2030 || cp == 0x2103 || cp == 0x00B0 || // ‰ ℃ °
            cp == 0xFF05 || cp == 0xFF5E || cp == 0x301C    // ％ ～ 〜
    }

    /** 避尾：不能出现在行尾。 */
    fun isNoEnd(cp: Int): Boolean {
        if (cp in 0x4E00..0x9FFF || cp > 0xFFFF) return false
        if (cp < 128) return ASCII_NO_END[cp]
        return punctClass(cp) == PunctClass.OPEN ||
            cp == 0x00B7 || cp == 0x00A5 || cp == 0x00A3 || cp == 0x20AC // · ¥ £ €
    }

    fun isFullWidth(cp: Int): Boolean {
        if (cp in 0x4E00..0x9FFF) return true
        if (cp < 128) return false
        return when (cp) {
            in 0x2E80..0x4DFF, in 0xAC00..0xD7AF, in 0xF900..0xFAFF,
            in 0xFF01..0xFF60, in 0xFFE0..0xFFE6, in 0x20000..0x3FFFF -> true
            0x2014, 0x2025, 0x2026, 0x2018, 0x2019, 0x201C, 0x201D, 0x3000 -> true
            else -> false
        }
    }

    fun isIdeographLike(cp: Int): Boolean {
        if (cp in 0x4E00..0x9FFF) return true
        if (cp < 0x3040) return false
        return when (cp) {
            in 0x3040..0x30FF, in 0x3400..0x4DBF,
            in 0xF900..0xFAFF, in 0x20000..0x3FFFF -> true
            else -> false
        }
    }

    fun isCurrency(cp: Int): Boolean =
        cp == '$'.code || cp == 0x00A5 || cp == 0x20AC || cp == 0x00A3 // $ ¥ € £

    fun isNumberSuffix(cp: Int): Boolean =
        cp == '%'.code || cp == 0xFF05 || cp == 0x2030 || cp == 0x2103 || cp == 0x2109 ||
            cp == 0x00B0 || cp == 0x2032 || cp == 0x2033 // % ％ ‰ ℃ ℉ ° ′ ″

    fun isDigit(cp: Int): Boolean = cp in 0x30..0x39

    fun isNumberUnit(cp: Int): Boolean = when (cp) {
        '年'.code, '月'.code, '日'.code, '时'.code, '点'.code, '分'.code, '秒'.code,
        '号'.code, '周'.code, '岁'.code, '个'.code, '次'.code, '元'.code, '块'.code,
        '倍'.code, '第'.code, '章'.code, '节'.code, '回'.code, '页'.code, '条'.code,
        '人'.code, '天'.code, '万'.code, '亿'.code, '千'.code, '百'.code, '件'.code,
        '只'.code, '位'.code, '名'.code, '本'.code, '册'.code, '米'.code, '斤'.code,
        // 网文高频量词与度量衡
        '丈'.code, '尺'.code, '寸'.code, '里'.code, '两'.code, '钱'.code, '枚'.code,
        '颗'.code, '柄'.code, '把'.code, '座'.code, '道'.code, '声'.code, '股'.code,
        '步'.code, '份'.code, '句'.code, '卷'.code, '篇'.code, '集'.code, '段'.code,
        '行'.code, '遍'.code, '阵'.code, '顿'.code, '匹'.code, '艘'.code, '架'.code,
        '辆'.code, '栋'.code, '间'.code, '层'.code, '排'.code -> true
        else -> false
    }

    fun isSoftBreakAfter(cp: Int): Boolean = cp < 128 && ASCII_SOFT_BREAK[cp]
    fun isShortAsciiBreakAfter(cp: Int): Boolean = cp < 128 && ASCII_SHORT_BREAK[cp]

    fun isLatinAlnum(cp: Int): Boolean =
        if (cp < 128) (cp in '0'.code..'9'.code || cp in 'A'.code..'Z'.code || cp in 'a'.code..'z'.code)
        else cp < 0x2E80 && Character.isLetterOrDigit(cp)

    fun isLatinish(cp: Int): Boolean =
        if (cp < 128) cp > 0x20 && cp != 0x7F
        else !isFullWidth(cp) && !isNoBreakSpace(cp) && !isDefaultIgnorable(cp) && !Character.isWhitespace(cp)
}
