package com.shuli.reader.device

import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.shuli.reader.data.ChapterSpec
import com.shuli.reader.data.ContentFileRegistration
import com.shuli.reader.data.ContentMetadataStore
import com.shuli.reader.data.ContentPieceSpec
import com.shuli.reader.ui.reader.BookmarkAddResult
import com.shuli.reader.ui.reader.BookmarkChapter
import com.shuli.reader.ui.reader.BookmarkHost
import com.shuli.reader.ui.reader.BookmarkHostState
import com.shuli.reader.ui.reader.BookmarkJumpResult
import com.shuli.reader.ui.reader.BookmarkSession
import com.shuli.reader.ui.reader.BookmarkVerifyReason
import com.shuli.reader.ui.reader.BookmarkViewMode
import com.shuli.reader.ui.reader.BookmarkVisibleContext
import com.shuli.reader.ui.reader.ContentMetadataBookmarkRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import reader.layout.TextContentFiles
import java.io.File

/**
 * Q05 D evidence (`bookmarkWithinVisibleRangeLightsUp`) on a real Activity + Compose host over a
 * real SQLite S03/S05 store: selection beats first line; two same-screen bookmarks are lit,
 * listed and deleted independently; a bookmark at offset 41 stays lit after a font-size-driven
 * page-boundary change; text/visible filters work; a second SQLite connection reopens persisted
 * bookmarks; re-chaptering maps heap same source offset to the new chapter; paged and scroll
 * jumps resolve to the same sentence; repeated snippet text needs confirmation; a new committed
 * revision requires jump confirmation and old-revision bookmarks are not lit.
 */
@RunWith(AndroidJUnit4::class)
class BookmarkDeviceTest {
    @get:Rule(order = 0)
    val globalTimeout: Timeout = Timeout.seconds(120)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var hostActivity: ComponentActivity? = null
    private lateinit var dir: File
    private var store: ContentMetadataStore? = null
    private var store2: ContentMetadataStore? = null

    // 100 甲 + 60 乙 + 100 丙 + 重文甲重文乙 = 266 UTF-16 units
    private val text = "甲".repeat(100) + "乙".repeat(60) + "丙".repeat(100) + "重文甲重文乙"
    private val chapters = listOf(
        BookmarkChapter("book1-c1", "第一章", 0L, 160L),
        BookmarkChapter("book1-c2", "第二章", 160L, 266L),
    )
    private val initialContext = BookmarkVisibleContext(
        pageId = "p1", pageSourceStart = 100L, pageSourceEndExclusive = 160L,
        firstLineSourceStart = 100L, firstLineSourceEndExclusive = 110L,
    )
    private val sourceDigest = ByteArray(32) { (it * 7 + 3).toByte() }

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "q05-${System.nanoTime()}").apply { mkdirs() }
        val s = ContentMetadataStore.open(File(dir, "content.db"))
        store = s
        assertTrue(s.createBook("book1", sourceDigest, now = 1L))
        commitRevision(s, "book1-r1", "book1-s1", "f-book1-r1", text, parent = null, endSecondChapter = 266L)
    }

    @After
    fun tearDown() {
        hostActivity?.let { a -> InstrumentationRegistry.getInstrumentation().runOnMainSync { a.finish() } }
        hostActivity = null
        store2?.close()
        store2 = null
        store?.close()
        store = null
        runShell("input keyevent KEYCODE_HOME")
        dir.deleteRecursively()
    }

    private fun runShell(command: String): String {
        val d = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(d).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun launchHostActivity(): ComponentActivity {
        val out = runShell("am start -W -f 0x10000000 -n ${context.packageName}/androidx.activity.ComponentActivity")
        assertTrue("shell launch failed: $out", out.contains("Status: ok") || out.contains("Activity:"))
        val deadline = System.nanoTime() + 10_000_000_000L
        var found: ComponentActivity? = null
        while (found == null && System.nanoTime() < deadline) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<ComponentActivity>()
                    .firstOrNull { it.javaClass.name == "androidx.activity.ComponentActivity" }
            }
            if (found == null) Thread.sleep(100)
        }
        assertNotNull("host activity RESUMED", found)
        hostActivity = found
        return found!!
    }

    private fun commitRevision(
        s: ContentMetadataStore,
        revisionId: String,
        structureId: String,
        fileId: String,
        body: String,
        parent: String?,
        endSecondChapter: Long,
    ) {
        val file = File(dir, "$revisionId.slb3")
        TextContentFiles.write(file, body, sourceDigest)
        val bytes = file.length()
        val fileDigest = TextContentFiles.sha256(file.readBytes())
        assertTrue(
            s.registerFile(
                ContentFileRegistration(
                    fileId = fileId,
                    bookId = "book1",
                    relativePath = "books/book1/$revisionId.slb3",
                    kind = "base",
                    format = "utf16le",
                    committedBytes = bytes,
                    checksumStart = 0L,
                    checksumLength = bytes,
                    digest = fileDigest,
                    status = "committed",
                ),
            ),
        )
        assertTrue(
            s.publishRevision(
                revisionId = revisionId,
                bookId = "book1",
                parentRevision = parent,
                length = body.length.toLong(),
                pieces = listOf(ContentPieceSpec(0L, fileId, 0L, body.length)),
            ),
        )
        assertTrue(
            s.publishStructure(
                structureId = structureId,
                bookId = "book1",
                revisionId = revisionId,
                rulesDigest = sourceDigest,
                chapters = listOf(
                    ChapterSpec("book1-c1", 0L, 160L, 0L, 3L, "第一章", "body", 0),
                    ChapterSpec("book1-c2", 160L, endSecondChapter, 160L, 163L, "第二章", "body", 1),
                ),
            ),
        )
        assertTrue(s.publishRoot("book1", expectedRevision = parent, revisionId = revisionId, structureId = structureId))
    }

    private fun statusText(): String {
        val n = composeRule.onNodeWithTag("q05-status").fetchSemanticsNode()
        return (n.config.getOrNull(SemanticsProperties.Text) ?: emptyList()).joinToString("") { it.text }
    }

    private fun itemsText(): String {
        val n = composeRule.onNodeWithTag("q05-items").fetchSemanticsNode()
        return (n.config.getOrNull(SemanticsProperties.Text) ?: emptyList()).joinToString("") { it.text }
    }

    private fun waitStatus(fragment: String) {
        composeRule.waitUntil(8_000) { statusText().contains(fragment) }
    }

    private fun click(tag: String) {
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.waitForIdle()
    }

    private fun main(block: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }

    @Test
    fun bookmarkWithinVisibleRangeLightsUp() {
        val activeStore = store!!
        val repo = ContentMetadataBookmarkRepository(activeStore)
        val state = BookmarkHostState("book1", "book1-r1", text, repo, chapters, initialContext, idPrefix = "bm-")
        val activity = launchHostActivity()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.setContent { BookmarkHost(state) } }
        composeRule.waitUntil(8_000) { composeRule.onAllNodesWithTag("q05-status").fetchSemanticsNodes().isNotEmpty() }

        // First-line fallback: bookmark at the visible first line start (100).
        click("q05-add-first")
        waitStatus("result=ADDED:bm-1:100:首行:false")
        assertEquals(1, activeStore.listBookmarks("book1").size)
        assertEquals(100L, activeStore.listBookmarks("book1").single().utf16)
        assertEquals("首行", activeStore.listBookmarks("book1").single().label)

        // Explicit selection at page offset 41 (141) wins over the first line (100).
        main { state.addFromSelection(141L, 143L, "伏笔") }
        composeRule.waitForIdle()
        waitStatus("result=ADDED:bm-2:141:伏笔:true")
        main { state.addFromSelection(150L, 152L, "批注") }
        composeRule.waitForIdle()
        waitStatus("result=ADDED:bm-3:150:批注:true")
        assertEquals(3, activeStore.listBookmarks("book1").size)
        assertEquals(141L, activeStore.readBookmark("bm-2")?.utf16)
        assertEquals(150L, activeStore.readBookmark("bm-3")?.utf16)
        val stored145 = activeStore.readBookmark("bm-2")!!
        assertEquals("book1-r1", stored145.revisionId)
        assertEquals("伏笔", stored145.label)
        assertEquals("乙乙", stored145.context)

        // Remove only the first-line bookmark; both same-screen bookmarks remain.
        main { state.delete("bm-1") }
        composeRule.waitForIdle()
        waitStatus("result=DELETE:bm-1:true")
        assertNull(activeStore.readBookmark("bm-1"))
        assertNotNull(activeStore.readBookmark("bm-2"))
        assertNotNull(activeStore.readBookmark("bm-3"))

        // Visible filter lists both items on the same screen; deleting the first leaves the other.
        click("q05-show-visible")
        waitStatus("visible=2")
        assertTrue("both same-screen bookmarks listed: ${itemsText()}",
            itemsText().contains("bm-2@141:伏笔:lit=true") && itemsText().contains("bm-3@150:批注:lit=true"))
        click("q05-delete-first")
        waitStatus("visible=1")
        assertTrue("only the first visible bookmark was deleted: ${itemsText()}", itemsText().contains("bm-3@150:批注:lit=true"))
        assertNull(activeStore.readBookmark("bm-2"))
        assertNotNull(activeStore.readBookmark("bm-3"))
        main { state.delete("bm-2") }
        composeRule.waitForIdle()
        waitStatus("result=DELETE:bm-2:false")
        assertNotNull(activeStore.readBookmark("bm-3"))
        // Re-add at 141 for the relayout checks.
        main { state.addFromSelection(141L, 143L, "伏笔") }
        composeRule.waitForIdle()
        waitStatus("result=ADDED:bm-4:141:伏笔:true")
        click("q05-show-visible")
        waitStatus("visible=2")

        // Font-size change: page [120,180), first line 120. Offsets 141 and 150 stay lit.
        main {
            state.relayout(
                initialContext.copy(
                    pageSourceStart = 120L, pageSourceEndExclusive = 180L,
                    firstLineSourceStart = 120L, firstLineSourceEndExclusive = 130L,
                ),
            )
        }
        composeRule.waitForIdle()
        waitStatus("page=[120,180)")
        assertTrue("bookmarks at 141/150 light up after font-size change: ${statusText()} ${itemsText()}",
            statusText().contains("visible=2") && statusText().contains("lit=2"))
        main {
            state.relayout(
                initialContext.copy(
                    pageSourceStart = 160L, pageSourceEndExclusive = 220L,
                    firstLineSourceStart = 160L, firstLineSourceEndExclusive = 170L,
                ),
            )
        }
        composeRule.waitForIdle()
        waitStatus("page=[160,220)")
        assertTrue("page not owning bookmarks lights none: ${statusText()}", statusText().contains("visible=0") && statusText().contains("lit=0"))
        main { state.relayout(initialContext) }
        composeRule.waitForIdle()
        waitStatus("page=[100,160)")
        assertTrue("original page lights both again: ${statusText()}", statusText().contains("visible=2") && statusText().contains("lit=2"))

        // Text filters on label/excerpt; all/visible filters restore the list.
        main { state.filterText("伏笔") }
        composeRule.waitForIdle()
        waitStatus("shown=1")
        assertTrue(itemsText().contains("bm-4@141:伏笔:lit=true"))
        main { state.filterText("批注") }
        composeRule.waitForIdle()
        assertTrue(itemsText().contains("bm-3@150:批注:lit=true"))
        main { state.filterText("不存在") }
        composeRule.waitForIdle()
        waitStatus("shown=0")
        click("q05-show-all")
        waitStatus("shown=2")
        click("q05-show-visible")
        waitStatus("shown=2")

        // Reopen with a second SQLite connection on the same file: bookmarks persisted.
        val reopenedStore = ContentMetadataStore.open(File(dir, "content.db"))
        store2 = reopenedStore
        val repo2 = ContentMetadataBookmarkRepository(reopenedStore)
        val persisted = repo2.list("book1")
        assertEquals(setOf("bm-4" to 141L, "bm-3" to 150L), persisted.map { it.bookmarkId to it.utf16 }.toSet())
        var reopenId = 0
        val session2 = BookmarkSession(
            "book1", "book1-r1", repo2, text, chapters,
            nowMillis = { 2_000L }, idFactory = { "bs-${++reopenId}" },
        )
        assertEquals(2, session2.visibleAt(initialContext).count { it.lit })

        // Re-chapter: same absolute offsets map to the new chapter containing them.
        val rechapters = listOf(
            BookmarkChapter("chA", "第一卷", 0L, 120L),
            BookmarkChapter("chB", "第二卷", 120L, 200L),
            BookmarkChapter("chC", "第三卷", 200L, 266L),
        )
        session2.onRechaptered(rechapters)
        val paged = session2.resolveJump("bm-4", BookmarkViewMode.PAGED)
        val scroll = session2.resolveJump("bm-4", BookmarkViewMode.SCROLL)
        assertTrue(paged is BookmarkJumpResult.Jump && scroll is BookmarkJumpResult.Jump)
        paged as BookmarkJumpResult.Jump
        scroll as BookmarkJumpResult.Jump
        assertEquals(141L, paged.sourceOffset)
        assertEquals("chB", paged.chapterId)
        assertEquals("第二卷", paged.chapterTitle)
        assertEquals("第二卷", scroll.chapterTitle)
        assertEquals(paged.sourceOffset, scroll.sourceOffset)
        assertEquals(BookmarkViewMode.PAGED, paged.viewMode)
        assertEquals(BookmarkViewMode.SCROLL, scroll.viewMode)
        click("q05-show-visible")
        click("q05-jump-paged")
        waitStatus("jump=JUMP:141:book1-c1:book1-r1:PAGED:第一章")
        main { state.jump("bm-4", BookmarkViewMode.SCROLL) }
        composeRule.waitForIdle()
        waitStatus("jump=JUMP:141:book1-c1:book1-r1:SCROLL:第一章")

        // Repeated snippet: no bookmark until confirmed; unique snippet adds directly; unknown fails.
        val ambiguous = session2.addFromSnippet("重文", "摘录")
        assertTrue(ambiguous is BookmarkAddResult.NeedsVerification)
        assertEquals(listOf(260L, 263L), (ambiguous as BookmarkAddResult.NeedsVerification).candidates)
        assertEquals(2, reopenedStore.listBookmarks("book1").size)
        val confirmed = session2.confirmSnippet("重文", 263L, "摘录")
        assertTrue(confirmed is BookmarkAddResult.Added)
        assertEquals("bs-1", (confirmed as BookmarkAddResult.Added).bookmarkId)
        assertEquals(263L, confirmed.sourceOffset)
        assertFalse(confirmed.fromSelection)
        assertEquals(3, reopenedStore.listBookmarks("book1").size)
        val unique = session2.addFromSnippet("文乙")
        assertTrue(unique is BookmarkAddResult.Added)
        assertEquals("bs-2", (unique as BookmarkAddResult.Added).bookmarkId)
        assertEquals(264L, unique.sourceOffset)
        assertEquals(4, reopenedStore.listBookmarks("book1").size)
        assertTrue(session2.addFromSnippet("不存在") is BookmarkAddResult.NotFound)
        assertTrue(session2.confirmSnippet("重文", 999L) is BookmarkAddResult.NotFound)
        assertEquals(4, reopenedStore.listBookmarks("book1").size)

        // New committed revision: old-revision bookmarks are not lit; jump needs confirmation.
        val newText = text + "新增"
        commitRevision(activeStore, "book1-r2", "book1-s2", "f-book1-r2", newText, parent = "book1-r1", endSecondChapter = 268L)
        assertEquals("book1-r2", activeStore.readRoot("book1")?.activeRevision)
        main { state.changeRevision("book1-r2", newText) }
        composeRule.waitForIdle()
        waitStatus("revision=book1-r2")
        assertTrue("old-revision bookmarks are not lit current: ${statusText()}", statusText().contains("lit=0") && statusText().contains("visible=0"))
        session2.onRevisionChanged("book1-r2", newText)
        val needs = session2.resolveJump("bm-4")
        assertTrue(needs is BookmarkJumpResult.NeedsVerification)
        needs as BookmarkJumpResult.NeedsVerification
        assertEquals(BookmarkVerifyReason.REVISION_CHANGED, needs.reason)
        assertTrue(needs.message.contains("核对"))
        val confirmedJump = session2.resolveJump("bm-4", confirmed = true)
        assertTrue(confirmedJump is BookmarkJumpResult.Jump)
        confirmedJump as BookmarkJumpResult.Jump
        assertEquals(141L, confirmedJump.sourceOffset)
        assertEquals("chB", confirmedJump.chapterId)
        assertEquals("book1-r2", confirmedJump.revisionId)
        assertEquals(BookmarkJumpResult.Missing, session2.resolveJump("missing"))

        // Delete every remaining bookmark individually; the SQLite bookmark table ends empty.
        val remaining = session2.items().map { it.bookmarkId }
        assertEquals(4, remaining.size)
        for (id in remaining) assertTrue("delete $id", session2.delete(id))
        assertTrue(reopenedStore.listBookmarks("book1").isEmpty())

        println(
            "[Q05-device] ${statusText()} items=${itemsText()} " +
                "persisted=${persisted.map { it.bookmarkId + "@" + it.utf16 }} paged=${paged.sourceOffset} scroll=${scroll.sourceOffset}",
        )
    }
}
