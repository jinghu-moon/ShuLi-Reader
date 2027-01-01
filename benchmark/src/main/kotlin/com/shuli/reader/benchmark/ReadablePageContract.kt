package com.shuli.reader.benchmark

/**
 * A06 readable-page contract for the v2 reader.
 *
 * The A05 device suite exposes the committed page as an accessibility description of the form
 * `chapter=<n> source=[<start>,<end>) text=<visible preview>`. The preview is only used here to
 * prove that readable text exists; it is never stored, logged or written to a benchmark report.
 *
 * A loading placeholder or the shelf (cover only) must never satisfy this contract, otherwise the
 * first-interactive-frame clock would stop before the reader shows real content.
 */
data class ReadablePage(
    val chapterIndex: Int,
    val startOffset: Long,
    val endOffset: Long,
) {
    val hasSourceRange: Boolean get() = endOffset > startOffset
}

object ReadablePageContract {
    /** Substring unique to the committed-page accessibility description, never a book title. */
    const val CONTENT_MARKER = "source=["

    private val READER_PAGE = Regex(
        """chapter=(\d+)\s+source=\[(\d+),(\d+)\)\s+text=(.+)""",
        RegexOption.DOT_MATCHES_ALL,
    )

    /** Loading/placeholder labels the reader may show before a page is committed. */
    private val PLACEHOLDERS = setOf(
        "正在加载…",
        "正在加载...",
        "正在加载",
        "加载中…",
        "加载中...",
        "加载中",
        "Loading…",
        "Loading...",
        "…",
        "...",
    )

    /**
     * Returns the committed page described by [description], or null when the accessibility tree
     * only carries a placeholder, a cover, or an unusable page (empty text / empty source range).
     */
    fun parse(description: CharSequence?): ReadablePage? {
        if (description.isNullOrBlank()) return null
        val match = READER_PAGE.matchEntire(description.toString().trim()) ?: return null
        val chapter = match.groupValues[1].toIntOrNull() ?: return null
        val start = match.groupValues[2].toLongOrNull() ?: return null
        val end = match.groupValues[3].toLongOrNull() ?: return null
        val visible = match.groupValues[4].trim()
        // A loading placeholder must never stop the clock, even if a future reader tags it with
        // a source range. The visible text itself is not retained.
        if (visible.isEmpty() || visible in PLACEHOLDERS) return null
        // A page without a non-empty source range has no readable content to commit.
        if (chapter < 0 || end <= start) return null
        return ReadablePage(chapterIndex = chapter, startOffset = start, endOffset = end)
    }

    fun isReadable(description: CharSequence?): Boolean = parse(description) != null
}
