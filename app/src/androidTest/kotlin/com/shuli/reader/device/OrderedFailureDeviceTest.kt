package com.shuli.reader.device

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import reader.layout.AppendFileContent
import reader.layout.AppendRange
import reader.layout.CancellationSignal
import reader.layout.CommitNotification
import reader.layout.ContentPiece
import reader.layout.DirectOrderedExecutor
import reader.layout.EventLog
import reader.layout.FaultCodes
import reader.layout.FileContentSourceProvider
import reader.layout.FileTtsConfigStore
import reader.layout.LatestWinsGate
import reader.layout.NotificationSink
import reader.layout.OrderedExecutor
import reader.layout.PublicationCoordinator
import reader.layout.PublishedVersion
import reader.layout.SaveStatus
import reader.layout.SequenceDecision
import reader.layout.SequenceStore
import reader.layout.SingleOpenContentSourceProvider
import reader.layout.SyncBarrier
import reader.layout.SystemReaderClock
import reader.layout.TtsConfig
import reader.layout.TtsUtteranceGate
import reader.layout.TtsUtteranceId
import reader.layout.VersionMetadataStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit

/**
 * A07 on-device verification: the same ordering/failure protocol as the JVM test, driven
 * through a real temp file with FileDescriptor.sync, real SQLite transactions and a reopened
 * database. Faults are injected only at the documented seams (second sync call, notification
 * delivery, accepted-sequence write); the data path itself is real.
 */
@RunWith(AndroidJUnit4::class)
class OrderedFailureDeviceTest {
    private lateinit var dir: File
    private lateinit var dbFile: File
    private var db: SQLiteDatabase? = null

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "a07-ordered-failure-${System.nanoTime()}").apply { mkdirs() }
        dbFile = File(dir, "library.db")
        db = openDatabase()
    }

    @After
    fun tearDown() {
        db?.close()
        db = null
        dir.deleteRecursively()
    }

    private fun openDatabase(): SQLiteDatabase {
        val database = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        database.execSQL(
            "CREATE TABLE IF NOT EXISTS books (" +
                "book_id TEXT PRIMARY KEY NOT NULL, version INTEGER NOT NULL, " +
                "committed_bytes INTEGER NOT NULL, last_sequence INTEGER NOT NULL)",
        )
        database.execSQL(
            "CREATE TABLE IF NOT EXISTS pieces (" +
                "book_id TEXT NOT NULL, ordinal INTEGER NOT NULL, " +
                "piece_offset INTEGER NOT NULL, piece_length INTEGER NOT NULL, " +
                "PRIMARY KEY(book_id, ordinal))",
        )
        database.execSQL(
            "CREATE TABLE IF NOT EXISTS sequences (" +
                "scope TEXT PRIMARY KEY NOT NULL, reserved INTEGER NOT NULL, accepted INTEGER NOT NULL)",
        )
        return database
    }

    private fun readCommittedText(database: SQLiteDatabase, content: AppendFileContent, bookId: String): String {
        val version = SqliteVersionStore(database).current(bookId) ?: return ""
        return version.pieces.joinToString(separator = "") { piece ->
            String(content.read(bookId, piece.offset, piece.length), Charsets.UTF_8)
        }
    }

    private fun coordinator(
        database: SQLiteDatabase,
        content: AppendFileContent,
        sync: SyncBarrier,
        notifications: NotificationSink,
        journal: EventLog,
        sequences: SequenceStore = SqliteSequenceStore(database),
        executor: OrderedExecutor = DirectOrderedExecutor,
    ): PublicationCoordinator = PublicationCoordinator(
        metadata = SqliteVersionStore(database),
        sequences = sequences,
        content = content,
        sync = sync,
        transactions = SqliteTransactionHook(database),
        notifications = notifications,
        journal = journal,
        executor = executor,
    )

    @Test
    fun orderedFailuresAreObservable() {
        val seed = 0x5A17_2027L
        val journal = EventLog(SystemReaderClock, seed)
        val content = AppendFileContent(dir)
        val sync = FailOnSyncCall(content, failOn = setOf(2))
        val firstNotifications = LoseNotificationCalls(setOf(2))
        val firstDb = db!!
        val firstCoordinator = coordinator(firstDb, content, sync, firstNotifications, journal)

        val firstText = "第一章 渡口\n星桥下的秘密就在渡口。\n"
        val secondText = "第二章 归途\n山路很长，风从远处来。\n"
        val thirdText = "第三章 重逢\n钟声又响了。\n"

        // 1. First save: real append, real force(true), real SQLite commit, notification delivered.
        val first = firstCoordinator.saveNow("book-a", 0L, firstText.toByteArray(Charsets.UTF_8))
        assertEquals(SaveStatus.COMMITTED, first.status)
        assertTrue(first.notified)
        assertEquals(1L, first.committed!!.version)
        assertEquals(firstText, readCommittedText(firstDb, content, "book-a"))
        assertEquals(listOf(1), sync.calls)
        assertEquals(listOf(1L), firstNotifications.deliveredVersions())
        val committedAfterFirst = content.fileFor("book-a").length()
        assertEquals(firstText.toByteArray(Charsets.UTF_8).size.toLong(), committedAfterFirst)

        // 2. Second sync (second save) fails: the old version stays and the unsynced tail is removed.
        val second = firstCoordinator.saveNow("book-a", 1L, secondText.toByteArray(Charsets.UTF_8))
        assertEquals(SaveStatus.SYNC_FAILED, second.status)
        assertFalse(second.isCommitted)
        assertNull(second.committed)
        assertEquals(1L, second.visible!!.version)
        assertEquals(committedAfterFirst, second.visible!!.committedBytes)
        assertEquals(firstText, readCommittedText(firstDb, content, "book-a"))
        assertEquals("unsynced tail must be truncated", committedAfterFirst, content.fileFor("book-a").length())
        assertEquals(listOf(1, 2), sync.calls)
        assertTrue(journal.codes().contains(FaultCodes.SYNC_FAILED))
        assertTrue(journal.codes().contains(FaultCodes.CONTENT_DISCARDED))
        assertEquals(2L, SqliteSequenceStore(firstDb).reserved("save:book-a"))
        assertEquals(1L, SqliteSequenceStore(firstDb).accepted("save:book-a"))

        // 3. Third save commits version 2, but its post-commit notification is lost.
        val third = firstCoordinator.saveNow("book-a", 1L, thirdText.toByteArray(Charsets.UTF_8))
        assertEquals(SaveStatus.COMMITTED_NOTIFY_LOST, third.status)
        assertTrue(third.isCommitted)
        assertFalse(third.notified)
        assertEquals(2L, third.committed!!.version)
        assertEquals(2L, third.visible!!.version)
        assertEquals(2, third.committed!!.pieces.size)
        assertEquals(firstText + thirdText, readCommittedText(firstDb, content, "book-a"))
        assertEquals(listOf(1L), firstNotifications.deliveredVersions())
        assertEquals(listOf(2L), firstNotifications.lostVersions())
        assertEquals(listOf(1, 2, 3), sync.calls)
        assertTrue(journal.codes().contains(FaultCodes.NOTIFICATION_LOST))

        // 4. "Restart": close and reopen the real database. A fresh coordinator sees version 2
        //    and reconciles the notification that was lost after the commit.
        firstDb.close()
        db = openDatabase()
        val reopened = db!!
        val restartedNotifications = LoseNotificationCalls(emptySet())
        val restartedSequences = SqliteSequenceStore(reopened)
        val restartedExecutor = ManualExecutor()
        val restarted = coordinator(
            reopened, content, sync, restartedNotifications, journal,
            sequences = restartedSequences, executor = restartedExecutor,
        )
        assertEquals(2L, restarted.current("book-a")!!.version)
        assertEquals(firstText + thirdText, readCommittedText(reopened, content, "book-a"))
        val reconciled = restarted.reconcile("book-a")
        assertTrue(reconciled.notified)
        assertEquals(2L, reconciled.version!!.version)
        assertEquals(listOf(2L), restartedNotifications.deliveredVersions())
        assertEquals(3L, restartedSequences.reserved("save:book-a"))
        assertEquals(3L, restartedSequences.accepted("save:book-a"))

        // 5. Durable ordering across restart: completions from before the restart stay rejected.
        val gate = LatestWinsGate(restartedSequences, journal)
        assertEquals(SequenceDecision.STALE, gate.evaluate("save:book-a", 2L))
        assertEquals(SequenceDecision.STALE, gate.evaluate("save:book-a", 1L))
        assertEquals(SequenceDecision.DUPLICATE, gate.evaluate("save:book-a", 3L))

        // Newer save finishes first; the older completion arrives afterwards and must not publish.
        val staleFuture = restarted.submitSave("book-a", 2L, "过期保存\n".toByteArray(Charsets.UTF_8))
        val freshFuture = restarted.submitSave("book-a", 2L, "最新保存\n".toByteArray(Charsets.UTF_8))
        restartedExecutor.runLast()
        val fresh = freshFuture.get(5, TimeUnit.SECONDS)
        assertEquals(SaveStatus.COMMITTED, fresh.status)
        assertEquals(5L, fresh.sequence)
        assertEquals(3L, fresh.committed!!.version)
        assertEquals(firstText + thirdText + "最新保存\n", readCommittedText(reopened, content, "book-a"))
        restartedExecutor.runNext()
        val stale = staleFuture.get(5, TimeUnit.SECONDS)
        assertEquals(SaveStatus.STALE, stale.status)
        assertNull(stale.committed)
        assertFalse(stale.isCommitted)
        assertEquals(4L, stale.sequence)
        assertEquals(3L, restarted.current("book-a")!!.version)
        assertEquals(firstText + thirdText + "最新保存\n", readCommittedText(reopened, content, "book-a"))
        assertEquals(listOf(2L, 3L), restartedNotifications.deliveredVersions())
        assertEquals("stale save must not reach the sync seam", 4, sync.calls.size)
        assertEquals("stale save must not append bytes", committedTextLength(firstText, thirdText) + "最新保存\n".toByteArray().size.toLong(), content.fileFor("book-a").length())

        // 6. A queued save cancelled before execution must not append, sync or publish.
        val cancelledSignal = CancellationSignal()
        val cancelledFuture = restarted.submitSave(
            "book-a", 3L, "不应写入\n".toByteArray(Charsets.UTF_8), cancelledSignal,
        )
        cancelledSignal.cancel()
        restartedExecutor.runNext()
        val cancelled = cancelledFuture.get(5, TimeUnit.SECONDS)
        assertEquals(SaveStatus.CANCELLED, cancelled.status)
        assertFalse(cancelled.isCommitted)
        assertEquals(6L, cancelled.sequence)
        assertEquals(4, sync.calls.size)
        assertEquals(3L, restarted.current("book-a")!!.version)
        assertEquals(firstText + thirdText + "最新保存\n", readCommittedText(reopened, content, "book-a"))

        // 7. Real transaction rollback: the version and pieces are written inside the SQLite
        //    transaction, then the accepted-sequence write fails. Everything must roll back.
        val failingSequences = FailOnceMarkAccepted(SqliteSequenceStore(reopened), failOnCall = 1)
        val rollbackNotifications = LoseNotificationCalls(emptySet())
        val rollbackCoordinator = coordinator(
            reopened, content, sync, rollbackNotifications, journal,
            sequences = failingSequences, executor = ManualExecutor(),
        )
        val committedBeforeRollback = restarted.current("book-a")!!.committedBytes
        val rollback = rollbackCoordinator.saveNow("book-a", 3L, "回滚测试\n".toByteArray(Charsets.UTF_8))
        assertEquals(SaveStatus.TRANSACTION_FAILED, rollback.status)
        assertFalse(rollback.isCommitted)
        assertNull(rollback.committed)
        assertEquals(3L, rollback.visible!!.version)
        assertEquals(committedBeforeRollback, rollback.visible!!.committedBytes)
        assertEquals(3, rollback.visible!!.pieces.size)
        assertEquals(3L, restarted.current("book-a")!!.version)
        assertEquals(firstText + thirdText + "最新保存\n", readCommittedText(reopened, content, "book-a"))
        assertEquals(listOf(1), failingSequences.failedCalls)
        assertTrue(
            "transaction-failed bytes stay as an unreferenced tail for collection",
            content.fileFor("book-a").length() > committedBeforeRollback,
        )
        assertTrue(rollbackNotifications.deliveredVersions().isEmpty())
        assertEquals(7L, failingSequences.reserved("save:book-a"))
        assertEquals("the accepted mark rolls back with the metadata", 5L, failingSequences.accepted("save:book-a"))
        assertTrue(journal.codes().contains(FaultCodes.TRANSACTION_FAILED))

        // 8. Content-provider seam: a real temp file, opened once, read with short reads.
        val sourceText = "第一章 渡口\n星桥下的秘密就在渡口。\n"
        File(dir, "incoming.txt").writeText(sourceText, Charsets.UTF_8)
        val provider = SingleOpenContentSourceProvider(FileContentSourceProvider { name -> File(dir, name) }, journal)
        val collected = ByteArrayOutputStream()
        provider.open("incoming.txt").use { source ->
            val buffer = ByteArray(7)
            while (true) {
                val n = source.read(buffer, 0, buffer.size)
                if (n < 0) break
                assertTrue(n in 0..buffer.size)
                collected.write(buffer, 0, n)
            }
        }
        assertEquals(sourceText, collected.toString("UTF-8"))
        val refusal = assertThrows(IllegalStateException::class.java) { provider.open("incoming.txt") }
        assertTrue(refusal.message!!.contains("incoming.txt"))

        // 9. TTS settings seam: a real properties file survives a fresh store instance, and
        //    callbacks from a superseded session are ignored.
        val ttsFile = File(dir, "tts.properties")
        val config = TtsConfig(
            engine = "com.example.tts",
            languageTag = "zh-CN",
            speechRate = 1.25f,
            pitch = 0.95f,
        )
        FileTtsConfigStore(ttsFile, journal).save(config)
        assertEquals(config, FileTtsConfigStore(ttsFile).load())
        val utteranceGate = TtsUtteranceGate(journal)
        val oldUtterance = utteranceGate.attach(TtsUtteranceId(sessionId = 1, contentVersion = 3, sentenceIndex = 4))
        val currentUtterance = utteranceGate.attach(TtsUtteranceId(sessionId = 2, contentVersion = 3, sentenceIndex = 0))
        assertFalse(utteranceGate.onCallback(oldUtterance, "onDone"))
        assertTrue(utteranceGate.onCallback(currentUtterance, "onDone"))
        assertFalse(utteranceGate.onCallback(currentUtterance, "onDone"))

        assertEquals(seed, journal.seed)
        val events = journal.events()
        assertEquals((1L..events.size.toLong()).toList(), events.map { it.sequence })
    }

    private fun committedTextLength(vararg pieces: String): Long =
        pieces.sumOf { it.toByteArray(Charsets.UTF_8).size.toLong() }

    // --- device test fakes for the injected seams only -------------------------------------

    private class ManualExecutor : OrderedExecutor {
        private val tasks = ArrayDeque<Runnable>()

        @Synchronized
        override fun execute(task: Runnable) {
            tasks.addLast(task)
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

    /** Delegates to the real FileDescriptor.sync and fails only on the configured calls. */
    private class FailOnSyncCall(private val delegate: SyncBarrier, private val failOn: Set<Int>) : SyncBarrier {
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
            delegate.sync(bookId, range)
        }
    }

    private class LoseNotificationCalls(private val loseOn: Set<Int>) : NotificationSink {
        private val delivered = ArrayList<CommitNotification>()
        private val lost = ArrayList<CommitNotification>()
        private var calls = 0

        @Synchronized
        override fun onCommitted(notification: CommitNotification) {
            calls += 1
            if (calls in loseOn) {
                lost += notification
                throw IllegalStateException("injected notification loss on call $calls")
            }
            delivered += notification
        }

        @Synchronized
        fun deliveredVersions(): List<Long> = delivered.map { it.version }

        @Synchronized
        fun lostVersions(): List<Long> = lost.map { it.version }
    }

    /** Lets the real accepted-sequence write fail inside the coordinator's SQLite transaction. */
    private class FailOnceMarkAccepted(
        private val delegate: SequenceStore,
        private val failOnCall: Int,
    ) : SequenceStore {
        private var calls = 0
        val failedCalls = ArrayList<Int>()

        @Synchronized
        override fun next(key: String): Long = delegate.next(key)

        @Synchronized
        override fun reserved(key: String): Long = delegate.reserved(key)

        @Synchronized
        override fun accepted(key: String): Long = delegate.accepted(key)

        @Synchronized
        override fun markAccepted(key: String, sequence: Long) {
            calls += 1
            if (calls == failOnCall) {
                failedCalls += calls
                throw IOException("injected metadata write failure on markAccepted call $calls")
            }
            delegate.markAccepted(key, sequence)
        }
    }

    // --- real SQLite-backed implementations of the production seams -------------------------

    private class SqliteTransactionHook(private val db: SQLiteDatabase) : reader.layout.TransactionHook {
        override fun <T> runTransaction(work: () -> T): T {
            db.beginTransaction()
            try {
                val result = work()
                db.setTransactionSuccessful()
                return result
            } finally {
                db.endTransaction()
            }
        }
    }

    private class SqliteVersionStore(private val db: SQLiteDatabase) : VersionMetadataStore {
        override fun current(bookId: String): PublishedVersion? {
            var version = 0L
            var committedBytes = 0L
            var lastSequence = 0L
            var found = false
            db.query(
                "books",
                arrayOf("version", "committed_bytes", "last_sequence"),
                "book_id = ?",
                arrayOf(bookId),
                null,
                null,
                null,
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    found = true
                    version = cursor.getLong(0)
                    committedBytes = cursor.getLong(1)
                    lastSequence = cursor.getLong(2)
                }
            }
            if (!found) return null
            val pieces = ArrayList<ContentPiece>()
            db.query(
                "pieces",
                arrayOf("piece_offset", "piece_length"),
                "book_id = ?",
                arrayOf(bookId),
                null,
                null,
                "ordinal ASC",
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    pieces += ContentPiece(cursor.getLong(0), cursor.getInt(1))
                }
            }
            return PublishedVersion(bookId, version, committedBytes, pieces, lastSequence)
        }

        override fun publish(expectedParent: Long, candidate: PublishedVersion): Boolean {
            val live = current(candidate.bookId)?.version ?: 0L
            if (live != expectedParent) return false
            val values = ContentValues().apply {
                put("book_id", candidate.bookId)
                put("version", candidate.version)
                put("committed_bytes", candidate.committedBytes)
                put("last_sequence", candidate.lastSequence)
            }
            if (expectedParent == 0L) {
                if (db.insertOrThrow("books", null, values) < 0) return false
            } else {
                val updated = db.update(
                    "books",
                    values,
                    "book_id = ? AND version = ?",
                    arrayOf(candidate.bookId, expectedParent.toString()),
                )
                if (updated != 1) return false
            }
            db.delete("pieces", "book_id = ?", arrayOf(candidate.bookId))
            candidate.pieces.forEachIndexed { ordinal, piece ->
                val pieceValues = ContentValues().apply {
                    put("book_id", candidate.bookId)
                    put("ordinal", ordinal)
                    put("piece_offset", piece.offset)
                    put("piece_length", piece.length)
                }
                db.insertOrThrow("pieces", null, pieceValues)
            }
            return true
        }
    }

    private class SqliteSequenceStore(private val db: SQLiteDatabase) : SequenceStore {
        override fun next(key: String): Long {
            db.beginTransaction()
            try {
                db.execSQL(
                    "INSERT OR IGNORE INTO sequences(scope, reserved, accepted) VALUES(?, 0, 0)",
                    arrayOf(key),
                )
                db.execSQL("UPDATE sequences SET reserved = reserved + 1 WHERE scope = ?", arrayOf(key))
                val value = reserved(key)
                db.setTransactionSuccessful()
                return value
            } finally {
                db.endTransaction()
            }
        }

        override fun reserved(key: String): Long = scalar("SELECT reserved FROM sequences WHERE scope = ?", key)

        override fun accepted(key: String): Long = scalar("SELECT accepted FROM sequences WHERE scope = ?", key)

        override fun markAccepted(key: String, sequence: Long) {
            val statement = db.compileStatement(
                "UPDATE sequences SET accepted = ? WHERE scope = ? AND reserved = ? AND accepted < ?",
            )
            val updated = try {
                statement.bindLong(1, sequence)
                statement.bindString(2, key)
                statement.bindLong(3, sequence)
                statement.bindLong(4, sequence)
                statement.executeUpdateDelete()
            } finally {
                statement.close()
            }
            if (updated != 1) {
                throw IOException(
                    "cannot accept sequence $sequence for $key " +
                        "(reserved=${reserved(key)}, accepted=${accepted(key)})",
                )
            }
        }

        private fun scalar(sql: String, key: String): Long =
            db.rawQuery(sql, arrayOf(key)).use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else 0L
            }
    }
}
