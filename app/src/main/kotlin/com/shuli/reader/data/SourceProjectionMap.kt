package com.shuli.reader.data

import reader.layout.AnchorAffinity
import reader.layout.SourceRange

data class ProjectedRange(val start: Int, val endExclusive: Int) {
    init {
        require(start >= 0) { "Projected range start must be non-negative: $start" }
        require(endExclusive >= start) { "Projected range end must not precede start" }
    }

    val length: Int get() = endExclusive - start
}

enum class RangeKind {
    Visible,
    InsertedIndent,
    HiddenIndent,
    HiddenControl,
    CollapsedBlank,
    Replacement,
}

data class MappingRun(
    val projectedStart: Int,
    val projectedEndExclusive: Int,
    val sourceStart: Long,
    val sourceEndExclusive: Long,
    val kind: RangeKind,
    val affinity: AnchorAffinity = AnchorAffinity.After,
) {
    init {
        require(projectedEndExclusive >= projectedStart) { "Invalid projected run range" }
        require(sourceEndExclusive >= sourceStart) { "Invalid source run range" }
    }

    val projectedLength: Int get() = projectedEndExclusive - projectedStart
    val sourceLength: Long get() = sourceEndExclusive - sourceStart
}

sealed interface MappingOp

data class CopyVisible(val sourceStart: Long, val length: Int) : MappingOp

data class HideSource(
    val sourceStart: Long,
    val length: Int,
    val kind: RangeKind,
    val affinity: AnchorAffinity = AnchorAffinity.After,
) : MappingOp

data class InsertDisplay(
    val text: String,
    val sourceBoundary: Long,
    val affinity: AnchorAffinity = AnchorAffinity.After,
    val kind: RangeKind = RangeKind.InsertedIndent,
) : MappingOp

data class ReplaceSource(
    val sourceStart: Long,
    val length: Int,
    val displayText: String,
) : MappingOp

data class CollapseBlank(
    val sourceStart: Long,
    val length: Int,
    val affinity: AnchorAffinity = AnchorAffinity.After,
) : MappingOp

/**
 * F04 bidirectional source/projection range map. Runs are ordered and monotonic in both
 * coordinates. Visible runs are 1:1 code-unit maps; replacement runs are many-to-one groups
 * whose whole projected range maps back to the full source range; hidden indentation,
 * hidden control characters and collapsed blank runs have empty projected ranges that snap
 * to the nearest visible boundary; inserted display indentation has an empty source range at
 * a boundary with its affinity recorded. Coverage of the source is complete, and every
 * visible projected slice maps back to exactly its source range.
 */
class SourceProjectionMap internal constructor(
    val projectedText: String,
    val runs: List<MappingRun>,
    val sourceStart: Long,
    val sourceEndExclusive: Long,
) {
    fun runsOfKind(kind: RangeKind): List<MappingRun> = runs.filter { it.kind == kind }

    /** Maps a projected UTF-16 offset to the original source offset. */
    fun sourceOffsetForProjected(projectedOffset: Int, affinity: AnchorAffinity = AnchorAffinity.After): Long {
        require(projectedOffset in 0..projectedText.length) {
            "Projected offset $projectedOffset outside 0..${projectedText.length}"
        }
        if (projectedText.isEmpty()) return sourceStart
        if (projectedOffset == 0) {
            return if (affinity == AnchorAffinity.Before) {
                sourceStart
            } else {
                runs.firstOrNull { it.projectedLength > 0 }?.sourceStart ?: sourceStart
            }
        }
        if (projectedOffset == projectedText.length) {
            return if (affinity == AnchorAffinity.After) {
                sourceEndExclusive
            } else {
                runs.lastOrNull { it.projectedLength > 0 }?.sourceEndExclusive ?: sourceEndExclusive
            }
        }
        val inside = runs.firstOrNull {
            it.projectedLength > 0 && projectedOffset > it.projectedStart && projectedOffset < it.projectedEndExclusive
        }
        if (inside != null) return mapProjectedInside(inside, projectedOffset)
        if (affinity == AnchorAffinity.Before) {
            val previous = runs.lastOrNull { it.projectedLength > 0 && it.projectedEndExclusive == projectedOffset }
            return previous?.sourceEndExclusive ?: sourceStart
        }
        val next = runs.firstOrNull { it.projectedLength > 0 && it.projectedStart == projectedOffset }
        return next?.sourceStart ?: sourceEndExclusive
    }

    private fun mapProjectedInside(run: MappingRun, offset: Int): Long = when (run.kind) {
        RangeKind.Visible -> run.sourceStart + (offset - run.projectedStart).toLong()
        RangeKind.InsertedIndent -> run.sourceStart
        RangeKind.Replacement -> {
            val fraction = (offset - run.projectedStart).toLong()
            run.sourceStart + (fraction * run.sourceLength) / run.projectedLength.toLong()
        }
        else -> run.sourceStart
    }

    /** Maps an original source UTF-16 offset to a projected offset (or insertion point). */
    fun projectedOffsetForSource(sourceOffset: Long, affinity: AnchorAffinity = AnchorAffinity.After): Int {
        require(sourceOffset in sourceStart..sourceEndExclusive) {
            "Source offset $sourceOffset outside $sourceStart..$sourceEndExclusive"
        }
        if (sourceOffset == sourceEndExclusive && affinity == AnchorAffinity.After) return projectedText.length
        val inside = runs.firstOrNull {
            it.sourceLength > 0 && sourceOffset > it.sourceStart && sourceOffset < it.sourceEndExclusive
        }
        if (inside != null) return mapSourceInside(inside, sourceOffset)
        if (affinity == AnchorAffinity.Before) {
            val previous = runs.lastOrNull { it.sourceLength > 0 && it.sourceEndExclusive == sourceOffset }
            if (previous != null) return previous.projectedEndExclusive
            val previousAny = runs.lastOrNull { it.sourceEndExclusive == sourceOffset && it.projectedLength > 0 }
            return previousAny?.projectedEndExclusive ?: 0
        }
        val next = runs.firstOrNull { it.sourceLength > 0 && it.sourceStart == sourceOffset }
        if (next != null) return next.projectedStart
        val nextAny = runs.firstOrNull { it.sourceStart == sourceOffset && it.projectedLength > 0 }
        return nextAny?.projectedStart ?: projectedText.length
    }

    private fun mapSourceInside(run: MappingRun, offset: Long): Int = when (run.kind) {
        RangeKind.Visible -> run.projectedStart + (offset - run.sourceStart).toInt()
        RangeKind.Replacement -> {
            val fraction = offset - run.sourceStart
            run.projectedStart + ((fraction * run.projectedLength) / run.sourceLength).toInt()
        }
        else -> run.projectedStart
    }

    /** Maps a source range to the projected span it covers (hidden-only range -> empty span). */
    fun projectedRangeFor(source: SourceRange): ProjectedRange {
        require(source.start >= sourceStart && source.endExclusive <= sourceEndExclusive) {
            "Source range ${source.start}..${source.endExclusive} outside $sourceStart..$sourceEndExclusive"
        }
        val start = projectedOffsetForSource(source.start, AnchorAffinity.After)
        val end = projectedOffsetForSource(source.endExclusive, AnchorAffinity.Before)
        return ProjectedRange(start, maxOf(start, end))
    }

    /** Maps a projected range back to source; a whole replacement group maps to all its source. */
    fun sourceRangeFor(projected: ProjectedRange): SourceRange {
        require(projected.start >= 0 && projected.endExclusive <= projectedText.length) {
            "Projected range ${projected.start}..${projected.endExclusive} outside 0..${projectedText.length}"
        }
        val start = sourceOffsetForProjected(projected.start, AnchorAffinity.After)
        val end = sourceOffsetForProjected(projected.endExclusive, AnchorAffinity.Before)
        return SourceRange(start, maxOf(start, end))
    }

    /** Affinity of an inserted display range at [projectedOffset] (After when not inserted). */
    fun sourceAffinityForProjected(
        projectedOffset: Int,
        affinity: AnchorAffinity = AnchorAffinity.After,
    ): AnchorAffinity {
        val inserted = runs.firstOrNull {
            it.kind == RangeKind.InsertedIndent &&
                it.projectedLength > 0 &&
                projectedOffset >= it.projectedStart &&
                projectedOffset < it.projectedEndExclusive
        }
        return inserted?.affinity ?: affinity
    }
}

object SourceProjectionMapBuilder {
    fun build(source: String, sourceStart: Long, ops: List<MappingOp>): SourceProjectionMap {
        val projected = StringBuilder()
        val runs = ArrayList<MappingRun>()
        var cursor = sourceStart
        val sourceEnd = sourceStart + source.length
        for (op in ops) {
            when (op) {
                is CopyVisible -> {
                    require(op.length >= 0) { "CopyVisible length must be non-negative" }
                    require(op.sourceStart == cursor) {
                        "Mapping ops must cover the source in order: expected $cursor, got ${op.sourceStart}"
                    }
                    require(op.sourceStart + op.length <= sourceEnd) { "CopyVisible exceeds source end" }
                    val from = (op.sourceStart - sourceStart).toInt()
                    val projectedStart = projected.length
                    projected.append(source, from, from + op.length)
                    runs += MappingRun(
                        projectedStart, projected.length, op.sourceStart, op.sourceStart + op.length, RangeKind.Visible,
                    )
                    cursor += op.length
                }
                is ReplaceSource -> {
                    require(op.length > 0 && op.displayText.isNotEmpty()) { "Replacement must be non-empty" }
                    require(op.sourceStart == cursor) {
                        "Mapping ops must cover the source in order: expected $cursor, got ${op.sourceStart}"
                    }
                    require(op.sourceStart + op.length <= sourceEnd) { "Replacement exceeds source end" }
                    val projectedStart = projected.length
                    projected.append(op.displayText)
                    runs += MappingRun(
                        projectedStart, projected.length, op.sourceStart, op.sourceStart + op.length, RangeKind.Replacement,
                    )
                    cursor += op.length
                }
                is HideSource -> {
                    require(op.length > 0) { "Hidden range must be non-empty" }
                    require(op.kind == RangeKind.HiddenIndent || op.kind == RangeKind.HiddenControl) {
                        "HideSource kind must be HiddenIndent or HiddenControl"
                    }
                    require(op.sourceStart == cursor) {
                        "Mapping ops must cover the source in order: expected $cursor, got ${op.sourceStart}"
                    }
                    require(op.sourceStart + op.length <= sourceEnd) { "Hidden range exceeds source end" }
                    runs += MappingRun(
                        projected.length, projected.length, op.sourceStart, op.sourceStart + op.length, op.kind, op.affinity,
                    )
                    cursor += op.length
                }
                is CollapseBlank -> {
                    require(op.length > 0) { "Collapsed range must be non-empty" }
                    require(op.sourceStart == cursor) {
                        "Mapping ops must cover the source in order: expected $cursor, got ${op.sourceStart}"
                    }
                    require(op.sourceStart + op.length <= sourceEnd) { "Collapsed range exceeds source end" }
                    runs += MappingRun(
                        projected.length, projected.length, op.sourceStart, op.sourceStart + op.length,
                        RangeKind.CollapsedBlank, op.affinity,
                    )
                    cursor += op.length
                }
                is InsertDisplay -> {
                    require(op.text.isNotEmpty()) { "Inserted display text must be non-empty" }
                    require(op.kind == RangeKind.InsertedIndent) { "Only inserted indent is supported" }
                    require(op.sourceBoundary == cursor) {
                        "Inserted display must sit at the current source boundary: expected $cursor, got ${op.sourceBoundary}"
                    }
                    val projectedStart = projected.length
                    projected.append(op.text)
                    runs += MappingRun(
                        projectedStart, projected.length, op.sourceBoundary, op.sourceBoundary, op.kind, op.affinity,
                    )
                }
            }
        }
        require(cursor == sourceEnd) {
            "Mapping ops covered [$sourceStart,$cursor) but the source ends at $sourceEnd"
        }
        return SourceProjectionMap(projected.toString(), runs, sourceStart, sourceEnd)
    }
}
