package reader.layout

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.ArrayDeque
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32

/**
 * A07: concurrency and fault seams must make stale completions, the second sync failure,
 * post-commit notification loss, cancellation, content-provider and TTS settings observable
 * deterministically. No sleeps: ordering is driven by a manual executor, a manual clock,
 * latches and scripted sync/notification failures.
 */
class OrderedFailureTest {
    private val fixedSeed = 0x5A17_2027L

    @Test
    fun orderedFailuresAreObservable() {
        val clock = ManualClock(1_000L)
        val journal = EventLog(clock, seed = fixedSeed)
        val gate = LatestWinsGate(InMemorySequenceStore(), journal)
        val requestExecutor = ManualOrderedExecutor()

        // 1. Absolute jump requests: 80% is issued first, 20% second, and the old calculation returns last.
        var visibleTarget = "start"
        val jumpScope = "jump:book:42"
        val firstRequest = gate.issue(jumpScope)
        val secondRequest = gate.issue(jumpScope)
        assertEquals(1L, firstRequest)
        assertEquals(2L, secondRequest)
        requestExecutor.submit {
            if (gate.decide(jumpScope, firstRequest) == SequenceDecision.ACCEPTED) visibleTarget = "80%"
        }
        requestExecutor.submit {
            if (gate.decide(jumpScope, secondRequest) == SequenceDecision.ACCEPTED) visibleTarget = "20%"
        }
        clock.now += 10
        requestExecutor.runLast() // newer request completes first
        assertEquals("20%", visibleTarget)
        clock.now += 10
        requestExecutor.runNext() // old request arrives late and must not move the view
        assertEquals("20%", visibleTarget)

        // Cancelling the newest request must not let it commit, and a stale callback stays stale.
        val cancelledRequest = gate.issue(jumpScope)
        assertEquals(3L, cancelledRequest)
        val cancellation = CancellationSignal()
        requestExecutor.submit {
            if (gate.decide(jumpScope, cancelledRequest, cancellation) == SequenceDecision.ACCEPTED) {
                visibleTarget = "55%"
            }
        }
        cancellation.cancel()
        requestExecutor.runNext()
        assertEquals("20%", visibleTarget)
        assertEquals(3L, gate.latestReserved(jumpScope))
        assertEquals(2L, gate.accepted(jumpScope))

        // 2. Save protocol: the real file/SQLite path is the device test; here the seams are scripted.
        val metadata = InMemoryVersionStore()
        val saves = InMemorySequenceStore()
        val content = MemoryContentAppender()
        val sync = ScriptedSyncBarrier(failOn = setOf(2))
        val notifications = ScriptedNotificationSink(loseOn = setOf(2))
        val saveExecutor = ManualOrderedExecutor()
        val coordinator = PublicationCoordinator(
            metadata = metadata,
            sequences = saves,
            content = content,
            sync = sync,
            transactions = DirectTransactionHook,
            notifications = notifications,
            journal = journal,
            executor = saveExecutor,
        )

        clock.now += 100
        val firstSave = coordinator.submitSave("book-42", 0L, "alpha".toByteArray())
        saveExecutor.runNext()
        val first = firstSave.get(5, TimeUnit.SECONDS)
        assertEquals(SaveStatus.COMMITTED, first.status)
        assertTrue(first.notified)
        assertTrue(first.isCommitted)
        assertEquals(1L, first.committed!!.version)
        assertEquals(1L, first.visible!!.version)
        assertEquals("alpha", committedText(metadata, content, "book-42"))
        assertEquals(listOf(1), sync.calls)
        assertEquals(listOf(1L), notifications.delivered.map { it.version })

        // Second save (second sync call) fails to sync: old version stays, unsynced bytes are not referenced.
        clock.now += 100
        val failedSave = coordinator.submitSave("book-42", 1L, "beta".toByteArray())
        saveExecutor.runNext()
        val failed = failedSave.get(5, TimeUnit.SECONDS)
        assertEquals(SaveStatus.SYNC_FAILED, failed.status)
        assertNull(failed.committed)
        assertFalse(failed.isCommitted)
        val visibleAfterSyncFailure = failed.visible!!
        assertEquals(1L, visibleAfterSyncFailure.version)
        assertEquals(5L, visibleAfterSyncFailure.committedBytes)
        assertEquals("alpha", committedText(metadata, content, "book-42"))
        assertEquals(5, content.length("book-42")) // the unsynced tail was discarded
        assertEquals(listOf(1, 2), sync.calls)
        assertEquals(2L, failed.sequence)
        assertEquals(1L, saves.accepted("save:book-42"))

        // Third save commits version 2, but its post-commit notification is lost.
        clock.now += 100
        val unannouncedSave = coordinator.submitSave("book-42", 1L, "gamma".toByteArray())
        saveExecutor.runNext()
        val unannounced = unannouncedSave.get(5, TimeUnit.SECONDS)
        assertEquals(SaveStatus.COMMITTED_NOTIFY_LOST, unannounced.status)
        assertFalse(unannounced.notified)
        assertTrue(unannounced.isCommitted)
        assertEquals(2L, unannounced.committed!!.version)
        assertEquals(2L, unannounced.visible!!.version)
        assertEquals("alphagamma", committedText(metadata, content, "book-42"))
        assertEquals(2L, metadata.current("book-42")!!.version)
        assertEquals(listOf(1L), notifications.delivered.map { it.version })
        assertEquals(listOf(2L), notifications.lost.map { it.version })

        // "Restart": fresh coordinator objects over the same durable stores see version 2 and reconcile it.
        val restartedSink = ScriptedNotificationSink()
        val restarted = PublicationCoordinator(
            metadata = metadata,
            sequences = saves,
            content = content,
            sync = ScriptedSyncBarrier(),
            transactions = DirectTransactionHook,
            notifications = restartedSink,
            journal = journal,
            executor = ManualOrderedExecutor(),
        )
        assertEquals(2L, restarted.current("book-42")!!.version)
        val reconciled = restarted.reconcile("book-42")
        assertTrue(reconciled.notified)
        assertEquals(2L, reconciled.version!!.version)
        assertEquals(listOf(2L), restartedSink.delivered.map { it.version })

        // 3. A stale save completion arriving after a newer save committed must be rejected.
        clock.now += 100
        val staleSave = coordinator.submitSave("book-42", 2L, "stale".toByteArray())
        val latestSave = coordinator.submitSave("book-42", 2L, "latest".toByteArray())
        saveExecutor.runLast() // newer save commits first
        val latest = latestSave.get(5, TimeUnit.SECONDS)
        assertEquals(SaveStatus.COMMITTED, latest.status)
        assertEquals(5L, latest.sequence)
        assertEquals(3L, latest.committed!!.version)
        assertEquals("alphagammalatest", committedText(metadata, content, "book-42"))
        saveExecutor.runNext() // stale completion arrives late
        val stale = staleSave.get(5, TimeUnit.SECONDS)
        assertEquals(SaveStatus.STALE, stale.status)
        assertNull(stale.committed)
        assertFalse(stale.isCommitted)
        assertEquals(4L, stale.sequence)
        assertEquals(3L, metadata.current("book-42")!!.version)
        assertEquals("alphagammalatest", committedText(metadata, content, "book-42"))
        assertEquals(listOf(1L, 3L), notifications.delivered.map { it.version })
        assertEquals(listOf(2L), notifications.lost.map { it.version })
        assertEquals("stale save must not reach the sync seam", listOf(1, 2, 3, 4), sync.calls)
        assertEquals(16, content.length("book-42")) // alpha (5) + gamma (5) + latest (6)

        // Unified, ordered journal with the fixed seed and deterministic timestamps.
        assertEquals(fixedSeed, journal.seed)
        val events = journal.events()
        assertEquals((1L..events.size.toLong()).toList(), events.map { it.sequence })
        assertTrue(events.zipWithNext().all { (a, b) -> b.atMillis >= a.atMillis })
        assertTrue(events.all { it.atMillis >= 1_000L })
        val codes = journal.codes()
        assertTrue(
            "missing journal entries: $codes",
            codes.containsAll(
                listOf(
                    FaultCodes.LOG_OPENED,
                    FaultCodes.SEQUENCE_ISSUED,
                    FaultCodes.SEQUENCE_ACCEPTED,
                    FaultCodes.SEQUENCE_STALE,
                    FaultCodes.SEQUENCE_CANCELLED,
                    FaultCodes.APPEND_WRITTEN,
                    FaultCodes.SYNC_OK,
                    FaultCodes.SYNC_FAILED,
                    FaultCodes.TRANSACTION_COMMITTED,
                    FaultCodes.NOTIFICATION_DELIVERED,
                    FaultCodes.NOTIFICATION_LOST,
                    FaultCodes.NOTIFICATION_RECONCILED,
                    FaultCodes.CONTENT_DISCARDED,
                    FaultCodes.SAVE_STALE,
                ),
            ),
        )
    }

    @Test
    fun syncedButUnpublishedSaveCannotOverwriteNewerSave() {
        val clock = ManualClock(2_000L)
        val journal = EventLog(clock, seed = fixedSeed)
        val metadata = InMemoryVersionStore()
        val sequences = InMemorySequenceStore()
        val content = MemoryContentAppender()
        val hook = BlockingFirstTransactionHook(DirectTransactionHook)
        val executor = ManualOrderedExecutor()
        val notifications = ScriptedNotificationSink()
        val coordinator = PublicationCoordinator(
            metadata, sequences, content, ScriptedSyncBarrier(), hook, notifications, journal, executor,
        )

        val oldFuture = coordinator.submitSave("book-9", 0L, "OLD".toByteArray())
        val oldWorker = Thread({ executor.runNext() }, "a07-old-save").apply { start() }
        hook.awaitEntered() // old bytes are appended and synced; its metadata transaction has not started

        val newFuture = coordinator.submitSave("book-9", 0L, "NEW".toByteArray())
        val newWorker = Thread({ executor.runNext() }, "a07-new-save").apply { start() }
        hook.release()
        oldWorker.join(5_000)
        newWorker.join(5_000)

        val old = oldFuture.get(5, TimeUnit.SECONDS)
        val new = newFuture.get(5, TimeUnit.SECONDS)
        assertEquals("a synced but unpublished old save must be stale", SaveStatus.STALE, old.status)
        assertFalse(old.isCommitted)
        assertNull(old.committed)
        assertEquals(SaveStatus.COMMITTED, new.status)
        assertEquals(1L, new.committed!!.version)
        // Only the newer piece is referenced; the older save never reaches the version store.
        assertEquals(1, metadata.current("book-9")!!.pieces.size)
        assertEquals("NEW", committedText(metadata, content, "book-9"))
        assertEquals(1L, metadata.current("book-9")!!.version)
        assertEquals(listOf(1L), notifications.delivered.map { it.version })
        assertTrue(journal.codes().contains(FaultCodes.SAVE_STALE))
    }

    @Test
    fun cancellationBeforeExecutionAndAfterSyncPublishesNothing() {
        val clock = ManualClock(3_000L)
        val journal = EventLog(clock, seed = fixedSeed)
        val metadata = InMemoryVersionStore()
        val sequences = InMemorySequenceStore()
        val content = MemoryContentAppender()
        val cancelAfterSync = CancellationSignal()
        val sync = SignalCancellingSyncBarrier(cancelAfterSync)
        val executor = ManualOrderedExecutor()
        val notifications = ScriptedNotificationSink()
        val coordinator = PublicationCoordinator(
            metadata, sequences, content, sync, DirectTransactionHook, notifications, journal, executor,
        )

        // Cancelled while still queued: the task must not append, sync or publish.
        val queued = CancellationSignal()
        val queuedFuture = coordinator.submitSave("book-5", 0L, "never".toByteArray(), queued)
        queued.cancel()
        executor.runNext()
        val queuedOutcome = queuedFuture.get(5, TimeUnit.SECONDS)
        assertEquals(SaveStatus.CANCELLED, queuedOutcome.status)
        assertFalse(queuedOutcome.isCommitted)
        assertEquals(0, sync.calls)
        assertEquals(0, content.length("book-5"))
        assertNull(metadata.current("book-5"))

        // Cancelled after append+sync but before the metadata transaction: synced bytes are discarded.
        val lateFuture = coordinator.submitSave("book-5", 0L, "late".toByteArray(), cancelAfterSync)
        executor.runNext()
        val late = lateFuture.get(5, TimeUnit.SECONDS)
        assertEquals(SaveStatus.CANCELLED, late.status)
        assertNull(late.committed)
        assertEquals(1, sync.calls)
        assertNull(metadata.current("book-5"))
        assertEquals(0, content.length("book-5"))
        assertTrue(journal.codes().contains(FaultCodes.CONTENT_DISCARDED))
        assertTrue(
            journal.events().any {
                it.code == FaultCodes.SAVE_CANCELLED && it.fields["stage"] == "before_transaction"
            },
        )

        // Cancellation must not poison later saves.
        val committedFuture = coordinator.submitSave("book-5", 0L, "ok".toByteArray())
        executor.runNext()
        val committed = committedFuture.get(5, TimeUnit.SECONDS)
        assertEquals(SaveStatus.COMMITTED, committed.status)
        assertEquals(3L, committed.sequence)
        assertEquals(1L, committed.committed!!.version)
        assertEquals("ok", committedText(metadata, content, "book-5"))
        assertEquals(2, sync.calls)
    }

    @Test
    fun contentProviderOpensOnceAndShortReadsReconstructInput() {
        val dir = Files.createTempDirectory("a07-provider").toFile()
        try {
            val clock = ManualClock(4_000L)
            val journal = EventLog(clock, seed = fixedSeed)
            val expected = "第一章 渡口\n星桥下的秘密就在渡口。\n第二章 归途\n".toByteArray(Charsets.UTF_8)
            File(dir, "sample.txt").writeBytes(expected)
            File(dir, "other.txt").writeText("other", Charsets.UTF_8)
            val provider = SingleOpenContentSourceProvider(
                FileContentSourceProvider { name -> File(dir, name) },
                journal,
            )

            val collected = ByteArrayOutputStream()
            provider.open("sample.txt").use { source ->
                assertEquals("sample.txt", source.sourceId)
                val buffer = ByteArray(5) // short reads split UTF-8 sequences across chunks
                while (true) {
                    val n = source.read(buffer, 0, buffer.size)
                    if (n < 0) break
                    assertTrue("read returned more than requested: $n", n in 0..buffer.size)
                    collected.write(buffer, 0, n)
                }
            }
            assertArrayEquals(expected, collected.toByteArray())
            assertTrue(expected.size > 5)

            val refusal = assertThrows(IllegalStateException::class.java) { provider.open("sample.txt") }
            assertTrue(refusal.message!!.contains("sample.txt"))
            assertTrue(journal.codes().contains(FaultCodes.CONTENT_OPENED))
            assertTrue(journal.codes().contains(FaultCodes.CONTENT_OPEN_REFUSED))

            // Another source id is still allowed, and cancellation is observed before reading.
            val cancelled = CancellationSignal().also { it.cancel() }
            provider.open("other.txt").use { source ->
                assertThrows(CancellationException::class.java) {
                    source.read(ByteArray(4), 0, 4, cancelled)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun ttsConfigIsReplaceableAndStaleCallbacksAreIgnored() {
        val dir = Files.createTempDirectory("a07-tts").toFile()
        try {
            val clock = ManualClock(5_000L)
            val journal = EventLog(clock, seed = fixedSeed)
            val file = File(dir, "tts.properties")
            val defaults = FileTtsConfigStore(file).load()
            assertEquals("zh-CN", defaults.languageTag)
            assertEquals(1.0f, defaults.speechRate, 0.0f)
            assertNull(defaults.engine)

            val config = TtsConfig(
                engine = "com.example.tts",
                languageTag = "zh-CN",
                speechRate = 1.35f,
                pitch = 0.9f,
            )
            FileTtsConfigStore(file, journal).save(config)

            // A fresh store (process restart) reads the same settings back.
            assertEquals(config, FileTtsConfigStore(file).load())
            assertTrue(journal.codes().contains(FaultCodes.TTS_CONFIG_SAVED))

            // The store is replaceable: an in-memory store serves the same contract.
            val memory = InMemoryTtsConfigStore(TtsConfig(speechRate = 0.8f))
            assertEquals(0.8f, memory.load().speechRate, 0.0f)
            memory.save(config)
            assertEquals(config, memory.load())

            // Validation is deterministic: invalid values never reach an engine.
            assertThrows(IllegalArgumentException::class.java) { TtsConfig(speechRate = 0f) }
            assertThrows(IllegalArgumentException::class.java) { TtsConfig(pitch = Float.NaN) }
            assertThrows(IllegalArgumentException::class.java) { TtsConfig(languageTag = "  ") }

            // Utterance identity binds session, content version and sentence; stale callbacks are ignored.
            val gate = TtsUtteranceGate(journal)
            val first = gate.attach(TtsUtteranceId(sessionId = 1, contentVersion = 3, sentenceIndex = 7))
            assertEquals("shuli:1:3:7", first)
            assertTrue(gate.onCallback(first, "onStart"))
            val second = gate.attach(TtsUtteranceId(sessionId = 2, contentVersion = 3, sentenceIndex = 0))
            assertEquals("shuli:2:3:0", second)
            assertFalse("an older session's callback must not move the new session", gate.onCallback(first, "onDone"))
            assertTrue(gate.onCallback(second, "onDone"))
            assertFalse("a duplicate terminal callback must be ignored", gate.onCallback(second, "onDone"))
            assertFalse("an utterance that was never attached must be ignored", gate.onCallback("shuli:2:3:1", "onDone"))
            assertFalse("malformed ids must be ignored", gate.onCallback("not-an-utterance", "onDone"))
            assertFalse("null ids must be ignored", gate.onCallback(null, "onError"))
            assertTrue(journal.codes().contains(FaultCodes.TTS_CALLBACK_IGNORED))
            assertTrue(journal.codes().contains(FaultCodes.TTS_CALLBACK_ACCEPTED))
            assertEquals(TtsUtteranceId(1, 3, 7), TtsUtteranceId.decode(first))
            assertNull(TtsUtteranceId.decode("shuli:x:3:7"))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun committedText(
        metadata: VersionMetadataStore,
        content: ContentAppender,
        bookId: String,
    ): String {
        val version = metadata.current(bookId) ?: return ""
        return version.pieces.joinToString(separator = "") { piece ->
            String(content.read(bookId, piece.offset, piece.length), Charsets.UTF_8)
        }
    }

    private class ManualClock(var now: Long) : ReaderClock {
        override fun nowMillis(): Long = now
    }

    /** Test double for the executor seam: tasks stay queued until the test runs them in any order. */
    private class ManualOrderedExecutor : OrderedExecutor {
        private val tasks = ArrayDeque<Runnable>()

        @Synchronized
        override fun execute(task: Runnable) {
            tasks.addLast(task)
        }

        fun submit(block: () -> Unit) {
            execute(Runnable(block))
        }

        fun runNext() {
            val task = synchronized(this) { tasks.removeFirst() }
            task.run()
        }

        fun runLast() {
            val task = synchronized(this) { tasks.removeLast() }
            task.run()
        }
    }

    /** In-memory append-only content, standing in for the device test's real file. */
    private class MemoryContentAppender : ContentAppender {
        private val files = HashMap<String, ByteArrayOutputStream>()

        @Synchronized
        override fun append(bookId: String, bytes: ByteArray): AppendRange {
            val file = files.getOrPut(bookId) { ByteArrayOutputStream() }
            val start = file.size().toLong()
            file.write(bytes)
            return AppendRange(start, bytes.size, CRC32().apply { update(bytes) }.value)
        }

        @Synchronized
        override fun discard(bookId: String, range: AppendRange): Boolean {
            val bytes = files[bookId]?.toByteArray() ?: return false
            if (bytes.size.toLong() != range.end || range.start < 0 || range.start > bytes.size) return false
            val trimmed = ByteArrayOutputStream()
            trimmed.write(bytes, 0, range.start.toInt())
            files[bookId] = trimmed
            return true
        }

        @Synchronized
        override fun read(bookId: String, offset: Long, length: Int): ByteArray {
            val bytes = files[bookId]?.toByteArray() ?: return ByteArray(0)
            if (offset < 0 || offset >= bytes.size || length <= 0) return ByteArray(0)
            val end = minOf(bytes.size.toLong(), offset + length).toInt()
            return bytes.copyOfRange(offset.toInt(), end)
        }

        @Synchronized
        fun length(bookId: String): Int = files[bookId]?.size() ?: 0
    }

    /** Sync seam double: records calls and throws IOException on the configured calls. */
    private class ScriptedSyncBarrier(private val failOn: Set<Int> = emptySet()) : SyncBarrier {
        private val recorded = ArrayList<Int>()
        val calls: List<Int>
            get() = synchronized(recorded) { recorded.toList() }

        override fun sync(bookId: String, range: AppendRange) {
            val call = synchronized(recorded) {
                val next = recorded.size + 1
                recorded += next
                next
            }
            if (call in failOn) throw IOException("injected sync failure on call $call")
        }
    }

    /** Sync seam double that cancels the next save after the sync succeeds. */
    private class SignalCancellingSyncBarrier(private val signal: CancellationSignal) : SyncBarrier {
        @Volatile
        var calls: Int = 0
            private set

        override fun sync(bookId: String, range: AppendRange) {
            calls += 1
            signal.cancel()
        }
    }

    /** Notification seam double: throws on the configured deliveries to simulate a lost notification. */
    private class ScriptedNotificationSink(private val loseOn: Set<Int> = emptySet()) : NotificationSink {
        private val deliveredList = ArrayList<CommitNotification>()
        private val lostList = ArrayList<CommitNotification>()
        private var calls = 0

        val delivered: List<CommitNotification>
            get() = synchronized(this) { deliveredList.toList() }
        val lost: List<CommitNotification>
            get() = synchronized(this) { lostList.toList() }

        override fun onCommitted(notification: CommitNotification) {
            val call = synchronized(this) {
                calls += 1
                calls
            }
            if (call in loseOn) {
                synchronized(this) { lostList += notification }
                throw IllegalStateException("injected notification loss on call $call")
            }
            synchronized(this) { deliveredList += notification }
        }
    }

    /** Transaction seam double: blocks the first save just before its transaction starts. */
    private class BlockingFirstTransactionHook(private val delegate: TransactionHook) : TransactionHook {
        private val entered = CountDownLatch(1)
        private val release = CountDownLatch(1)
        private val calls = AtomicInteger()

        fun awaitEntered() {
            assertTrue("first save never reached the transaction seam", entered.await(5, TimeUnit.SECONDS))
        }

        fun release() {
            release.countDown()
        }

        override fun <T> runTransaction(work: () -> T): T {
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                assertTrue("transaction seam was never released", release.await(5, TimeUnit.SECONDS))
            }
            return delegate.runTransaction(work)
        }
    }
}
