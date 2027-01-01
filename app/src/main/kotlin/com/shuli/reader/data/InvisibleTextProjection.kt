package com.shuli.reader.data

import reader.layout.SourceRange

enum class InvisibleClass {
    Visible,
    ZeroWidthJoiner,
    ZeroWidthNonJoiner,
    WordJoiner,
    ZeroWidthSpace,
    NoBreakSpace,
    SoftHyphen,
    InternalBom,
    VariationSelector,
    DirectionalControl,
    Replacement,
    ControlNonDisplay,
}

data class ProjectedRun(
    val projectedStart: Int,
    val sourceStart: Long,
    val length: Int,
)

data class ProtectedPosition(
    val projectedIndex: Int,
    val sourceOffset: Long,
    val codePoint: Int,
    val kind: InvisibleClass,
)

data class InvisibleProjection(
    val text: String,
    val runs: List<ProjectedRun>,
    val hiddenControls: Map<Int, Int>,
    val hiddenControlRanges: List<SourceRange>,
    val protectedPositions: List<ProtectedPosition>,
    val totalHiddenControls: Int,
    val sourceEndOffset: Long,
) {
    /** Maps a projected UTF-16 offset (including end) back to the original source offset. */
    fun sourceOffsetAt(projectedIndex: Int): Long {
        require(projectedIndex in 0..text.length) {
            "Projected offset $projectedIndex outside 0..${text.length}"
        }
        if (projectedIndex == text.length) return sourceEndOffset
        var low = 0
        var high = runs.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val run = runs[mid]
            when {
                projectedIndex < run.projectedStart -> high = mid - 1
                projectedIndex >= run.projectedStart + run.length -> low = mid + 1
                else -> return run.sourceStart + (projectedIndex - run.projectedStart)
            }
        }
        throw IllegalStateException("No projected run covers offset $projectedIndex")
    }
}

/**
 * F03 invisible-character classification and projection. NUL and non-display C0/C1/DEL
 * controls are hidden ONLY in the projection and counted with their source ranges. All
 * semantic invisible characters (ZWJ, ZWNJ, word joiner, zero-width space, soft hyphen,
 * NBSP/narrow NBSP, internal BOM, variation selectors, directional controls, replacement
 * character) are preserved with their original source ranges, and NBSP-like characters never
 * become breakable spaces.
 */
object InvisibleTextProjection {
    fun classify(codePoint: Int): InvisibleClass = when {
        codePoint == 0x200D -> InvisibleClass.ZeroWidthJoiner
        codePoint == 0x200C -> InvisibleClass.ZeroWidthNonJoiner
        codePoint == 0x2060 -> InvisibleClass.WordJoiner
        codePoint == 0x200B -> InvisibleClass.ZeroWidthSpace
        codePoint == 0x00A0 || codePoint == 0x202F -> InvisibleClass.NoBreakSpace
        codePoint == 0x00AD -> InvisibleClass.SoftHyphen
        codePoint == 0xFEFF -> InvisibleClass.InternalBom
        codePoint in 0xFE00..0xFE0F || codePoint in 0xE0100..0xE01EF -> InvisibleClass.VariationSelector
        codePoint == 0x200E || codePoint == 0x200F || codePoint in 0x202A..0x202E ||
            codePoint in 0x2066..0x2069 || codePoint == 0x061C -> InvisibleClass.DirectionalControl
        codePoint == 0xFFFD -> InvisibleClass.Replacement
        isNonDisplayControl(codePoint) -> InvisibleClass.ControlNonDisplay
        else -> InvisibleClass.Visible
    }

    fun isNonDisplayControl(codePoint: Int): Boolean =
        codePoint == 0x0000 ||
            (codePoint in 0x01..0x1F && codePoint != 0x09 && codePoint != 0x0A && codePoint != 0x0D) ||
            codePoint == 0x7F || codePoint in 0x80..0x9F

    fun project(source: String, sourceStart: Long = 0L): InvisibleProjection {
        val out = StringBuilder(source.length)
        val runs = ArrayList<ProjectedRun>()
        val hidden = LinkedHashMap<Int, Int>()
        val hiddenRanges = ArrayList<SourceRange>()
        val protectedPositions = ArrayList<ProtectedPosition>()
        var projectedLength = 0
        var runProjectedStart = -1
        var runSourceStart = -1L
        var runLength = 0
        var totalHidden = 0

        fun flushRun() {
            if (runLength > 0) {
                runs += ProjectedRun(runProjectedStart, runSourceStart, runLength)
                runLength = 0
            }
        }

        var i = 0
        while (i < source.length) {
            val cp = source.codePointAt(i)
            val charCount = Character.charCount(cp)
            val kind = classify(cp)
            if (kind == InvisibleClass.ControlNonDisplay) {
                flushRun()
                hidden[cp] = (hidden[cp] ?: 0) + 1
                totalHidden += 1
                hiddenRanges += SourceRange(sourceStart + i, sourceStart + i + charCount)
            } else {
                if (runLength == 0) {
                    runProjectedStart = projectedLength
                    runSourceStart = sourceStart + i
                }
                out.append(source, i, i + charCount)
                runLength += charCount
                projectedLength += charCount
                if (kind != InvisibleClass.Visible) {
                    protectedPositions += ProtectedPosition(
                        projectedIndex = projectedLength - charCount,
                        sourceOffset = sourceStart + i,
                        codePoint = cp,
                        kind = kind,
                    )
                }
            }
            i += charCount
        }
        flushRun()
        return InvisibleProjection(
            text = out.toString(),
            runs = runs,
            hiddenControls = hidden,
            hiddenControlRanges = hiddenRanges,
            protectedPositions = protectedPositions,
            totalHiddenControls = totalHidden,
            sourceEndOffset = sourceStart + source.length,
        )
    }

    /**
     * False when a line break would split a semantic cluster or turn an NBSP/word-joiner into
     * a breakable space. Zero-width space and soft hyphen remain break opportunities.
     */
    fun breakAllowedBefore(projection: InvisibleProjection, projectedIndex: Int): Boolean {
        val text = projection.text
        if (projectedIndex <= 0 || projectedIndex >= text.length) return true
        val prevCp = text.codePointBefore(projectedIndex)
        val nextCp = text.codePointAt(projectedIndex)
        val prevKind = classify(prevCp)
        val nextKind = classify(nextCp)
        if (prevKind == InvisibleClass.NoBreakSpace || nextKind == InvisibleClass.NoBreakSpace) return false
        if (prevKind == InvisibleClass.WordJoiner || nextKind == InvisibleClass.WordJoiner) return false
        if (prevKind == InvisibleClass.ZeroWidthJoiner || nextKind == InvisibleClass.ZeroWidthJoiner) return false
        if (nextKind == InvisibleClass.VariationSelector) return false
        val prevChar = text[projectedIndex - 1]
        val nextChar = text[projectedIndex]
        if (prevChar.isHighSurrogate() || nextChar.isLowSurrogate()) return false
        val type = Character.getType(nextCp)
        if (type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
        ) return false
        return true
    }
}
