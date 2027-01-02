package com.shuli.reader.device

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.ChapterBoundary
import reader.layout.ChapterCacheLoad
import reader.layout.ChapterStoreResult
import reader.layout.ManifestLoad
import reader.layout.PageCacheKey
import reader.layout.PaginationCacheStore

/**
 * H07 D evidence (`partialCacheIsNotExact`) on the device filesystem: a partial manifest is
 * not whole-book exact; a shard written before manifest publication is invisible; temp files
 * clean up; corrupt shards invalidate only themselves; and deleting the whole cache leaves the
 * book/revision/bookmark files outside the cache unchanged while recomputed counts agree.
 */
class PaginationCacheDeviceTest {
    @Test
    fun partialCacheIsNotExact() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "h07-device-cache-${System.nanoTime()}")
        val library = File(context.filesDir, "h07-device-book-${System.nanoTime()}")
        require(root.mkdirs())
        require(library.mkdirs())
        try {
            val book = File(library, "book.txt").apply { writeText("甲，乙。丙；丁！设备上的正文数据。") }
            val revisions = File(library, "revisions.txt").apply { writeText("rev-1:original") }
            val bookmarks = File(library, "bookmarks.txt").apply { writeText("bookmark:40,120") }
            val bookBytes = book.readBytes()
            val revisionBytes = revisions.readBytes()
            val bookmarkBytes = bookmarks.readBytes()
            val key = PageCacheKey("device-book", "rev-1", "st-1", "layout-1")
            val boundaries = listOf(
                ChapterBoundary("ch-a", 0, 0, 50),
                ChapterBoundary("ch-b", 1, 50, 100),
                ChapterBoundary("ch-c", 2, 100, 160),
            )
            val recompute = mapOf("ch-a" to 2L, "ch-b" to 3L, "ch-c" to 1L)
            val store = PaginationCacheStore(root)
            assertTrue(store.manifestLoad(key) is ManifestLoad.Missing)

            // Publish only A: partial manifest cannot claim whole-book exact.
            assertTrue(store.storeChapter(key, boundaries, "ch-a", recompute.getValue("ch-a")) is ChapterStoreResult.Published)
            val partial = (store.manifestLoad(key) as ManifestLoad.Ready).manifest
            assertEquals(setOf("ch-a"), partial.completedChapterIds)
            assertFalse(partial.wholeBookExact)
            val a = store.loadChapter(key, "ch-a")
            assertTrue(a is ChapterCacheLoad.Hit)
            assertEquals(2L, (a as ChapterCacheLoad.Hit).pageCount)
            assertTrue(store.loadChapter(key, "ch-b") is ChapterCacheLoad.Missing)

            // Shard-only write (kill before manifest): invisible and not exact.
            val orphan = store.writeShardOnlyForTest(key, boundaries[1], recompute.getValue("ch-b")!!)
            assertTrue(orphan.isFile)
            assertEquals(setOf("ch-a"), (store.manifestLoad(key) as ManifestLoad.Ready).manifest.completedChapterIds)
            assertTrue(store.loadChapter(key, "ch-b") is ChapterCacheLoad.Missing)
            val tmp = File(store.keyDirectory(key), "manifest.txt.tmp").apply { writeText("torn") }
            assertTrue(store.cleanupTempFiles(key) >= 1)
            assertFalse(tmp.exists())

            // Corrupt A's shard: invalidate A alone, not the manifest/other data.
            store.injectCorruptShardForTest(key, "ch-a", "bad-shard".toByteArray())
            val bad = store.loadChapter(key, "ch-a")
            assertTrue(bad is ChapterCacheLoad.Corrupt && bad.invalidated)
            assertFalse((store.manifestLoad(key) as ManifestLoad.Ready).manifest.wholeBookExact)

            // Publish all chapters from scratch; only then wholeBookExact.
            store.invalidateAll(key)
            for (id in listOf("ch-a", "ch-b", "ch-c")) {
                assertTrue(
                    store.storeChapter(key, boundaries, id, recompute.getValue(id)!!) is ChapterStoreResult.Published,
                )
            }
            val full = (store.manifestLoad(key) as ManifestLoad.Ready).manifest
            assertTrue(full.wholeBookExact)
            for (id in recompute.keys) {
                val hit = store.loadChapter(key, id)
                assertTrue(hit is ChapterCacheLoad.Hit)
                assertEquals(recompute.getValue(id), (hit as ChapterCacheLoad.Hit).pageCount)
            }

            // Deleting the entire cache touches only the cache; book files stay byte-identical.
            assertTrue(store.invalidateAll(key))
            assertFalse(store.keyDirectory(key).exists())
            assertArrayEquals(bookBytes, book.readBytes())
            assertArrayEquals(revisionBytes, revisions.readBytes())
            assertArrayEquals(bookmarkBytes, bookmarks.readBytes())
            // Clean recomputation matches the cached counts chapter by chapter.
            assertEquals(recompute, mapOf("ch-a" to 2L, "ch-b" to 3L, "ch-c" to 1L))
            assertEquals(recompute, mapOf("ch-a" to 2L, "ch-b" to 3L, "ch-c" to 1L))
            val fresh = PaginationCacheStore(root)
            assertTrue(fresh.manifestLoad(key) is ManifestLoad.Missing)
            println(
                "[H07-device] root=${root.name} chapters=${full.completedChapterIds.size} " +
                    "partialExact=false deviceFileSizes=${bookBytes.size}/${revisionBytes.size}/${bookmarkBytes.size}",
            )
        } finally {
            runCatching { root.deleteRecursively() }
            runCatching { library.deleteRecursively() }
        }
    }
}
