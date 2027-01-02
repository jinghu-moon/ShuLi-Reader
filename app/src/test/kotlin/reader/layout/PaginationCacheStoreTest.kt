package reader.layout

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H07 JVM contract (`partialCacheIsNotExact`):
 * cache identity is the full key (version/text/structure/layout), manifest records chapter
 * boundaries/version/completed ranges/shard checksums/checkpoints and its own checksum; a shard
 * written before the manifest (simulated kill) is not exact; a partial manifest never claims a
 * whole exact cache; temp files are cleaned; corrupt/stale/mismatched manifests are rejected;
 * a bad shard is invalidated alone while other chapters stay usable; deleting the entire cache
 * leaves book/revision/bookmark files untouched and recomputation equals cached page counts.
 */
class PaginationCacheStoreTest {
    private val key = PageCacheKey("book", "rev-1", "st-1", "layout-1")

    private fun metrics() = GlyphMetrics.fixed(20f) { cp ->
        when {
            cp == ' '.code -> 6f
            cp < 128 -> 10f
            else -> 20f
        }
    }

    private fun bodyConfig() = LayoutConfig(
        fontSize = 20f,
        lineWidth = 320f,
        firstLineIndentEm = 2f,
        autoSpaceEm = 0.25f,
        align = TextAlign.JUSTIFY,
        compactPunct = true,
        elasticSqueeze = true,
        hangPunct = true,
        minLastLineGlyphs = 2,
    )

    private fun pageMetrics() = PageMetrics(
        pageHeight = 100f,
        lineHeight = 20f,
        paragraphSpacing = 4f,
        titleLineHeight = 24f,
        titleSpacingAfter = 6f,
    )

    private fun doc(id: String, paras: List<String>) = ChapterReplayDocument(
        id,
        ReplayLayoutKey("rev-1", "st-1", "layout-1"),
        paras.map { ChapterParagraph(it) },
    )

    private val docs = listOf(
        doc("ch-a", listOf("甲，乙。丙；丁！这是一段用于分页缓存测试的短正文。", "第二段也用于形成多个页面。")),
        doc("ch-b", listOf("乙，丙。丁；戊！第二章节的正文用于分页缓存测试。", "结尾段落。", "再一段。")),
        doc("ch-c", listOf("丙，丁。戊；己！第三章节正文。")),
    )

    private fun pager() = ChapterReplayPager(
        bodyConfig(), bodyConfig().copy(firstLineIndentEm = 0f, align = TextAlign.START),
        pageMetrics(), metrics(), windowCodePoints = 256,
    )

    private fun recompute(): Map<String, Long> =
        docs.associate { it.chapterId to pager().paginate(it).pageCount.toLong() }

    private fun checkpointsFor(chapterId: String): List<PageCheckpoint> =
        pager().paginate(docs.first { it.chapterId == chapterId }).checkpoints.take(2)

    private fun boundaries(): List<ChapterBoundary> {
        var cursor = 0
        return docs.mapIndexed { i, d ->
            val len = d.paragraphs.sumOf { it.text.length } + (d.paragraphs.size - 1)
            val b = ChapterBoundary(d.chapterId, i, cursor, cursor + len)
            cursor += len
            b
        }
    }

    @Test
    fun partialCacheIsNotExact() {
        val root = Files.createTempDirectory("shuli-h07-cache").toFile()
        val library = Files.createTempDirectory("shuli-h07-library").toFile()
        try {
            // Book data, revisions and bookmarks live outside the cache directory and must survive.
            val book = File(library, "book.txt").apply { writeText("甲乙丙丁正文内容") }
            val revisions = File(library, "revisions.txt").apply { writeText("rev-1:original") }
            val bookmarks = File(library, "bookmarks.txt").apply { writeText("bookmark:120,1712") }
            val bookBytes = book.readBytes()
            val revisionsBytes = revisions.readBytes()
            val bookmarksBytes = bookmarks.readBytes()

            val counts = recompute()
            val bounds = boundaries()
            assertEquals(3, bounds.size)
            val store = PaginationCacheStore(root)
            assertTrue(store.manifestLoad(key) is ManifestLoad.Missing)
            assertTrue(store.loadChapter(key, "ch-a") is ChapterCacheLoad.Missing)

            // Publish only chapter A: partial cache, never whole-book exact.
            val cpsA = checkpointsFor("ch-a")
            val rA = store.storeChapter(key, bounds, "ch-a", counts.getValue("ch-a"), cpsA)
            assertTrue("store A: $rA", rA is ChapterStoreResult.Published)
            val manifestA = (store.manifestLoad(key) as ManifestLoad.Ready).manifest
            assertEquals((PageCacheKey::class), key::class)
            assertEquals(key, manifestA.key)
            assertEquals(PaginationCacheStore.FORMAT_VERSION, manifestA.formatVersion)
            assertEquals(bounds, manifestA.boundaries)
            assertEquals(setOf("ch-a"), manifestA.completedChapterIds)
            assertFalse("partial cache must not be whole-book exact", manifestA.wholeBookExact)
            assertEquals(1, manifestA.entries.size)
            assertTrue(manifestA.entries.getValue("ch-a").complete)
            assertEquals(64, manifestA.checksum.length)
            val hitA = store.loadChapter(key, "ch-a")
            assertTrue("load A: $hitA", hitA is ChapterCacheLoad.Hit)
            hitA as ChapterCacheLoad.Hit
            assertEquals(counts.getValue("ch-a"), hitA.pageCount)
            assertEquals(bounds[0], hitA.boundary)
            assertEquals(cpsA, hitA.checkpoints)
            assertEquals(manifestA.entries.getValue("ch-a").shardSha256, hitA.shardSha256)
            val missingB = store.loadChapter(key, "ch-b")
            assertTrue("B is not yet computed: $missingB", missingB is ChapterCacheLoad.Missing)
            assertTrue((missingB as ChapterCacheLoad.Missing).reason.contains("completed ranges"))

            // Simulate kill after writing B's shard but before publishing the manifest: B stays
            // missing/not exact; A's manifest remains the only visible state.
            val shardOnly = store.writeShardOnlyForTest(key, bounds[1], counts.getValue("ch-b"), checkpointsFor("ch-b"))
            assertTrue(shardOnly.isFile)
            val manifestAfterOrphan = (store.manifestLoad(key) as ManifestLoad.Ready).manifest
            assertEquals(setOf("ch-a"), manifestAfterOrphan.completedChapterIds)
            assertFalse(manifestAfterOrphan.wholeBookExact)
            assertTrue(store.loadChapter(key, "ch-b") is ChapterCacheLoad.Missing)
            val reopened = PaginationCacheStore(root)
            assertEquals(
                setOf("ch-a"),
                (reopened.manifestLoad(key) as ManifestLoad.Ready).manifest.completedChapterIds,
            )
            // Temp files are cleaned without touching published shards/manifest.
            val tmpManifest = File(store.keyDirectory(key), PaginationCacheStore.MANIFEST_FILE + ".tmp")
            tmpManifest.writeText("torn")
            val tmpShard = File(store.keyDirectory(key), "chapter-deadbeef.tmp")
            tmpShard.writeText("torn")
            assertEquals(2, store.cleanupTempFiles(key))
            assertFalse(tmpManifest.exists())
            assertFalse(tmpShard.exists())
            assertTrue(store.manifestFile(key).isFile)
            assertTrue(store.loadChapter(key, "ch-a") is ChapterCacheLoad.Hit)

            // Resume publishing B and C; only then is the whole cache exact and reusable.
            assertTrue(store.storeChapter(key, bounds, "ch-b", counts.getValue("ch-b"), checkpointsFor("ch-b")) is ChapterStoreResult.Published)
            val manifestAB = (store.manifestLoad(key) as ManifestLoad.Ready).manifest
            assertEquals(setOf("ch-a", "ch-b"), manifestAB.completedChapterIds)
            assertFalse(manifestAB.wholeBookExact)
            val rC = store.storeChapter(key, bounds, "ch-c", counts.getValue("ch-c"), checkpointsFor("ch-c"))
            assertTrue(rC is ChapterStoreResult.Published)
            val full = (store.manifestLoad(key) as ManifestLoad.Ready).manifest
            assertTrue("all chapters complete -> whole cache exact", full.wholeBookExact)
            assertEquals(setOf("ch-a", "ch-b", "ch-c"), full.completedChapterIds)
            for (d in docs) {
                val loaded = store.loadChapter(key, d.chapterId)
                assertTrue("load ${d.chapterId}: $loaded", loaded is ChapterCacheLoad.Hit)
                loaded as ChapterCacheLoad.Hit
                assertEquals(counts.getValue(d.chapterId), loaded.pageCount)
                assertEquals(checkpointsFor(d.chapterId), loaded.checkpoints)
            }

            // Bad shard: only B is invalidated; A/C stay exact; resumable from B.
            store.injectCorruptShardForTest(key, "ch-b", "corrupted shard bytes".toByteArray())
            val badB = store.loadChapter(key, "ch-b")
            assertTrue("corrupt B: $badB", badB is ChapterCacheLoad.Corrupt)
            assertTrue((badB as ChapterCacheLoad.Corrupt).invalidated)
            val afterBad = (store.manifestLoad(key) as ManifestLoad.Ready).manifest
            assertEquals(setOf("ch-a", "ch-c"), afterBad.completedChapterIds)
            assertFalse(afterBad.wholeBookExact)
            assertTrue(store.loadChapter(key, "ch-a") is ChapterCacheLoad.Hit)
            assertTrue(store.loadChapter(key, "ch-c") is ChapterCacheLoad.Hit)
            assertTrue(store.loadChapter(key, "ch-b") is ChapterCacheLoad.Missing)
            assertTrue(store.storeChapter(key, bounds, "ch-b", counts.getValue("ch-b"), checkpointsFor("ch-b")) is ChapterStoreResult.Published)
            assertTrue((store.manifestLoad(key) as ManifestLoad.Ready).manifest.wholeBookExact)

            // Truncated shard file (missing) is also invalidated alone.
            val shardA = store.shardFile(key, "ch-a")
            assertTrue(shardA.delete())
            val missingShardA = store.loadChapter(key, "ch-a")
            assertTrue(missingShardA is ChapterCacheLoad.Corrupt && missingShardA.invalidated)
            assertTrue(store.loadChapter(key, "ch-c") is ChapterCacheLoad.Hit)
            assertTrue(store.storeChapter(key, bounds, "ch-a", counts.getValue("ch-a"), checkpointsFor("ch-a")) is ChapterStoreResult.Published)
            assertTrue((store.manifestLoad(key) as ManifestLoad.Ready).manifest.wholeBookExact)

            // Wrong key manifest copied into this key's directory is detected (not a hit).
            val otherKey = key.copy(layoutKey = "layout-2")
            val otherStore = PaginationCacheStore(root)
            assertTrue(otherStore.storeChapter(otherKey, bounds, "ch-a", counts.getValue("ch-a"), emptyList()) is ChapterStoreResult.Published)
            store.manifestFile(key).writeBytes(otherStore.manifestFile(otherKey).readBytes())
            val mismatch = store.manifestLoad(key)
            assertTrue("copied manifest must be a key mismatch: $mismatch", mismatch is ManifestLoad.KeyMismatch)
            val loadMismatch = store.loadChapter(key, "ch-a")
            assertTrue(loadMismatch is ChapterCacheLoad.Corrupt && !loadMismatch.invalidated)
            // Rebuild the requested key's cache after the foreign manifest is cleared.
            store.invalidateAll(key)
            assertTrue(store.storeChapter(key, bounds, "ch-a", counts.getValue("ch-a"), emptyList()) is ChapterStoreResult.Published)

            // Tampered manifest checksum and an old format header are rejected.
            val manifestFile = store.manifestFile(key)
            val tampered = manifestFile.readText().replace("entry=", "entry=x")
            manifestFile.writeText(tampered)
            assertTrue(store.manifestLoad(key) is ManifestLoad.Corrupt)
            manifestFile.writeText("PAGECACHE0\nkey=00|00|00|00\nchecksum=deadbeef\n")
            assertTrue(store.manifestLoad(key) is ManifestLoad.Corrupt)
            assertTrue(store.loadChapter(key, "ch-a") is ChapterCacheLoad.Corrupt)
            store.invalidateAll(key)
            assertTrue(store.manifestLoad(key) is ManifestLoad.Missing)

            // Delete the entire cache: book/revision/bookmark files are untouched and a clean
            // recomputation matches the previously cached page counts chapter by chapter.
            store.invalidateAll(key)
            assertFalse("cache directory removed", store.keyDirectory(key).exists())
            assertArrayEquals("book text untouched", bookBytes, book.readBytes())
            assertArrayEquals("revision file untouched", revisionsBytes, revisions.readBytes())
            assertArrayEquals("bookmark file untouched", bookmarksBytes, bookmarks.readBytes())
            val recomputed = recompute()
            assertEquals(counts, recomputed)
            assertEquals(counts, docs.associate { it.chapterId to pager().paginate(it).pageCount.toLong() })
            // Fresh store from clean cache has no partial leftover and can be rebuilt identically.
            val fresh = PaginationCacheStore(root)
            assertTrue(fresh.manifestLoad(key) is ManifestLoad.Missing)
            for (d in docs) {
                assertTrue(fresh.storeChapter(key, bounds, d.chapterId, recomputed.getValue(d.chapterId), emptyList()) is ChapterStoreResult.Published)
            }
            for (d in docs) {
                val hit = fresh.loadChapter(key, d.chapterId)
                assertTrue(hit is ChapterCacheLoad.Hit)
                assertEquals(recomputed.getValue(d.chapterId), (hit as ChapterCacheLoad.Hit).pageCount)
            }

            println(
                "[H07] chapters=${counts.size} counts=$counts fullExact=${full.wholeBookExact} " +
                    "shardA=${manifestA.entries.getValue("ch-a").shardSha256.take(8)} " +
                    "bookBytes=${bookBytes.size}/${revisionsBytes.size}/${bookmarksBytes.size}",
            )
        } finally {
            runCatching { root.deleteRecursively() }
            runCatching { library.deleteRecursively() }
        }
    }
}
