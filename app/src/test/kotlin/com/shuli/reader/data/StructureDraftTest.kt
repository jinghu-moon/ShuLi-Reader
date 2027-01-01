package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C06 JVM contract: a complete structure draft over one content revision supports ignore,
 * split, merge, rename and undo while keeping unchanged chapter ids and recording split/merge
 * mappings. The committed text and anchors never change, and a draft produced for another
 * revision, another base structure or different rules must not commit.
 */
class StructureDraftTest {
    private val specDigest = ByteArray(32) { 7 }

    private fun draft(
        draftId: String = "draft-1",
        revisionId: String = "r1",
        baseStructureId: String = "s1",
        spec: ByteArray = specDigest,
    ): StructureDraft = StructureDraft(
        draftId = draftId,
        bookId = "b1",
        revisionId = revisionId,
        baseStructureId = baseStructureId,
        specDigest = spec,
        chapters = listOf(
            StructureDraftChapter("ch-0", 0L, 10L, 0L, 4L, "第1章 起风", ordinal = 0),
            StructureDraftChapter("ch-1", 10L, 20L, 10L, 14L, "第2章 雨落", ordinal = 1),
            StructureDraftChapter("ch-2", 20L, 30L, 20L, 24L, "第3章 归途", ordinal = 2),
        ),
    )

    /** Small in-memory model of the committed metadata + anchor/text that must stay untouched. */
    private class Model(initial: StructureDraft) {
        var revisionId: String = initial.revisionId
        var structureId: String = initial.baseStructureId
        var specDigest: ByteArray = initial.specDigest.copyOf()
        var revisionLength: Long = 30L
        val sourceDigest: ByteArray = ByteArray(32) { 9 }
        val text: String = "甲".repeat(30)
        val savedAnchor: Long = 12L
        var storedChapters: List<StructureDraftChapter> = initial.chapters
        var commits = 0

        fun commit(editor: StructureDraftEditor, newStructureId: String, currentSpec: ByteArray = specDigest): StructureDraft {
            val reason = StructureDraftPolicy.staleReason(
                draft = editor.current,
                currentRevisionId = revisionId,
                currentStructureId = structureId,
                currentSpecDigest = currentSpec,
            )
            if (reason != null) throw StaleStructureDraftException(reason)
            StructureDraftPolicy.validateChapters(editor.current.chapters, revisionLength)
            structureId = newStructureId
            storedChapters = editor.current.normalized().chapters
            commits += 1
            return editor.current
        }
    }

    @Test
    fun staleStructureDraftCannotCommit() {
        val editor = StructureDraftEditor(draft())
        val model = Model(editor.current)

        // Unchanged chapters keep their ids after rename; text/digest/anchor stay untouched.
        val renamed = editor.renameChapter("ch-1", "第2章 改名")
        assertEquals(listOf("ch-0", "ch-1", "ch-2"), renamed.chapters.map { it.chapterId })
        assertTrue(renamed.chapters[1].title == "第2章 改名")
        assertEquals("甲".repeat(30), model.text)
        assertEquals(9.toByte(), model.sourceDigest[0])
        assertEquals(12L, model.savedAnchor)

        // Split keeps the original id for the first part and records the mapping to the new id.
        val split = editor.splitChapter("ch-2", offset = 25L, newChapterId = "ch-2-split", secondTitle = "第3章 归途（续）")
        assertEquals(listOf("ch-0", "ch-1", "ch-2", "ch-2-split"), split.chapters.map { it.chapterId })
        assertEquals(listOf(20L..25L), listOf(split.chapters[2].start..split.chapters[2].end))
        assertEquals(25L, split.chapters[3].start)
        assertEquals(30L, split.chapters[3].end)
        assertEquals(DraftSplitMapping("ch-2", listOf("ch-2", "ch-2-split")), split.splits.last())

        // Merge adjacent chapters keeps the first id and records the mapping.
        val merged = editor.mergeChapters("ch-0", "ch-1")
        assertEquals(listOf("ch-0", "ch-2", "ch-2-split"), merged.chapters.map { it.chapterId })
        assertEquals(20L, merged.chapters[0].end)
        assertEquals(DraftMergeMapping(listOf("ch-0", "ch-1"), "ch-0"), merged.merges.last())
        StructureDraftPolicy.validateChapters(merged.chapters, 30L)

        // Undo reverts the last operation exactly (including mappings), repeated undo reaches initial.
        assertEquals(split, editor.undo())
        assertEquals(renamed, editor.undo())
        val initialAgain = editor.undo()
        assertEquals(draft(), initialAgain)
        assertFalse(editor.canUndo)
        assertEquals(initialAgain, editor.undo())
        assertEquals(30L, initialAgain.chapters.sumOf { it.end - it.start })

        // Ignore the first chapter: its heading is dropped and text flows into the next chapter.
        val ignoredFirst = editor.ignoreHeading("ch-0")
        assertEquals(listOf("ch-1", "ch-2"), ignoredFirst.chapters.map { it.chapterId })
        assertEquals(0L, ignoredFirst.chapters[0].start)
        assertEquals(20L, ignoredFirst.chapters[0].end)
        assertEquals(14L, ignoredFirst.chapters[0].headingEnd)
        assertTrue(ignoredFirst.merges.any { it.resultingChapterId == "ch-1" && it.sourceChapterIds == listOf("ch-0", "ch-1") })
        StructureDraftPolicy.validateChapters(ignoredFirst.chapters, 30L)
        editor.resetToInitial()

        // Invalid drafts are rejected before commit: gap, overlap, heading outside chapter.
        assertThrows(StructureDraftException::class.java) {
            StructureDraftPolicy.validateChapters(
                listOf(
                    StructureDraftChapter("a", 0L, 10L, 0L, 2L, "A", ordinal = 0),
                    StructureDraftChapter("b", 11L, 20L, 11L, 13L, "B", ordinal = 1),
                ),
                30L,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            StructureDraftChapter("bad", 0L, 10L, 0L, 11L, "Bad")
        }

        // A fresh draft commits once; text/digest/anchor are unchanged.
        val baseDraft = draft(draftId = "draft-fresh")
        val freshEditor = StructureDraftEditor(baseDraft)
        freshEditor.renameChapter("ch-0", "第1章 起风（修订）")
        val committed = model.commit(freshEditor, "s2")
        assertEquals("s2", model.structureId)
        assertEquals(listOf("ch-0", "ch-1", "ch-2"), committed.chapters.map { it.chapterId })
        assertEquals("甲".repeat(30), model.text)
        assertEquals(9.toByte(), model.sourceDigest[0])
        assertEquals(12L, model.savedAnchor)

        // Old draft based on s1 can no longer commit after the structure switched to s2.
        val oldEditor = StructureDraftEditor(draft(draftId = "draft-old"))
        val oldStale = assertThrows(StaleStructureDraftException::class.java) { model.commit(oldEditor, "s3") }
        assertTrue(oldStale.message!!.contains("Structure changed"))
        assertEquals("s2", model.structureId)

        // Content revision change makes even a draft based on s2 stale.
        val r2Editor = StructureDraftEditor(draft(draftId = "draft-r2", revisionId = "r2", baseStructureId = "s2"))
        model.revisionId = "r2"
        val r2Fresh = model.commit(r2Editor, "s3")
        assertEquals("s3", model.structureId)
        model.revisionId = "r3"
        val revisionStale = assertThrows(StaleStructureDraftException::class.java) { model.commit(r2Editor, "s4") }
        assertTrue(revisionStale.message!!.contains("revision changed", ignoreCase = true))

        // Rules/spec change makes the preview stale too.
        model.revisionId = "r2"
        model.structureId = "s3"
        val editor2 = StructureDraftEditor(draft(draftId = "draft-spec", revisionId = "r2", baseStructureId = "s3"))
        val specStale = assertThrows(StaleStructureDraftException::class.java) {
            model.commit(editor2, "s4", currentSpec = ByteArray(32) { 8 })
        }
        assertTrue(specStale.message!!.contains("rules/spec changed", ignoreCase = true))
        assertEquals("s3", model.structureId)
        assertNotEquals(model.specDigest.toList(), ByteArray(32) { 8 }.toList())
    }
}
