package reader.layout

/** Hand-authored source-line labels for A02 and the later segmentation task. */
data class SourceLineLabel(
    val line: Int,
    val kind: String,
    val decision: String,
    val group: String?,
    val rawTitle: String?,
    val displayTitle: String?,
    val review: Boolean,
)

data class BoundaryDefect(val line: Int, val reason: String)

data class RealNovelLabel(
    val line: Int,
    val number: Int,
    val spacer: String,
    val group: String,
    val review: Boolean,
)

data class DraftBlock(
    val startLine: Int,
    val endLineExclusive: Int,
    val title: String,
    val kind: String,
    val headingLines: List<Int>,
    val review: Boolean = false,
)

fun parseShortNovelLabels(tsv: String): List<SourceLineLabel> = tsv.lineSequence()
    .map { it.removeSuffix("\r") }
    .filter { it.isNotBlank() && !it.startsWith("#") }
    .map { row ->
        val cols = row.split('\t')
        require(cols.size == 7) { "Bad annotation row: $row" }
        SourceLineLabel(
            line = cols[0].toInt(),
            kind = cols[1],
            decision = cols[2],
            group = cols[3].ifBlank { null },
            rawTitle = cols[4].ifBlank { null },
            displayTitle = cols[5].ifBlank { null },
            review = cols[6].toBooleanStrict(),
        )
    }
    .sortedBy { it.line }
    .toList()

fun parseRealNovelLabels(tsv: String): List<RealNovelLabel> = tsv.lineSequence()
    .map { it.removeSuffix("\r") }
    .filter { it.isNotBlank() && !it.startsWith("#") }
    .map { row ->
        val cols = row.split('\t')
        require(cols.size == 7) { "Bad real-book annotation row: $row" }
        RealNovelLabel(
            line = cols[0].toInt(),
            number = cols[1].toInt(),
            spacer = cols[2],
            group = cols[4],
            review = cols[5].toBooleanStrict(),
        )
    }
    .sortedBy { it.line }
    .toList()

fun auditAnnotatedDraft(labels: List<SourceLineLabel>, blocks: List<DraftBlock>): List<BoundaryDefect> {
    val byLine = labels.associateBy { it.line }
    val maxLine = labels.maxOfOrNull { it.line } ?: 0
    val defects = LinkedHashSet<BoundaryDefect>()
    val coverage = IntArray(maxLine + 2)
    for (block in blocks) {
        if (block.startLine < 1 || block.endLineExclusive > maxLine + 1 || block.startLine >= block.endLineExclusive) {
            defects.add(BoundaryDefect(block.startLine.coerceAtLeast(1), "Invalid block range"))
            continue
        }
        for (line in block.startLine until block.endLineExclusive) coverage[line]++
    }
    for (line in 1..maxLine) {
        if (coverage[line] == 0) defects.add(BoundaryDefect(line, "Source line not covered by any block"))
        if (coverage[line] > 1) defects.add(BoundaryDefect(line, "Source line covered by multiple blocks"))
    }

    val expectedGroups = labels.filter { it.decision == "heading" }
        .groupBy { checkNotNull(it.group) { "Heading line ${it.line} has no group" } }
    val expectedByLine = expectedGroups.values.flatten().associateBy { it.line }
    val recognizedHeadings = HashSet<Int>()

    for (block in blocks) {
        val referenced = block.headingLines.distinct()
        val valid = ArrayList<SourceLineLabel>()
        for (line in referenced) {
            val label = byLine[line]
            if (label == null || label.decision != "heading" || label.group == null) {
                defects.add(BoundaryDefect(line, "Non-heading source line promoted to heading"))
            } else {
                valid.add(label)
                recognizedHeadings.add(line)
            }
        }
        val groups = valid.mapNotNull { it.group }.distinct()
        if (groups.size > 1) {
            val primary = groups.minBy { gid ->
                expectedGroups.getValue(gid).minOf { it.line }
            }
            val extra = valid.filter { it.group != primary }.minOfOrNull { it.line }
            defects.add(BoundaryDefect(extra ?: referenced.last(), "Distinct heading groups merged into one block"))
        } else if (groups.size == 1) {
            val gid = groups.single()
            val expected = expectedGroups.getValue(gid)
            val expectedLines = expected.map { it.line }.toSet()
            val actualLines = valid.map { it.line }.toSet()
            val missing = expectedLines - actualLines
            if (missing.isNotEmpty()) {
                defects.add(BoundaryDefect(missing.min(), "Heading group missing or split: $gid"))
            }
            val extra = actualLines - expectedLines
            if (extra.isNotEmpty()) {
                defects.add(BoundaryDefect(extra.min(), "Unexpected heading lines in group $gid"))
            }
            val expectedTitle = expected.first().displayTitle
            if (block.title != expectedTitle) {
                defects.add(BoundaryDefect(referenced.first(), "Display title mismatch for $gid: ${block.title}"))
            }
        }
    }
    for (line in expectedByLine.keys) {
        if (line !in recognizedHeadings) {
            defects.add(BoundaryDefect(line, "Expected heading was not recognized"))
        }
    }
    return defects.sortedWith(compareBy<BoundaryDefect> { it.line }.thenBy { it.reason })
}
