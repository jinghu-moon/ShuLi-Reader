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
import com.shuli.reader.data.ShelfBookMetadata
import com.shuli.reader.data.ShelfSessionBinding
import com.shuli.reader.ui.reader.InMemorySearchCatalog
import com.shuli.reader.ui.reader.SearchBookRef
import com.shuli.reader.ui.reader.SearchInvalidReason
import com.shuli.reader.ui.reader.SearchScopeQ03
import com.shuli.reader.ui.reader.SearchStreamHost
import com.shuli.reader.ui.reader.SearchStreamHostState
import com.shuli.reader.ui.reader.SearchStreamStage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import reader.layout.TextContentFiles
import java.io.File

/**
 * Q03 D evidence (`cancelledSearchCannotPublish`) on a real Activity + Compose host with a real
 * SQLite shelf (S06 `ContentMetadataStore`/`ShelfSessionBinding`): a 2M-char chapter search
 * publishes its first hit from scanned windows and reports real progress; cancelling stops all
 * further window reads; cross-book scope lists only visible ready revisions; hiding the private
 * group excludes it; locking mid-scan invalidates and clears hits without reads; a newly published
 * revision withdraws old-revision hits; and switching the open book invalidates the old stream.
 */
@RunWith(AndroidJUnit4::class)
class SearchStreamDeviceTest {
    @get:Rule(order = 0)
    val globalTimeout: Timeout = Timeout.seconds(240)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var hostActivity: ComponentActivity? = null
    private lateinit var dir: File
    private var store: ContentMetadataStore? = null
    private var shelf: ShelfSessionBinding? = null
    private val catalog = InMemorySearchCatalog()
    private val bigChapter = "甲".repeat(1_000_000) + "目标" + "乙".repeat(1_000_000)

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "q03-${System.nanoTime()}").apply { mkdirs() }
        val s = ContentMetadataStore.open(File(dir, "content.db"))
        store = s
        assertTrue(s.createBook("bookA", digest(1), now = 1L))
        assertTrue(s.createBook("bookB", digest(2), now = 2L))
        commitRevision(s, "bookA", "bookA-r1", "bookA-s1", "f-bookA", bigChapter, null)
        commitRevision(s, "bookB", "bookB-r1", "bookB-s1", "f-bookB", "另一本目标", null)
        catalog.addBook(SearchBookRef("bookA", "甲书", "bookA-r1"), listOf("big" to bigChapter))
        catalog.addBook(SearchBookRef("bookB", "乙书", "bookB-r1"), listOf("b1" to "另一本目标"))
        shelf = ShelfSessionBinding(
            s,
            metadata = mapOf(
                "bookA" to ShelfBookMetadata("bookA", "甲书", groupId = "public"),
                "bookB" to ShelfBookMetadata("bookB", "乙书", groupId = "private"),
            ),
        )
    }

    @After
    fun tearDown() {
        hostActivity?.let { a -> InstrumentationRegistry.getInstrumentation().runOnMainSync { a.finish() } }
        hostActivity = null
        store?.close()
        store = null
        runShell("input keyevent KEYCODE_HOME")
        dir.deleteRecursively()
    }

    private fun digest(seed: Int): ByteArray = ByteArray(32) { ((seed * 17 + it) and 0xFF).toByte() }

    private fun commitRevision(
        s: ContentMetadataStore,
        bookId: String,
        revisionId: String,
        structureId: String,
        fileId: String,
        text: String,
        parent: String?,
    ) {
        val file = File(dir, "$revisionId.slb3")
        TextContentFiles.write(file, text, digest(bookId.hashCode()))
        val bytes = file.length()
        val fileDigest = TextContentFiles.sha256(file.readBytes())
        assertTrue(
            s.registerFile(
                ContentFileRegistration(
                    fileId = fileId,
                    bookId = bookId,
                    relativePath = "books/$bookId/$revisionId.slb3",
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
                bookId = bookId,
                parentRevision = parent,
                length = text.length.toLong(),
                pieces = listOf(ContentPieceSpec(0L, fileId, 0L, text.length)),
            ),
        )
        assertTrue(
            s.publishStructure(
                structureId = structureId,
                bookId = bookId,
                revisionId = revisionId,
                rulesDigest = digest(bookId.hashCode() + 1),
                chapters = listOf(
                    ChapterSpec(
                        chapterId = "$bookId-c1",
                        start = 0L,
                        end = text.length.toLong(),
                        headingStart = 0L,
                        headingEnd = 3L,
                        title = "第一章",
                        kind = "body",
                        ordinal = 0,
                    ),
                ),
            ),
        )
        assertTrue(s.publishRoot(bookId, expectedRevision = parent, revisionId = revisionId, structureId = structureId))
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

    private fun nodeText(tag: String): String {
        val n = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
        return (n.config.getOrNull(SemanticsProperties.Text) ?: emptyList()).joinToString("") { it.text }
    }

    private fun waitStatus(fragment: String) {
        composeRule.waitUntil(15_000) { nodeText("q03-status").contains(fragment) }
    }

    @Test
    fun cancelledSearchCannotPublish() {
        val state = SearchStreamHostState(shelf!!, catalog)
        state.openBook("bookA", "bookA-r1")
        val activity = launchHostActivity()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.setContent { SearchStreamHost(state) } }
        composeRule.waitUntil(8_000) { composeRule.onAllNodesWithTag("q03-status").fetchSemanticsNodes().isNotEmpty() }

        // Current chapter of a 2M-char text: explicit scope label, bounded window progress.
        composeRule.onNodeWithTag("q03-start-chapter").performClick()
        composeRule.waitForIdle()
        waitStatus("stage=SCANNING")
        assertTrue("scope is current chapter: ${nodeText("q03-status")}", nodeText("q03-status").contains("scope=CHAPTER"))
        composeRule.onNodeWithTag("q03-step").performClick()
        composeRule.waitForIdle()
        waitStatus("chars=4096")
        assertTrue("one bounded window read: ${nodeText("q03-status")}", nodeText("q03-status").contains("windows=1") && nodeText("q03-status").contains("reads=1"))
        assertTrue("no hit after one window: ${nodeText("q03-status")}", nodeText("q03-status").contains("hits=0"))

        InstrumentationRegistry.getInstrumentation().runOnMainSync { state.advance(244) }
        composeRule.waitForIdle()
        waitStatus("hits=1")
        assertTrue("first hit at 1,000,000 with real progress: ${nodeText("q03-status")}",
            nodeText("q03-status").contains("chars=1003520") && nodeText("q03-status").contains("windows=245"))
        assertTrue("hit binds book/chapter/source/revision: ${nodeText("q03-hits")}",
            nodeText("q03-hits").contains("bookA/big@1000000..1000002(bookA-r1)#0"))
        val firstHit = state.snapshot!!.hits.single()
        assertEquals(1_000_000L, firstHit.startUtf16)
        assertEquals(1_000_002L, firstHit.endExclusive)
        assertEquals(0L, firstHit.chapterStartUtf16)
        assertEquals(2_000_002L, firstHit.chapterEndExclusive)
        assertEquals(245, catalog.readCalls("bookA", "bookA-r1", "big"))

        // Cancel: UI stage flips; a late advance cannot read or publish anything further.
        composeRule.onNodeWithTag("q03-cancel").performClick()
        composeRule.waitForIdle()
        waitStatus("stage=CANCELLED")
        assertTrue("cancel shown: ${nodeText("q03-status")}", nodeText("q03-status").contains("cancelled=true") && nodeText("q03-status").contains("hits=1"))
        val readsAtCancel = catalog.readCalls("bookA", "bookA-r1", "big")
        InstrumentationRegistry.getInstrumentation().runOnMainSync { state.advance(50) }
        composeRule.waitForIdle()
        waitStatus("late=1")
        assertEquals("cancelled stream stops reading windows", readsAtCancel, catalog.readCalls("bookA", "bookA-r1", "big"))
        assertEquals(1, state.snapshot!!.hits.size)
        assertEquals(SearchStreamStage.CANCELLED, state.snapshot!!.stage)

        // Cross-book scope lists visible books in shelf order (A public, B private).
        composeRule.onNodeWithTag("q03-start-library").performClick()
        composeRule.waitForIdle()
        waitStatus("scope=LIBRARY")
        composeRule.onNodeWithTag("q03-step-all").performClick()
        composeRule.waitForIdle()
        waitStatus("stage=COMPLETE")
        composeRule.waitUntil(15_000) { nodeText("q03-hits").contains("bookB/b1") }
        assertTrue("library search hits both visible books: ${nodeText("q03-hits")}",
            nodeText("q03-hits").contains("bookA/big@1000000..1000002(bookA-r1)#0") && nodeText("q03-hits").contains("bookB/b1@3..5(bookB-r1)#1"))
        val libraryHits = state.snapshot!!.hits
        assertEquals(listOf("bookA", "bookB"), libraryHits.map { it.bookId })
        assertEquals(listOf("bookA-r1", "bookB-r1"), libraryHits.map { it.revisionId })
        assertEquals(2, libraryHits.size)

        // Hide the private group: a new library search excludes bookB entirely.
        composeRule.onNodeWithTag("q03-hide").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("q03-start-library").performClick()
        composeRule.waitForIdle()
        waitStatus("scope=LIBRARY")
        composeRule.onNodeWithTag("q03-step-all").performClick()
        composeRule.waitForIdle()
        waitStatus("stage=COMPLETE")
        composeRule.waitUntil(15_000) { nodeText("q03-status").contains("hits=1") }
        assertEquals(listOf("bookA"), state.snapshot!!.hits.map { it.bookId })
        assertFalse("hidden private book absent: ${nodeText("q03-hits")}", nodeText("q03-hits").contains("bookB"))

        // Lock mid-scan: hits are withdrawn and the late advance reads no more windows.
        InstrumentationRegistry.getInstrumentation().runOnMainSync { state.startChapter("big") }
        composeRule.waitForIdle()
        waitStatus("scope=CHAPTER")
        composeRule.onNodeWithTag("q03-step").performClick()
        composeRule.waitForIdle()
        waitStatus("chars=4096")
        val readsBeforeLock = catalog.totalReads()
        composeRule.onNodeWithTag("q03-lock").performClick()
        composeRule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { state.advance(10) }
        composeRule.waitForIdle()
        waitStatus("stage=INVALIDATED")
        assertTrue("lock invalidates and clears hits: ${nodeText("q03-status")}",
            nodeText("q03-status").contains("invalid=LOCKED") && nodeText("q03-status").contains("hits=0"))
        assertEquals("invalidated stream performs no further reads", readsBeforeLock, catalog.totalReads())
        assertEquals(SearchInvalidReason.LOCKED, state.snapshot!!.invalidReason)
        assertTrue(state.snapshot!!.hits.isEmpty())

        // Unlock + show groups; publish a new revision of bookA mid-scan.
        val r1ReadsBeforeRescan = catalog.readCalls("bookA", "bookA-r1", "big")
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            state.unlock()
            state.showAll()
            state.openBook("bookA", "bookA-r1")
            state.startChapter("big")
            state.advance(245)
        }
        composeRule.waitForIdle()
        waitStatus("hits=1")
        val r1Reads = catalog.readCalls("bookA", "bookA-r1", "big")
        assertEquals("second r1 scan reads 245 more windows", r1ReadsBeforeRescan + 245, r1Reads)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val s = store!!
            commitRevision(s, "bookA", "bookA-r2", "bookA-s2", "f-bookA-r2", "改词后的新章目标", "bookA-r1")
            catalog.addBook(SearchBookRef("bookA", "甲书", "bookA-r2"), listOf("big" to "改词后的新章目标"))
            state.advance(1)
        }
        composeRule.waitForIdle()
        waitStatus("stage=INVALIDATED")
        assertTrue("new revision invalidates old hits: ${nodeText("q03-status")}",
            nodeText("q03-status").contains("invalid=REVISION_CHANGED") && nodeText("q03-status").contains("hits=0"))
        assertEquals("old revision read no further window", r1Reads, catalog.readCalls("bookA", "bookA-r1", "big"))
        assertEquals("shelf generation did not change for a revision publish", 4L, shelf!!.generation())

        // Re-query on the new revision binds r2 and finds the changed word positions.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            state.openBook("bookA", "bookA-r2")
            state.startChapter("big")
            state.advance(Int.MAX_VALUE)
        }
        composeRule.waitForIdle()
        waitStatus("stage=COMPLETE")
        waitStatus("hits=1")
        assertTrue("new revision hit: ${nodeText("q03-hits")}", nodeText("q03-hits").contains("bookA/big@6..8(bookA-r2)#0"))
        assertEquals(listOf("bookA-r2"), state.snapshot!!.hits.map { it.revisionId })

        // Switching the open book invalidates a late current-book stream without more reads.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            state.startChapter("big", windowChars = 4)
            state.advance(1)
        }
        composeRule.waitForIdle()
        val r2ReadsBeforeSwitch = catalog.readCalls("bookA", "bookA-r2", "big")
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            state.switchBook("bookB", "bookB-r1")
            state.advance(5)
        }
        composeRule.waitForIdle()
        waitStatus("stage=INVALIDATED")
        assertTrue("book switch invalidates: ${nodeText("q03-status")}",
            nodeText("q03-status").contains("invalid=BOOK_SWITCHED") && nodeText("q03-status").contains("hits=0"))
        assertEquals("switched-away stream reads no more windows", r2ReadsBeforeSwitch, catalog.readCalls("bookA", "bookA-r2", "big"))

        println(
            "[Q03-device] ${nodeText("q03-status")} firstHit=${firstHit.startUtf16}..${firstHit.endExclusive} " +
                "libraryOrder=${libraryHits.map { it.bookId }} readsAtCancel=$readsAtCancel r1Reads=$r1Reads " +
                "r2ReadsBeforeSwitch=$r2ReadsBeforeSwitch",
        )
    }
}
