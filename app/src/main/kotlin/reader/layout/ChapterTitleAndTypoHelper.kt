package reader.layout

/**
 * 章节标题补全工具（纯 JVM，供目录编辑「补全章节名」与「编辑单章」复用）：
 * - 识别仅含编号、缺少名称的裸标题（如 `第 2 回`、`第十二章`、`Chapter 3`）；
 * - 从本章正文首段抽取建议标题；
 * - 拼接规范的 `原编号 建议名`。
 */
object ChapterTitleHelper {
    private val BARE_HEADING_REGEX = Regex(
        """^\s*(?:第\s*[零一二三四五六七八九十百千万〇0-9]{1,8}\s*[章节回卷集部篇]|(?:Chapter|CHAPTER|Part|PART|Volume|VOLUME)\s+[0-9IVXLCDM]+)\s*[:：\-—·.]?\s*$""",
    )

    private val NOISE_PREFIX = Regex("""^[“”"'「」『』《》【】\[\]\s　\-—·:：]+""")
    private val SENTENCE_STOPS = charArrayOf('。', '！', '？', '!', '?', '；', ';')

    fun isMissingSubtitle(title: String): Boolean {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return true
        return BARE_HEADING_REGEX.matches(trimmed)
    }

    /** 从章节完整文本中提取首行非空正文（跳过标题行）作为建议副标题（避免整章 `toString()` 拷贝）。 */
    fun suggestSubtitleFromBody(
        chapterText: CharSequence,
        hasHeading: Boolean,
        maxLen: Int = 24,
    ): String? {
        val total = chapterText.length
        var pos = 0
        if (hasHeading) {
            while (pos < total && chapterText[pos] != '\n') pos++
            if (pos < total) pos++
        }
        while (pos < total) {
            var end = pos
            while (end < total && chapterText[end] != '\n') end++
            var s = pos
            while (s < end && chapterText[s].isWhitespace()) s++
            var e = end
            while (e > s && chapterText[e - 1].isWhitespace()) e--
            if (s < e) {
                // 只截取首段前一小段做正则清洗，避免整段/整章分配
                val sliceEnd = minOf(e, s + maxLen * 3 + 32)
                val raw = chapterText.subSequence(s, sliceEnd).toString()
                val cleaned = raw.replace(NOISE_PREFIX, "").trim()
                if (cleaned.isNotEmpty()) {
                    val stop = cleaned.indexOfAny(SENTENCE_STOPS)
                    val phrase = if (stop in 4..maxLen) cleaned.substring(0, stop) else cleaned
                    return if (phrase.length > maxLen) phrase.take(maxLen) + "…" else phrase
                }
            }
            pos = if (end < total) end + 1 else total
        }
        return null
    }

    fun buildCompletedTitle(currentTitle: String, suggestedSubtitle: String): String {
        val base = currentTitle.trim().trimEnd(':', '：', '-', '—', '·', '.')
        val sub = suggestedSubtitle.trim().trimEnd('…')
        if (base.isEmpty()) return sub
        if (sub.isEmpty()) return base
        return "$base $sub"
    }
}
