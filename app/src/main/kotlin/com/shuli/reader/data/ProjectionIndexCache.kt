package com.shuli.reader.data

import reader.layout.SourceRange

/**
 * F05 per-book effective projection configuration. The key material includes the format mode,
 * user indent, simplified/traditional switch, word-list version and rules version. Theme
 * (day/night) is a display-only setting and deliberately not part of the projection key.
 */
data class ProjectionConfig(
    val mode: ProjectionMode = ProjectionMode.Basic,
    val userIndent: String = "\u3000\u3000",
    val simplifiedChinese: Boolean = false,
    val wordListVersion: Int = 1,
    val rulesVersion: Int = 1,
) {
    fun keyMaterial(): String =
        "${mode.name}|${userIndent.length}:$userIndent|$simplifiedChinese|$wordListVersion|$rulesVersion"
}

class BookProjectionConfigStore(global: ProjectionConfig = ProjectionConfig()) {
    private var globalConfig = global
    private val overrides = HashMap<String, ProjectionConfig>()
    var theme: String = "day"
        private set

    fun effective(bookId: String): ProjectionConfig = overrides[bookId] ?: globalConfig

    fun overrideFor(bookId: String, config: ProjectionConfig) {
        overrides[bookId] = config
    }

    fun clearOverride(bookId: String) {
        overrides.remove(bookId)
    }

    fun updateGlobal(config: ProjectionConfig) {
        globalConfig = config
    }

    fun setTheme(theme: String) {
        this.theme = theme
    }

    fun hasOverride(bookId: String): Boolean = overrides.containsKey(bookId)

    /** Cache key: book/revision/structure + effective config key material (not theme). */
    fun cacheKey(bookId: String, revisionId: String, structureId: String): String =
        "$bookId|$revisionId|$structureId|${effective(bookId).keyMaterial()}"

    /** Manual corrections are attached to the source structure/revision, not to a format preset. */
    fun manualScopeKey(bookId: String, revisionId: String, structureId: String): String =
        "$bookId|$revisionId|$structureId"
}

data class ProjectionIndexStats(
    val entries: Int,
    val bytes: Long,
    val hits: Long,
    val misses: Long,
    val rejected: Int,
    val maxEntries: Int,
    val maxBytes: Long,
) {
    val lookups: Long get() = hits + misses
    val hitRate: Double get() = if (lookups == 0L) 0.0 else hits.toDouble() / lookups.toDouble()
}

/**
 * F05 local projection index cache. Common indentation is recomputed by rule; only derived
 * exception entries and sparse replay points are stored, bounded by 65,536 entries OR 2 MiB
 * (whichever is reached first). Over-limit entries are rejected and replayed on demand, never
 * silently changing the display or mapping. Manual corrections live outside the derived cache
 * and are never discarded or counted against the derived limit. Discarding the derived cache
 * leaves display, mapping and manual corrections identical; it only resets cache statistics.
 */
class ProjectionIndexCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val sparseReplayEvery: Int = DEFAULT_SPARSE_REPLAY_EVERY,
    private val entryOverheadBytes: Int = DEFAULT_ENTRY_OVERHEAD_BYTES,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
        require(maxBytes > 0L) { "maxBytes must be positive" }
        require(sparseReplayEvery > 0) { "sparseReplayEvery must be positive" }
        require(entryOverheadBytes >= 0) { "entryOverheadBytes must be non-negative" }
    }

    private data class DerivedKey(val cacheKey: String, val index: Int)

    private data class ManualKey(val scopeKey: String, val start: Long, val endExclusive: Long)

    private data class DerivedEntry(
        val text: String,
        val role: ParagraphRole,
        val sourceRange: SourceRange,
        val gapBefore: Int,
        val indentApplied: Boolean,
        val cost: Int,
    )

    private val derived = LinkedHashMap<DerivedKey, DerivedEntry>()
    private val manual = LinkedHashMap<ManualKey, String>()
    private var bytes = 0L
    private var hits = 0L
    private var misses = 0L
    private var rejected = 0

    fun stats(): ProjectionIndexStats = ProjectionIndexStats(
        entries = derived.size,
        bytes = bytes,
        hits = hits,
        misses = misses,
        rejected = rejected,
        maxEntries = maxEntries,
        maxBytes = maxBytes,
    )

    fun setManualCorrection(scopeKey: String, sourceRange: SourceRange, displayText: String) {
        require(scopeKey.isNotBlank()) { "Manual scope key must not be blank" }
        manual[ManualKey(scopeKey, sourceRange.start, sourceRange.endExclusive)] = displayText
    }

    fun manualCorrectionCount(): Int = manual.size

    fun clearManualCorrection(scopeKey: String, sourceRange: SourceRange): Boolean =
        manual.remove(ManualKey(scopeKey, sourceRange.start, sourceRange.endExclusive)) != null

    /** Discards only derived entries/statistics; manual corrections are preserved. */
    fun discardDerived() {
        derived.clear()
        bytes = 0L
        hits = 0L
        misses = 0L
        rejected = 0
    }

    fun resolve(
        cacheKey: String,
        scopeKey: String,
        lines: List<RawProjectionLine>,
        spec: BasicFormatSpec,
        simplifiedConversion: ((String) -> String)? = null,
    ): List<FormattedParagraph> {
        val base = BasicReadingFormatter.format(lines, spec)
        val result = ArrayList<FormattedParagraph>(base.size)
        for ((index, paragraph) in base.withIndex()) {
            val key = DerivedKey(cacheKey, index)
            val cached = derived[key]
            val formatted: FormattedParagraph
            if (cached != null) {
                hits += 1
                formatted = paragraph.copy(
                    text = cached.text,
                    role = cached.role,
                    sourceRange = cached.sourceRange,
                    gapBefore = cached.gapBefore,
                    indentApplied = cached.indentApplied,
                )
            } else {
                misses += 1
                val converted = if (simplifiedConversion != null) {
                    simplifiedConversion(paragraph.text)
                } else {
                    paragraph.text
                }
                formatted = if (converted == paragraph.text) paragraph else paragraph.copy(text = converted)
                if (isException(paragraph) || index % sparseReplayEvery == 0) {
                    putDerived(key, formatted, paragraph.text)
                }
            }
            val corrected = manual[ManualKey(scopeKey, formatted.sourceRange.start, formatted.sourceRange.endExclusive)]
            result += if (corrected != null) formatted.copy(text = corrected) else formatted
        }
        return result
    }

    private fun isException(paragraph: FormattedParagraph): Boolean =
        paragraph.role != ParagraphRole.Body ||
            paragraph.originalIndentChars != 2 ||
            paragraph.hiddenIndentChars != 2 ||
            paragraph.gapBefore != 0

    private fun putDerived(key: DerivedKey, formatted: FormattedParagraph, baseText: String) {
        if (derived.containsKey(key)) return
        val cost = entryOverheadBytes + maxOf(formatted.text.length, baseText.length) * 2
        if (derived.size >= maxEntries || bytes + cost > maxBytes) {
            rejected += 1
            return
        }
        derived[key] = DerivedEntry(
            text = formatted.text,
            role = formatted.role,
            sourceRange = formatted.sourceRange,
            gapBefore = formatted.gapBefore,
            indentApplied = formatted.indentApplied,
            cost = cost,
        )
        bytes += cost
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 65_536
        const val DEFAULT_MAX_BYTES = 2L * 1024L * 1024L
        const val DEFAULT_SPARSE_REPLAY_EVERY = 1024
        const val DEFAULT_ENTRY_OVERHEAD_BYTES = 64
    }
}
