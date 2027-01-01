package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class BookStoreConcurrencyTest {

    @Test
    fun `multiple waiters requesting same chapter all wake without deadlock`() {
        val dir = Files.createTempDirectory("slb-waiters").toFile()
        try {
            val cache = File(dir, "waiters.slb")
            val (cf, writer) = ChapterFile.startBuilding(cache, SourceFingerprint.NONE, rulesVersion = 1)
            val waiterCount = 8
            val entered = CountDownLatch(waiterCount)
            val allSucceeded = AtomicInteger(0)
            val pool = Executors.newFixedThreadPool(waiterCount)
            try {
                repeat(waiterCount) {
                    pool.submit {
                        entered.countDown()
                        val ready = cf.awaitChapter(0, 10_000)
                        if (ready && String(cf.readChapter(0)) == "第1章 并发\n正文内容。") {
                            allSucceeded.incrementAndGet()
                        }
                    }
                }
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                Thread.sleep(60)
                writer.onChapter("第1章 并发", hasHeading = true)
                writer.onRawChapter("第1章 并发\n正文内容。".toCharArray())
                writer.complete()

                pool.shutdown()
                assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
                assertEquals(waiterCount, allSucceeded.get())
                assertTrue(cf.isComplete)
            } finally {
                pool.shutdownNow()
                cf.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `writer failure wakes all waiters cleanly`() {
        val dir = Files.createTempDirectory("slb-fail").toFile()
        try {
            val cache = File(dir, "fail.slb")
            val (cf, writer) = ChapterFile.startBuilding(cache, SourceFingerprint.NONE, rulesVersion = 1)
            val chWaiterDone = CountDownLatch(1)
            val fullWaiterDone = CountDownLatch(1)
            val chResult = AtomicBoolean(true)
            val fullResult = AtomicBoolean(true)

            val t1 = Thread {
                chResult.set(cf.awaitChapter(5, 10_000))
                chWaiterDone.countDown()
            }
            val t2 = Thread {
                fullResult.set(cf.awaitComplete(10_000))
                fullWaiterDone.countDown()
            }
            t1.start()
            t2.start()
            Thread.sleep(50)

            val boom = IOException("模拟磁盘写入失败")
            writer.failed(boom)

            assertTrue(chWaiterDone.await(5, TimeUnit.SECONDS))
            assertTrue(fullWaiterDone.await(5, TimeUnit.SECONDS))
            assertFalse(chResult.get())
            assertFalse(fullResult.get())
            assertNotNull(cf.failure)
            assertEquals("模拟磁盘写入失败", cf.failure?.message)
            assertFalse(cache.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `abort wakes all concurrent waiters promptly`() {
        val dir = Files.createTempDirectory("slb-abort-multi").toFile()
        try {
            val cache = File(dir, "abort.slb")
            val (cf, writer) = ChapterFile.startBuilding(cache, SourceFingerprint.NONE, rulesVersion = 1)
            val waiterCount = 4
            val done = CountDownLatch(waiterCount)
            val anyReady = AtomicBoolean(false)
            val pool = Executors.newFixedThreadPool(waiterCount)
            try {
                repeat(waiterCount) { idx ->
                    pool.submit {
                        val ok = if (idx % 2 == 0) cf.awaitChapter(3, 10_000) else cf.awaitComplete(10_000)
                        if (ok) anyReady.set(true)
                        done.countDown()
                    }
                }
                Thread.sleep(50)
                cf.abort()
                assertTrue(done.await(5, TimeUnit.SECONDS))
                assertFalse(anyReady.get())
            } finally {
                writer.failed(IllegalStateException("cleanup"))
                pool.shutdownNow()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `interrupting waiter restores interrupt status and exits promptly`() {
        val dir = Files.createTempDirectory("slb-interrupt").toFile()
        try {
            val cache = File(dir, "interrupt.slb")
            val (cf, writer) = ChapterFile.startBuilding(cache, SourceFingerprint.NONE, rulesVersion = 1)
            try {
                val chReturned = AtomicBoolean(true)
                val chInterrupted = AtomicBoolean(false)
                val t1 = Thread {
                    chReturned.set(cf.awaitChapter(10, 15_000))
                    chInterrupted.set(Thread.currentThread().isInterrupted)
                }
                t1.start()
                Thread.sleep(50)
                t1.interrupt()
                t1.join(5_000)
                assertFalse(t1.isAlive)
                assertFalse(chReturned.get())
                assertTrue("awaitChapter must preserve interrupt flag", chInterrupted.get())

                val fullReturned = AtomicBoolean(true)
                val fullInterrupted = AtomicBoolean(false)
                val t2 = Thread {
                    fullReturned.set(cf.awaitComplete(15_000))
                    fullInterrupted.set(Thread.currentThread().isInterrupted)
                }
                t2.start()
                Thread.sleep(50)
                t2.interrupt()
                t2.join(5_000)
                assertFalse(t2.isAlive)
                assertFalse(fullReturned.get())
                assertTrue("awaitComplete must preserve interrupt flag", fullInterrupted.get())
            } finally {
                writer.failed(IllegalStateException("cleanup"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `zero or negative timeout returns immediately without waiting`() {
        val dir = Files.createTempDirectory("slb-zero-timeout").toFile()
        try {
            val cache = File(dir, "zero.slb")
            val (cf, writer) = ChapterFile.startBuilding(cache, SourceFingerprint.NONE, rulesVersion = 1)
            try {
                val t0 = System.nanoTime()
                assertFalse(cf.awaitChapter(0, 0L))
                assertFalse(cf.awaitChapter(0, -100L))
                assertFalse(cf.awaitComplete(0L))
                assertFalse(cf.awaitComplete(-50L))
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)
                assertTrue("Expected immediate return, took ${elapsedMs}ms", elapsedMs < 500L)
            } finally {
                writer.failed(IllegalStateException("cleanup"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `concurrent readers read 120 chapters accurately while building`() {
        val dir = Files.createTempDirectory("slb-concurrent-read").toFile()
        try {
            val chapterCount = 120
            val expected = (0 until chapterCount).map { i ->
                val title = "第${i + 1}章 并发章"
                val repeatCount = if (i % 7 == 0) 800 else 15
                title + "\n" + "内容_${i}_甲乙丙丁。".repeat(repeatCount)
            }
            val cache = File(dir, "concurrent.slb")
            val (cf, writer) = ChapterFile.startBuilding(cache, SourceFingerprint.NONE, rulesVersion = 1)
            val errors = AtomicInteger(0)
            val readerThreads = 4
            val pool = Executors.newFixedThreadPool(readerThreads)
            val writerThread = Thread {
                try {
                    for (i in 0 until chapterCount) {
                        writer.onChapter("第${i + 1}章 并发章", hasHeading = true)
                        writer.onRawChapter(expected[i].toCharArray())
                    }
                    writer.complete()
                } catch (e: Throwable) {
                    writer.failed(e)
                    errors.incrementAndGet()
                }
            }
            try {
                writerThread.start()
                repeat(readerThreads) { r ->
                    pool.submit {
                        val indices = if (r % 2 == 0) (0 until chapterCount) else (chapterCount - 1 downTo 0)
                        for (i in indices) {
                            if (!cf.awaitChapter(i, 15_000)) {
                                errors.incrementAndGet()
                                return@submit
                            }
                            val actual = String(cf.readChapter(i))
                            if (actual != expected[i]) {
                                errors.incrementAndGet()
                                return@submit
                            }
                        }
                    }
                }
                writerThread.join(15_000)
                assertFalse(writerThread.isAlive)
                pool.shutdown()
                assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS))
                assertTrue(cf.awaitComplete(5_000))
                assertEquals(0, errors.get())
                assertEquals(chapterCount, cf.chapterCount)
            } finally {
                pool.shutdownNow()
                cf.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
