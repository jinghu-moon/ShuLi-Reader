package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.SourceRange

/**
 * C04 JVM contract: a no-TOC decision waits for the sealed scan; a late heading wins over
 * early zero hits; only a sealed zero-heading book may choose whole-book or explicit sections;
 * section cuts prefer paragraph end, then sentence end, then a safe grapheme boundary and
 * never alter the original text. Virtual sections are not exported.
 */
class TocFallbackTest {

    @Test
    fun noTocDecisionWaitsForSeal() {
        val noPunctuation35k = "甲".repeat(35_000)

        // Early zero hits are not a decision yet, even when the user already asked for sections.
        val early = NoTocFallback.decide(
            headingsFound = 0,
            sealed = false,
            textLength = 35_000L,
            requestedMode = NoTocMode.Sections,
            sectionTargetChars = 10_000,
            text = noPunctuation35k,
        )
        assertFalse("an early zero-hit scan must not decide no-TOC", early.decided)
        assertNull(early.mode)
        assertTrue(early.sections.isEmpty())

        // A heading appearing in the second half wins; there is no fallback sectioning.
        val lateHeading = NoTocFallback.decide(
            headingsFound = 1,
            sealed = true,
            textLength = 35_000L,
            requestedMode = NoTocMode.Sections,
            text = noPunctuation35k,
        )
        assertTrue(lateHeading.decided)
        assertNull("real headings win over any fallback", lateHeading.mode)
        assertTrue(lateHeading.sections.isEmpty())
        assertTrue("explicitly replacing an existing TOC must prompt first", lateHeading.replacingExistingTocRequiresConfirmation)
        assertFalse(
            NoTocFallback.decide(1, true, 35_000L).replacingExistingTocRequiresConfirmation,
        )

        // After sealing with zero headings, the default automatic choice is the whole book.
        val sealedWhole = NoTocFallback.decide(
            headingsFound = 0,
            sealed = true,
            textLength = 35_000L,
            requestedMode = null,
            text = noPunctuation35k,
        )
        assertTrue(sealedWhole.decided)
        assertEquals(NoTocMode.WholeBook, sealedWhole.mode)
        assertTrue(sealedWhole.sections.isEmpty())

        // Explicit 10,000-char sections for a sealed 35k book without punctuation: four virtual sections.
        val sealedSections = NoTocFallback.decide(
            headingsFound = 0,
            sealed = true,
            textLength = 35_000L,
            requestedMode = NoTocMode.Sections,
            sectionTargetChars = 10_000,
            text = noPunctuation35k,
        )
        assertTrue(sealedSections.decided)
        assertEquals(NoTocMode.Sections, sealedSections.mode)
        assertEquals(4, sealedSections.sections.size)
        assertEquals(listOf(10_000L, 10_000L, 10_000L, 5_000L), sealedSections.sections.map { it.range.length })
        assertEquals(35_000L, sealedSections.sections.sumOf { it.range.length })
        assertEquals(listOf(0, 1, 2, 3), sealedSections.sections.map { it.index })
        for (section in sealedSections.sections) {
            assertTrue("fallback section is virtual", section.virtual)
            assertFalse("virtual sections must not enter export", section.exported)
        }
        assertEquals(0L, sealedSections.sections.first().range.start)
        assertEquals(35_000L, sealedSections.sections.last().range.endExclusive)
        for (i in 1 until sealedSections.sections.size) {
            assertEquals(sealedSections.sections[i - 1].range.endExclusive, sealedSections.sections[i].range.start)
        }
        assertEquals(35_000, noPunctuation35k.length) // original length unchanged

        // A 60k single paragraph without punctuation: six 10k sections, length preserved.
        val single60k = "乙".repeat(60_000)
        val sections60k = NoTocFallback.planSections(single60k, targetChars = 10_000)
        assertEquals(6, sections60k.size)
        assertTrue(sections60k.all { it.range.length == 10_000L && it.virtual && !it.exported })
        assertEquals(60_000L, sections60k.sumOf { it.range.length })
        assertEquals(60_000L, sections60k.last().range.endExclusive)
    }

    @Test
    fun fallbackSectionsPreferParagraphThenSentenceThenSafeGraphemeBoundary() {
        // Paragraph end (newline at index 8) wins over a later grapheme cut at 10.
        val paragraph = "甲乙丙丁戊己庚辛\n壬癸甲"
        val paraSections = NoTocFallback.planSections(paragraph, targetChars = 10)
        assertEquals(SourceRange(0L, 9L), paraSections.first().range)
        assertEquals(paragraph.length.toLong() - 9L, paraSections.last().range.length)

        // No paragraph end: sentence end (。at index 8) wins over a later safe boundary at 10.
        val sentence = "甲乙丙丁戊己庚辛。癸甲"
        val sentenceSections = NoTocFallback.planSections(sentence, targetChars = 10)
        assertEquals(SourceRange(0L, 9L), sentenceSections.first().range)

        // No paragraph or sentence end: a ZWJ emoji straddling the target is not split.
        val emoji = "甲乙丙丁戊己庚辛👩‍🚀癸"
        val emojiSections = NoTocFallback.planSections(emoji, targetChars = 10)
        assertEquals(2, emojiSections.size)
        assertEquals(SourceRange(0L, 8L), emojiSections[0].range)
        assertEquals(SourceRange(8L, emoji.length.toLong()), emojiSections[1].range)
        assertEquals(emoji, emojiSections.joinToString("") { emoji.substring(it.range.start.toInt(), it.range.endExclusive.toInt()) })
        // The emoji sequence lives wholly in the second section (its surrogate pair and ZWJ are not split).
        assertTrue(emojiSections[1].range.length >= 6L)
        assertEquals(emoji.length.toLong(), emojiSections.sumOf { it.range.length })

        // Section planning never changes the original text or drops content.
        for ((text, target) in listOf(paragraph to 10, sentence to 10, emoji to 10)) {
            val sections = NoTocFallback.planSections(text, target)
            val rebuilt = sections.joinToString("") { text.substring(it.range.start.toInt(), it.range.endExclusive.toInt()) }
            assertEquals(text, rebuilt)
            assertEquals(text.length.toLong(), sections.sumOf { it.range.length })
            assertTrue(sections.all { it.virtual && !it.exported })
        }
    }
}
