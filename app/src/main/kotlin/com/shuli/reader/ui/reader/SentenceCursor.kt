package com.shuli.reader.ui.reader

/** One bounded speech batch with its original UTF-16 source span. */
data class SentenceBatch(
    val text: String,
    val sourceStart: Long,
    val sourceEndExclusive: Long,
    val completedSentence: Boolean,
    val degradedOverlongCluster: Boolean,
)

data class SentenceCursorStats(
    val batchCount: Int,
    val peakBufferedChars: Int,
    val maxBatchChars: Int,
    val degradedOverlongClusters: Int,
    val totalChars: Long,
)

/**
 * T01 bounded sentence cursor. Text is appended in chunks; the cursor retains only the current
 * unfinished batch (bounded by [maxChars] plus a small lookahead for closing quotes), emits
 * [SentenceBatch]es through [onBatch], and never builds a whole-paragraph String or a
 * whole-chapter sentence list. Sentence punctuation (。！？!?) ends a batch only after following
 * closing quotes/brackets have been consumed, including when the quote is in the next chunk.
 * Long unpunctuated text is cut at grapheme boundaries (combining marks, variation selectors,
 * ZWJ sequences, regional-indicator pairs, keycap sequences and emoji modifiers stay together).
 * A single cluster longer than [maxChars] is emitted alone as an explicit degraded batch.
 */
class SentenceCursor(
    val maxChars: Int = 256,
    startSourceOffset: Long = 0L,
    private val onBatch: (SentenceBatch) -> Unit,
) {
    init {
        require(maxChars >= 1) { "maxChars must be positive" }
        require(startSourceOffset >= 0L) { "source offset must be non-negative" }
    }

    private val buffer = StringBuilder()
    private var bufferSourceStart: Long = startSourceOffset
    private var nextSourceOffset: Long = startSourceOffset
    private var pendingHigh: Char? = null
    private var sentenceEnded = false
    private var started = false
    private var finished = false
    private var batches = 0
    private var peakBuffered = 0
    private var maxBatch = 0
    private var degraded = 0
    private var totalChars = 0L

    val sourceOffset: Long get() = nextSourceOffset

    fun append(chunk: CharSequence) {
        check(!finished) { "append after finish" }
        if (!started) {
            started = true
            bufferSourceStart = nextSourceOffset
        }
        var i = 0
        while (i < chunk.length) {
            val c = chunk[i]
            val held = pendingHigh
            if (held != null) {
                pendingHigh = null
                if (c in '\uDC00'..'\uDFFF') {
                    val cp = Character.toCodePoint(held, c)
                    processCodePoint(cp, 2)
                    i++
                    continue
                }
                processCodePoint(held.code, 1)
            }
            if (c in '\uD800'..'\uDBFF') {
                if (i + 1 < chunk.length) {
                    val lo = chunk[i + 1]
                    if (lo in '\uDC00'..'\uDFFF') {
                        processCodePoint(Character.toCodePoint(c, lo), 2)
                        i += 2
                        continue
                    }
                } else {
                    pendingHigh = c
                    i++
                    continue
                }
            }
            processCodePoint(c.code, 1)
            i++
        }
    }

    fun finish() {
        check(!finished) { "finish already called" }
        finished = true
        pendingHigh?.let {
            pendingHigh = null
            processCodePoint(it.code, 1)
        }
        if (buffer.isNotEmpty()) {
            val oneLongCluster = buffer.length > maxChars && clusterBoundaries(buffer).size <= 2
            flush(buffer.length, sentenceEnded, degradedOverlong = oneLongCluster)
        }
        sentenceEnded = false
    }

    fun stats(): SentenceCursorStats = SentenceCursorStats(
        batchCount = batches,
        peakBufferedChars = peakBuffered,
        maxBatchChars = maxBatch,
        degradedOverlongClusters = degraded,
        totalChars = totalChars,
    )

    private fun processCodePoint(cp: Int, len: Int, allowFlush: Boolean = true) {
        if (allowFlush && sentenceEnded && !isClosingPunctuation(cp)) {
            if (!flush(buffer.length, completed = true, degradedOverlong = false)) return
            sentenceEnded = false
        }
        appendChars(cp, len)
        if (isSentenceTerminator(cp)) sentenceEnded = true
        if (buffer.length > peakBuffered) peakBuffered = buffer.length
        if (allowFlush) enforceBound()
    }

    private fun appendChars(cp: Int, len: Int) {
        if (cp <= 0xFFFF) {
            buffer.append(cp.toChar())
        } else {
            buffer.append(Character.highSurrogate(cp))
            buffer.append(Character.lowSurrogate(cp))
        }
        nextSourceOffset += len
    }

    private fun enforceBound() {
        if (!sentenceEnded) {
            if (buffer.length > maxChars) {
                val cut = safeCutBeforeEnd(buffer, maxChars)
                if (cut.first > 0) {
                    flush(cut.first, completed = false, degradedOverlong = cut.second)
                }
            }
        } else if (buffer.length > maxChars + MAX_CLOSER_LOOKAHEAD) {
            // Defensive bound for absurdly long closing runs; keep the terminator with the first
            // safe grapheme boundary chunk instead of unbounded buffering.
            val cut = safeCutBeforeEnd(buffer, maxChars + MAX_CLOSER_LOOKAHEAD)
            if (cut.first > 0) flush(cut.first, completed = false, degradedOverlong = cut.second)
        }
    }

    /**
     * Returns (cut, overlongCluster). [cut] is always a grapheme boundary < buffer.length so at
     * least one cluster remains pending for possible combining marks from the next chunk. When
     * the first cluster itself is wider than [limit], the whole first cluster is cut alone and
     * marked degraded.
     */
    private fun safeCutBeforeEnd(buf: CharSequence, limit: Int): Pair<Int, Boolean> {
        val boundaries = clusterBoundaries(buf)
        // With only one cluster in the buffer we cannot know whether more combining marks or
        // ZWJ continuations will arrive in the next chunk; wait for finish (or a second cluster)
        // instead of splitting the cluster now.
        if (boundaries.size < 3) return 0 to false
        var best = 0
        for (i in 1 until boundaries.size - 1) {
            val b = boundaries[i]
            if (b <= limit && b > best) best = b
        }
        if (best > 0) return best to false
        // First cluster is longer than limit; emit it alone if it is complete (a following
        // cluster boundary exists beyond the first cluster end).
        val firstEnd = boundaries[1]
        return firstEnd to true
    }

    private fun flush(cut: Int, completed: Boolean, degradedOverlong: Boolean): Boolean {
        if (cut <= 0) return false
        val n = minOf(cut, buffer.length)
        if (n == 0) return false
        val text = buffer.substring(0, n)
        val batch = SentenceBatch(
            text = text,
            sourceStart = bufferSourceStart,
            sourceEndExclusive = bufferSourceStart + n,
            completedSentence = completed,
            degradedOverlongCluster = degradedOverlong,
        )
        buffer.delete(0, n)
        bufferSourceStart += n
        batches++
        totalChars += n
        if (n > maxBatch) maxBatch = n
        if (degradedOverlong) degraded++
        onBatch(batch)
        if (buffer.isNotEmpty() && buffer.length > peakBuffered) peakBuffered = buffer.length
        return true
    }

    private fun isSentenceTerminator(cp: Int): Boolean =
        cp == '。'.code || cp == '！'.code || cp == '？'.code || cp == '!'.code || cp == '?'.code ||
            cp == '؛'.code || cp == ';'.code

    private fun isClosingPunctuation(cp: Int): Boolean =
        cp in setOf(
            '”'.code, '’'.code, '」'.code, '』'.code, '）'.code, '】'.code, '》'.code, '〉'.code,
            '〕'.code, '〗'.code, '〙'.code, '〛'.code, '"'.code, '\''.code, ')'.code, ']'.code,
            '}'.code, '…'.code, '—'.code, '～'.code, '~'.code, '·'.code,
        )

    private companion object {
        const val MAX_CLOSER_LOOKAHEAD = 24
        fun isExtend(cp: Int): Boolean {
            if (cp == 0x200D || cp == 0x200C) return true
            if (cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF) return true
            if (cp in 0x1F3FB..0x1F3FF || cp in 0xE0020..0xE007F) return true
            val type = Character.getType(cp)
            return type == Character.NON_SPACING_MARK.toInt() ||
                type == Character.COMBINING_SPACING_MARK.toInt() ||
                type == Character.ENCLOSING_MARK.toInt()
        }
        fun isRegionalIndicator(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF

        /**
         * UTF-16 offsets that are grapheme cluster boundaries, including 0 and buffer end.
         * Mirrors the L03 rules for combining marks, variation selectors, ZWJ sequences,
         * regional-indicator pairs and keycap/emoji modifiers.
         */
        fun clusterBoundaries(buf: CharSequence): IntArray {
            val cps = ArrayList<Int>()
            val offs = ArrayList<Int>()
            var i = 0
            while (i < buf.length) {
                val cp = Character.codePointAt(buf, i)
                cps += cp
                offs += i
                i += Character.charCount(cp)
            }
            if (cps.isEmpty()) return intArrayOf(0)
            val out = ArrayList<Int>(cps.size + 1)
            out += 0
            for (idx in 1 until cps.size) {
                val prev = cps[idx - 1]
                val cur = cps[idx]
                var boundary = true
                if (prev == 0x200D) boundary = false
                if (isExtend(cur)) boundary = false
                if (boundary && isRegionalIndicator(prev) && isRegionalIndicator(cur)) {
                    var count = 0
                    var j = idx - 1
                    while (j >= 0 && isRegionalIndicator(cps[j])) {
                        count++
                        j--
                    }
                    if (count % 2 == 1) boundary = false
                }
                if (boundary) out += offs[idx]
            }
            out += buf.length
            return out.toIntArray()
        }
    }
}
