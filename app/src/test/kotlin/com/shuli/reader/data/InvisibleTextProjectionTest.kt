package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F03 JVM contract: only NUL and non-display control characters are hidden in the reading
 * projection and counted with their source ranges. Protected semantic invisible characters
 * (ZWJ, ZWNJ, word joiner, zero-width space, soft hyphen, NBSP/narrow NBSP, internal BOM,
 * variation selectors, directional controls, replacement) are preserved with their source
 * ranges, and NBSP-like characters never become breakable spaces.
 */
class InvisibleTextProjectionTest {
    private fun String.hasCodePoint(cp: Int): Boolean {
        var i = 0
        while (i < length) {
            val current = codePointAt(i)
            if (current == cp) return true
            i += Character.charCount(current)
        }
        return false
    }

    @Test
    fun invisibleCharactersCarrySemantics() {
        val protectedKinds = linkedMapOf(
            0x200D to InvisibleClass.ZeroWidthJoiner,
            0x200C to InvisibleClass.ZeroWidthNonJoiner,
            0x2060 to InvisibleClass.WordJoiner,
            0x200B to InvisibleClass.ZeroWidthSpace,
            0x00A0 to InvisibleClass.NoBreakSpace,
            0x202F to InvisibleClass.NoBreakSpace,
            0x00AD to InvisibleClass.SoftHyphen,
            0xFEFF to InvisibleClass.InternalBom,
            0xFE0F to InvisibleClass.VariationSelector,
            0xE0100 to InvisibleClass.VariationSelector,
            0x200E to InvisibleClass.DirectionalControl,
            0x200F to InvisibleClass.DirectionalControl,
            0x202E to InvisibleClass.DirectionalControl,
            0x2066 to InvisibleClass.DirectionalControl,
            0x2069 to InvisibleClass.DirectionalControl,
            0x061C to InvisibleClass.DirectionalControl,
            0xFFFD to InvisibleClass.Replacement,
        )
        val hidden = listOf(0x0000, 0x0001, 0x0007, 0x001F, 0x007F, 0x0085, 0x009F)
        val source = buildString {
            append("甲")
            for (cp in protectedKinds.keys) appendCodePoint(cp)
            append("乙")
            for (cp in hidden) appendCodePoint(cp)
            append("丙")
        }
        val start = 100L
        val projection = InvisibleTextProjection.project(source, start)

        // NUL and non-display controls are hidden from the projection and counted with source ranges.
        val expectedText = buildString {
            append("甲")
            for (cp in protectedKinds.keys) appendCodePoint(cp)
            append("乙丙")
        }
        assertEquals(expectedText, projection.text)
        assertEquals(hidden.size, projection.totalHiddenControls)
        assertEquals(hidden.associateWith { 1 }, projection.hiddenControls)
        assertEquals(hidden.size, projection.hiddenControlRanges.size)
        for ((index, range) in projection.hiddenControlRanges.withIndex()) {
            val sourceOffset = source.indexOf(hidden[index].toChar())
            assertEquals(start + sourceOffset.toLong(), range.start)
            assertEquals(1L, range.length)
            assertEquals(hidden[index], source[sourceOffset].code)
        }
        val hiddenChars = hidden.map { it.toChar() }.toSet()
        for (cp in hidden) assertFalse(projection.text.contains(cp.toChar()))
        assertEquals(source.filterNot { it in hiddenChars }, projection.text)

        // Every protected character is kept, classified, and maps to its original source offset.
        assertEquals(protectedKinds.size, projection.protectedPositions.size)
        for ((cp, kind) in protectedKinds) {
            assertEquals(kind, InvisibleTextProjection.classify(cp))
            assertTrue("protected U+%X must be kept".format(cp), projection.text.hasCodePoint(cp))
            val position = projection.protectedPositions.first { it.codePoint == cp }
            assertEquals(kind, position.kind)
            assertEquals(cp, projection.text.codePointAt(position.projectedIndex))
            assertEquals(cp, source.codePointAt((position.sourceOffset - start).toInt()))
            assertEquals(position.sourceOffset, projection.sourceOffsetAt(position.projectedIndex))
        }
        // Replacement character U+FFFD and other special characters are preserved.
        assertTrue(projection.text.hasCodePoint(0xFFFD))

        // Mapping runs cover the projected text contiguously and map 1:1 to original source units.
        var expectedProjected = 0
        for (run in projection.runs) {
            assertEquals(expectedProjected, run.projectedStart)
            val projectedPart = projection.text.substring(run.projectedStart, run.projectedStart + run.length)
            val sourceFrom = (run.sourceStart - start).toInt()
            val sourcePart = source.substring(sourceFrom, sourceFrom + run.length)
            assertEquals(projectedPart, sourcePart)
            expectedProjected += run.length
        }
        assertEquals(projection.text.length, expectedProjected)
        assertEquals(start + source.length, projection.sourceOffsetAt(projection.text.length))

        // NBSP / narrow NBSP / word joiner are NOT turned into breakable spaces.
        for (cp in listOf(0x00A0, 0x202F, 0x2060)) {
            val position = projection.protectedPositions.first { it.codePoint == cp }
            assertEquals(cp, projection.text[position.projectedIndex].code)
            assertFalse(
                "must not break before U+%X".format(cp),
                InvisibleTextProjection.breakAllowedBefore(projection, position.projectedIndex),
            )
            assertFalse(
                "must not break after U+%X".format(cp),
                InvisibleTextProjection.breakAllowedBefore(projection, position.projectedIndex + 1),
            )
        }

        // Emoji ZWJ sequence survives and has no break inside; variation selector stays with base.
        val cluster = "👩\u200D🚀"
        val clusterProjection = InvisibleTextProjection.project(cluster)
        assertEquals(cluster, clusterProjection.text)
        assertEquals(0x200D, clusterProjection.protectedPositions.single().codePoint)
        val zwjIndex = cluster.indexOf('\u200D')
        assertFalse(InvisibleTextProjection.breakAllowedBefore(clusterProjection, zwjIndex))
        assertFalse(InvisibleTextProjection.breakAllowedBefore(clusterProjection, zwjIndex + 1))
        val variation = InvisibleTextProjection.project("A\uFE0FX")
        assertEquals("A\uFE0FX", variation.text)
        assertFalse(InvisibleTextProjection.breakAllowedBefore(variation, 1))

        // Normal CJK breaks are allowed; zero-width space and soft hyphen stay break opportunities.
        assertTrue(InvisibleTextProjection.breakAllowedBefore(InvisibleTextProjection.project("甲乙"), 1))
        assertTrue(InvisibleTextProjection.breakAllowedBefore(InvisibleTextProjection.project("A\u200BB"), 2))
        assertTrue(InvisibleTextProjection.breakAllowedBefore(InvisibleTextProjection.project("A\u00ADB"), 2))
    }
}
