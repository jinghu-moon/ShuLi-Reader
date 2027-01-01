package reader.layout

import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Properties
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.zip.CRC32

/**
 * A07 concurrency and fault-injection seams.
 *
 * Production callers use the defaults in this file (system clock, direct or single-thread
 * executor, real append-only files, direct transaction hook, recording notification sink,
 * real file content provider, properties-file TTS settings). Tests inject fakes for the
 * clock, the executor, the file sync barrier, the metadata transaction, the notification
 * sink, the content provider and TTS settings so every ordering and failure below is
 * deterministic. No wall-clock sleeps are required to observe them.
 *
 * Ordering rule: only the newest issued sequence for a scope may commit. Saves additionally
 * hold a per-book write lock across append -> sync -> metadata transaction, publish with a
 * compare-and-set on the parent version, and never let a failed notification undo a commit.
 */
fun interface ReaderClock {
    fun nowMillis(): Long
}

object SystemReaderClock : ReaderClock {
    override fun nowMillis(): Long = System.currentTimeMillis()
}

/** One observable step in the A07 fault/concurrency journal. */
data class FaultEvent(
    val sequence: Long,
    val atMillis: Long,
    val code: String,
    val fields: Map<String, String>,
)

/**
 * Unified, thread-safe event journal for the A07 seams. [seed] is recorded with the log so a
 * generated input can be replayed unchanged; it never affects ordering.
 */
class EventLog(
    private val clock: ReaderClock = SystemReaderClock,
    val seed: Long = DEFAULT_SEED,
) {
    private val lock = Any()
    private var nextSequence = 0L
    private val entries = ArrayList<FaultEvent>()

    init {
        record(FaultCodes.LOG_OPENED, "seed" to seed)
    }

    fun record(code: String, vararg fields: Pair<String, Any?>): FaultEvent = synchronized(lock) {
        val event = FaultEvent(
            sequence = ++nextSequence,
            atMillis = clock.nowMillis(),
            code = code,
            fields = fields.associate { (key, value) -> key to value.toString() },
        )
        entries += event
        event
    }

    fun events(): List<FaultEvent> = synchronized(lock) { entries.toList() }

    fun codes(): List<String> = events().map { it.code }

    fun contains(code: String): Boolean = events().any { it.code == code }

    companion object {
        const val DEFAULT_SEED: Long = 20_270_101L
    }
}

object FaultCodes {
    const val LOG_OPENED = "log.opened"
    const val SEQUENCE_ISSUED = "sequence.issued"
    const val SEQUENCE_ACCEPTED = "sequence.accepted"
    const val SEQUENCE_STALE = "sequence.stale"
    const val SEQUENCE_DUPLICATE = "sequence.duplicate"
    const val SEQUENCE_CANCELLED = "sequence.cancelled"
    const val SAVE_CANCELLED = "save.cancelled"
    const val SAVE_STALE = "save.stale"
    const val SAVE_REJECTED = "save.rejected"
    const val SAVE_CONFLICT = "save.conflict"
    const val APPEND_WRITTEN = "append.written"
    const val APPEND_FAILED = "append.failed"
    const val SYNC_OK = "sync.ok"
    const val SYNC_FAILED = "sync.failed"
    const val TRANSACTION_COMMITTED = "transaction.committed"
    const val TRANSACTION_FAILED = "transaction.failed"
    const val NOTIFICATION_DELIVERED = "notification.delivered"
    const val NOTIFICATION_LOST = "notification.lost"
    const val NOTIFICATION_RECONCILED = "notification.reconciled"
    const val CONTENT_DISCARDED = "content.discarded"
    const val CONTENT_DISCARD_FAILED = "content.discard_failed"
    const val CONTENT_ORPHAN_RETAINED = "content.orphan_retained"
    const val CONTENT_OPENED = "content.opened"
    const val CONTENT_OPEN_REFUSED = "content.open_refused"
    const val TTS_CONFIG_SAVED = "tts.config_saved"
    const val TTS_CONFIG_UNREADABLE = "tts.config_unreadable"
    const val TTS_UTTERANCE_ATTACHED = "tts.utterance_attached"
    const val TTS_CALLBACK_ACCEPTED = "tts.callback_accepted"
    const val TTS_CALLBACK_IGNORED = "tts.callback_ignored"
}

/** Cooperative cancellation flag shared by a request/save and the work that serves it. */
class CancellationSignal {
    @Volatile private var cancelled = false

    fun cancel() {
        cancelled = true
    }

    val isCancelled: Boolean get() = cancelled

    fun throwIfCancelled() {
        if (cancelled) throw java.util.concurrent.CancellationException("cancelled")
    }
}

/** Scheduling seam. Result ordering is enforced by [LatestWinsGate], not by the executor. */
fun interface OrderedExecutor {
    fun execute(task: Runnable)
}

/** Runs tasks on the calling thread in submission order. */
object DirectOrderedExecutor : OrderedExecutor {
    override fun execute(task: Runnable) {
        task.run()
    }
}

/** Production default for background saves: one daemon thread, tasks start in submission order. */
class SingleThreadOrderedExecutor(threadName: String = "shuli-ordered") : OrderedExecutor, Closeable {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, threadName).apply { isDaemon = true }
    }

    override fun execute(task: Runnable) {
        executor.execute(task)
    }

    override fun close() {
        executor.shutdownNow()
    }
}

/**
 * Durable ordering counter for one logical scope (an absolute jump, a save stream).
 * Implementations must keep [next] strictly increasing across process restarts and must
 * persist [markAccepted] in the same transaction as any metadata it orders.
 */
interface SequenceStore {
    fun next(key: String): Long
    fun reserved(key: String): Long
    fun accepted(key: String): Long
    fun markAccepted(key: String, sequence: Long)
}

class InMemorySequenceStore : SequenceStore {
    private val reserved = HashMap<String, Long>()
    private val accepted = HashMap<String, Long>()

    @Synchronized
    override fun next(key: String): Long {
        val value = (reserved[key] ?: 0L) + 1
        reserved[key] = value
        return value
    }

    @Synchronized
    override fun reserved(key: String): Long = reserved[key] ?: 0L

    @Synchronized
    override fun accepted(key: String): Long = accepted[key] ?: 0L

    @Synchronized
    override fun markAccepted(key: String, sequence: Long) {
        require(sequence <= (reserved[key] ?: 0L)) { "sequence $sequence was never reserved for $key" }
        if (sequence > (accepted[key] ?: 0L)) accepted[key] = sequence
    }
}

enum class SequenceDecision { ACCEPTED, DUPLICATE, STALE, CANCELLED }

/**
 * Latest-wins gate. Only the most recently issued sequence for a scope may commit; older
 * completions are stale, cancelled work never commits and an already accepted sequence is
 * reported as a duplicate. [evaluate] checks without mutating so a save can commit its
 * sequence in the same metadata transaction as the version; [decide] checks and accepts.
 */
class LatestWinsGate(
    private val store: SequenceStore,
    private val journal: EventLog? = null,
) {
    @Synchronized
    fun issue(scope: String): Long {
        val sequence = store.next(scope)
        journal?.record(FaultCodes.SEQUENCE_ISSUED, "scope" to scope, "sequence" to sequence)
        return sequence
    }

    @Synchronized
    fun evaluate(scope: String, sequence: Long, cancellation: CancellationSignal? = null): SequenceDecision {
        if (cancellation?.isCancelled == true) {
            journal?.record(FaultCodes.SEQUENCE_CANCELLED, "scope" to scope, "sequence" to sequence)
            return SequenceDecision.CANCELLED
        }
        val reserved = store.reserved(scope)
        val accepted = store.accepted(scope)
        return when {
            sequence != reserved -> {
                journal?.record(
                    FaultCodes.SEQUENCE_STALE,
                    "scope" to scope,
                    "sequence" to sequence,
                    "reserved" to reserved,
                )
                SequenceDecision.STALE
            }
            sequence <= accepted -> {
                journal?.record(
                    FaultCodes.SEQUENCE_DUPLICATE,
                    "scope" to scope,
                    "sequence" to sequence,
                    "accepted" to accepted,
                )
                SequenceDecision.DUPLICATE
            }
            else -> SequenceDecision.ACCEPTED
        }
    }

    @Synchronized
    fun markAccepted(scope: String, sequence: Long, record: Boolean = true) {
        val reserved = store.reserved(scope)
        check(sequence == reserved) { "sequence $sequence is not the latest reserved ($reserved) for $scope" }
        store.markAccepted(scope, sequence)
        if (record) journal?.record(FaultCodes.SEQUENCE_ACCEPTED, "scope" to scope, "sequence" to sequence)
    }

    /** Checks and, when accepted, records the sequence as accepted (latest-wins requests). */
    @Synchronized
    fun decide(scope: String, sequence: Long, cancellation: CancellationSignal? = null): SequenceDecision {
        val decision = evaluate(scope, sequence, cancellation)
        if (decision == SequenceDecision.ACCEPTED) markAccepted(scope, sequence)
        return decision
    }

    @Synchronized
    fun latestReserved(scope: String): Long = store.reserved(scope)

    @Synchronized
    fun accepted(scope: String): Long = store.accepted(scope)
}

data class ContentPiece(val offset: Long, val length: Int)

data class AppendRange(val start: Long, val length: Int, val checksum: Long) {
    val end: Long get() = start + length
}

/** Append-only content target; never publishes metadata and returns the real append region. */
interface ContentAppender {
    fun append(bookId: String, bytes: ByteArray): AppendRange

    /** Removes [range] only when it is the current tail; returns true when bytes were removed. */
    fun discard(bookId: String, range: AppendRange): Boolean

    fun read(bookId: String, offset: Long, length: Int): ByteArray
}

/** File sync boundary: production forces the OS cache; tests fail or block specific calls. */
fun interface SyncBarrier {
    fun sync(bookId: String, range: AppendRange)
}

/** Real append-only byte store with CRC32 ranges. [directory] must be app-private. */
class AppendFileContent(private val directory: File) : ContentAppender, SyncBarrier {
    fun fileFor(bookId: String): File = File(directory, fileName(bookId))

    private fun fileName(bookId: String): String =
        bookId.map { ch -> if (ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == '.') ch else '_' }
            .joinToString("") + ".bin"

    @Synchronized
    override fun append(bookId: String, bytes: ByteArray): AppendRange {
        directory.mkdirs()
        RandomAccessFile(fileFor(bookId), "rw").use { raf ->
            val start = raf.length()
            raf.seek(start)
            raf.write(bytes)
            return AppendRange(start, bytes.size, CRC32().apply { update(bytes) }.value)
        }
    }

    @Synchronized
    override fun discard(bookId: String, range: AppendRange): Boolean {
        val file = fileFor(bookId)
        if (!file.isFile) return false
        RandomAccessFile(file, "rw").use { raf ->
            if (raf.length() != range.end) return false
            raf.setLength(range.start)
            return true
        }
    }

    @Synchronized
    override fun read(bookId: String, offset: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val file = fileFor(bookId)
        if (!file.isFile) return ByteArray(0)
        RandomAccessFile(file, "r").use { raf ->
            if (offset < 0 || offset >= raf.length()) return ByteArray(0)
            val count = minOf(length.toLong(), raf.length() - offset).toInt()
            val bytes = ByteArray(count)
            raf.seek(offset)
            raf.readFully(bytes)
            return bytes
        }
    }

    /** Forces every byte up to [range] to stable storage: production default for [SyncBarrier]. */
    @Synchronized
    override fun sync(bookId: String, range: AppendRange) {
        RandomAccessFile(fileFor(bookId), "rw").use { raf ->
            if (raf.length() < range.end) {
                throw IOException("content file shorter than append range: ${raf.length()} < ${range.end}")
            }
            raf.fd.sync()
        }
    }
}

data class PublishedVersion(
    val bookId: String,
    val version: Long,
    val committedBytes: Long,
    val pieces: List<ContentPiece>,
    val lastSequence: Long,
)

/**
 * Metadata publication boundary. [publish] must compare the current version with
 * [expectedParent], return false when it no longer matches, and run inside the caller's
 * [TransactionHook] so the version root, pieces and sequence acceptance commit atomically.
 */
interface VersionMetadataStore {
    fun current(bookId: String): PublishedVersion?
    fun publish(expectedParent: Long, candidate: PublishedVersion): Boolean
}

/** Production/reference default: one process, no persistence. Sequential device storage uses SQLite. */
class InMemoryVersionStore : VersionMetadataStore {
    private val versions = HashMap<String, PublishedVersion>()

    @Synchronized
    override fun current(bookId: String): PublishedVersion? = versions[bookId]

    @Synchronized
    override fun publish(expectedParent: Long, candidate: PublishedVersion): Boolean {
        val live = versions[candidate.bookId]
        if ((live?.version ?: 0L) != expectedParent) return false
        versions[candidate.bookId] = candidate
        return true
    }
}

/** Metadata transaction boundary. Returning normally commits; throwing rolls back. */
interface TransactionHook {
    fun <T> runTransaction(work: () -> T): T
}

/** Production default when the metadata store is already atomic on its own. */
object DirectTransactionHook : TransactionHook {
    override fun <T> runTransaction(work: () -> T): T = work()
}

data class CommitNotification(
    val bookId: String,
    val version: Long,
    val sequence: Long,
    val committedBytes: Long,
)

/** Post-commit notification boundary. Throwing means the notification was lost, not the commit. */
fun interface NotificationSink {
    fun onCommitted(notification: CommitNotification)
}

/** Production default sink: keeps delivered notifications for reader-session reconciliation. */
class RecordingNotificationSink : NotificationSink {
    private val delivered = ArrayList<CommitNotification>()

    @Synchronized
    override fun onCommitted(notification: CommitNotification) {
        delivered += notification
    }

    @Synchronized
    fun notifications(): List<CommitNotification> = delivered.toList()
}

enum class SaveStatus {
    COMMITTED,
    COMMITTED_NOTIFY_LOST,
    STALE,
    DUPLICATE,
    CANCELLED,
    CONFLICT,
    APPEND_FAILED,
    SYNC_FAILED,
    TRANSACTION_FAILED,
}

/**
 * Result of one save attempt. [committed] is non-null only when this attempt published a
 * version; [visible] is the metadata root a reader would open after the attempt.
 */
data class SaveOutcome(
    val sequence: Long,
    val status: SaveStatus,
    val committed: PublishedVersion?,
    val visible: PublishedVersion?,
    val notified: Boolean = false,
    val detail: String? = null,
) {
    val isCommitted: Boolean
        get() = status == SaveStatus.COMMITTED || status == SaveStatus.COMMITTED_NOTIFY_LOST
}

data class ReconcileOutcome(
    val version: PublishedVersion?,
    val notified: Boolean,
    val detail: String? = null,
)

/**
 * Ordered publication protocol for one logical save stream per book:
 *
 * 1. take the per-book write lock and reject stale/cancelled work before touching the file;
 * 2. append bytes to the content file and force them to disk through [SyncBarrier];
 *    a failed sync never reaches the metadata transaction and the unreferenced tail is discarded;
 * 3. inside [TransactionHook], re-check the latest sequence, compare the parent version, publish
 *    the new root and record the accepted sequence in the same transaction;
 * 4. after commit, notify through [NotificationSink]. A lost notification is reported as
 *    [SaveStatus.COMMITTED_NOTIFY_LOST]; readers still open the new version and [reconcile] retries it.
 *
 * A transaction failure is ambiguous about whether the commit happened, so appended bytes are
 * left unreferenced for background collection instead of being truncated.
 */
class PublicationCoordinator(
    private val metadata: VersionMetadataStore,
    private val sequences: SequenceStore,
    private val content: ContentAppender,
    private val sync: SyncBarrier,
    private val transactions: TransactionHook,
    private val notifications: NotificationSink,
    private val journal: EventLog,
    private val executor: OrderedExecutor = DirectOrderedExecutor,
) {
    private val gate = LatestWinsGate(sequences, journal)
    private val bookLocks = ConcurrentHashMap<String, Any>()

    fun saveScope(bookId: String): String = "save:$bookId"

    fun current(bookId: String): PublishedVersion? = metadata.current(bookId)

    /** Issues a sequence and runs the protocol on the calling thread. */
    fun saveNow(
        bookId: String,
        expectedParent: Long,
        bytes: ByteArray,
        cancellation: CancellationSignal? = null,
    ): SaveOutcome {
        val sequence = gate.issue(saveScope(bookId))
        return runSave(bookId, expectedParent, sequence, bytes, cancellation)
    }

    /** Issues a sequence, queues the protocol on [executor] and completes with its outcome. */
    fun submitSave(
        bookId: String,
        expectedParent: Long,
        bytes: ByteArray,
        cancellation: CancellationSignal? = null,
    ): CompletableFuture<SaveOutcome> {
        val sequence = gate.issue(saveScope(bookId))
        val future = CompletableFuture<SaveOutcome>()
        try {
            executor.execute(Runnable {
                try {
                    future.complete(runSave(bookId, expectedParent, sequence, bytes, cancellation))
                } catch (t: Throwable) {
                    future.completeExceptionally(t)
                }
            })
        } catch (t: Throwable) {
            future.completeExceptionally(t)
        }
        return future
    }

    /**
     * Delivers the committed root to a (re)attached reader session. Notification payloads carry
     * the committed version, so this is also how a lost post-commit notification is recovered
     * after restart. It never changes the committed root.
     */
    fun reconcile(bookId: String): ReconcileOutcome {
        val version = metadata.current(bookId)
            ?: return ReconcileOutcome(null, notified = false, detail = "no committed version")
        val notification = CommitNotification(bookId, version.version, version.lastSequence, version.committedBytes)
        return try {
            notifications.onCommitted(notification)
            journal.record(
                FaultCodes.NOTIFICATION_RECONCILED,
                "book" to bookId,
                "version" to version.version,
                "sequence" to version.lastSequence,
                "bytes" to version.committedBytes,
            )
            ReconcileOutcome(version, notified = true)
        } catch (e: Exception) {
            journal.record(
                FaultCodes.NOTIFICATION_LOST,
                "book" to bookId,
                "version" to version.version,
                "sequence" to version.lastSequence,
                "stage" to "reconcile",
                "error" to errorText(e),
            )
            ReconcileOutcome(version, notified = false, detail = errorText(e))
        }
    }

    private fun runSave(
        bookId: String,
        expectedParent: Long,
        sequence: Long,
        bytes: ByteArray,
        cancellation: CancellationSignal?,
    ): SaveOutcome {
        val lock = bookLocks.computeIfAbsent(bookId) { Any() }
        val outcome: SaveOutcome
        synchronized(lock) {
            outcome = saveUnderLock(bookId, expectedParent, sequence, bytes, cancellation)
        }
        // The lock is released before notifying a reader session so UI work cannot stall writers.
        if (!outcome.isCommitted) return outcome
        return notifyCommitted(bookId, outcome)
    }

    private fun saveUnderLock(
        bookId: String,
        expectedParent: Long,
        sequence: Long,
        bytes: ByteArray,
        cancellation: CancellationSignal?,
    ): SaveOutcome {
        val scope = saveScope(bookId)
        if (cancellation?.isCancelled == true) {
            journal.record(
                FaultCodes.SAVE_CANCELLED,
                "book" to bookId,
                "sequence" to sequence,
                "stage" to "start",
            )
            return failure(bookId, sequence, SaveStatus.CANCELLED)
        }
        val earlyDecision = gate.evaluate(scope, sequence, cancellation)
        if (earlyDecision != SequenceDecision.ACCEPTED) {
            logRejection(bookId, sequence, "precheck", earlyDecision)
            return failure(bookId, sequence, statusFor(earlyDecision), decisionDetail(earlyDecision))
        }
        val before = metadata.current(bookId)
        if ((before?.version ?: 0L) != expectedParent) {
            journal.record(
                FaultCodes.SAVE_CONFLICT,
                "book" to bookId,
                "sequence" to sequence,
                "stage" to "precheck",
                "expectedParent" to expectedParent,
                "currentVersion" to (before?.version ?: 0L),
            )
            return failure(bookId, sequence, SaveStatus.CONFLICT, "parent $expectedParent is not current")
        }

        val range = try {
            content.append(bookId, bytes)
        } catch (e: Exception) {
            journal.record(
                FaultCodes.APPEND_FAILED,
                "book" to bookId,
                "sequence" to sequence,
                "error" to errorText(e),
            )
            return failure(bookId, sequence, SaveStatus.APPEND_FAILED, errorText(e))
        }
        val committedBefore = before?.committedBytes ?: 0L
        if (range.length != bytes.size || range.start < committedBefore) {
            val detail = "invalid append range start=${range.start} length=${range.length} " +
                "expectedLength=${bytes.size} committed=$committedBefore"
            journal.record(
                FaultCodes.APPEND_FAILED,
                "book" to bookId,
                "sequence" to sequence,
                "error" to detail,
            )
            return failure(bookId, sequence, SaveStatus.APPEND_FAILED, detail)
        }
        journal.record(
            FaultCodes.APPEND_WRITTEN,
            "book" to bookId,
            "sequence" to sequence,
            "start" to range.start,
            "length" to range.length,
            "checksum" to range.checksum,
        )

        if (cancellation?.isCancelled == true) {
            journal.record(
                FaultCodes.SAVE_CANCELLED,
                "book" to bookId,
                "sequence" to sequence,
                "stage" to "before_sync",
            )
            discardUnreferenced(bookId, range)
            return failure(bookId, sequence, SaveStatus.CANCELLED)
        }
        try {
            sync.sync(bookId, range)
        } catch (e: Exception) {
            journal.record(
                FaultCodes.SYNC_FAILED,
                "book" to bookId,
                "sequence" to sequence,
                "start" to range.start,
                "length" to range.length,
                "error" to errorText(e),
            )
            // Sync failed before any metadata referenced these bytes, so the tail is safe to discard.
            discardUnreferenced(bookId, range)
            return failure(bookId, sequence, SaveStatus.SYNC_FAILED, errorText(e))
        }
        journal.record(
            FaultCodes.SYNC_OK,
            "book" to bookId,
            "sequence" to sequence,
            "start" to range.start,
            "length" to range.length,
        )

        if (cancellation?.isCancelled == true) {
            journal.record(
                FaultCodes.SAVE_CANCELLED,
                "book" to bookId,
                "sequence" to sequence,
                "stage" to "before_transaction",
            )
            discardUnreferenced(bookId, range)
            return failure(bookId, sequence, SaveStatus.CANCELLED)
        }

        val txResult: TxResult = try {
            transactions.runTransaction {
                val decision = gate.evaluate(scope, sequence, cancellation)
                if (decision != SequenceDecision.ACCEPTED) {
                    TxResult.Rejected(decision)
                } else {
                    val live = metadata.current(bookId)
                    if ((live?.version ?: 0L) != expectedParent) {
                        TxResult.Conflict(live?.version ?: 0L)
                    } else {
                        val candidate = PublishedVersion(
                            bookId = bookId,
                            version = expectedParent + 1,
                            committedBytes = range.end,
                            pieces = (live?.pieces ?: emptyList()) + ContentPiece(range.start, range.length),
                            lastSequence = sequence,
                        )
                        if (metadata.publish(expectedParent, candidate)) {
                            gate.markAccepted(scope, sequence, record = false)
                            TxResult.Published(candidate)
                        } else {
                            TxResult.Conflict(live?.version ?: 0L)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            journal.record(
                FaultCodes.TRANSACTION_FAILED,
                "book" to bookId,
                "sequence" to sequence,
                "error" to errorText(e),
            )
            // Whether the transaction committed is ambiguous; keep the appended bytes as an
            // unreferenced tail for background collection instead of risking committed content.
            return failure(bookId, sequence, SaveStatus.TRANSACTION_FAILED, errorText(e))
        }

        return when (txResult) {
            is TxResult.Published -> {
                journal.record(
                    FaultCodes.TRANSACTION_COMMITTED,
                    "book" to bookId,
                    "sequence" to sequence,
                    "version" to txResult.version.version,
                    "bytes" to txResult.version.committedBytes,
                    "pieces" to txResult.version.pieces.size,
                )
                SaveOutcome(
                    sequence = sequence,
                    status = SaveStatus.COMMITTED,
                    committed = txResult.version,
                    visible = metadata.current(bookId),
                    notified = false,
                )
            }
            is TxResult.Rejected -> {
                logRejection(bookId, sequence, "commit", txResult.decision)
                discardUnreferenced(bookId, range)
                failure(bookId, sequence, statusFor(txResult.decision), decisionDetail(txResult.decision))
            }
            is TxResult.Conflict -> {
                journal.record(
                    FaultCodes.SAVE_CONFLICT,
                    "book" to bookId,
                    "sequence" to sequence,
                    "stage" to "commit",
                    "expectedParent" to expectedParent,
                    "currentVersion" to txResult.currentVersion,
                )
                discardUnreferenced(bookId, range)
                failure(bookId, sequence, SaveStatus.CONFLICT, "parent $expectedParent is no longer current")
            }
        }
    }

    private fun notifyCommitted(bookId: String, outcome: SaveOutcome): SaveOutcome {
        val published = outcome.committed ?: return outcome
        val notification = CommitNotification(bookId, published.version, outcome.sequence, published.committedBytes)
        return try {
            notifications.onCommitted(notification)
            journal.record(
                FaultCodes.NOTIFICATION_DELIVERED,
                "book" to bookId,
                "version" to published.version,
                "sequence" to outcome.sequence,
            )
            outcome.copy(status = SaveStatus.COMMITTED, notified = true, detail = null)
        } catch (e: Exception) {
            journal.record(
                FaultCodes.NOTIFICATION_LOST,
                "book" to bookId,
                "version" to published.version,
                "sequence" to outcome.sequence,
                "stage" to "post_commit",
                "error" to errorText(e),
            )
            outcome.copy(
                status = SaveStatus.COMMITTED_NOTIFY_LOST,
                notified = false,
                detail = "post-commit notification lost: ${errorText(e)}",
            )
        }
    }

    private fun failure(bookId: String, sequence: Long, status: SaveStatus, detail: String? = null): SaveOutcome =
        SaveOutcome(
            sequence = sequence,
            status = status,
            committed = null,
            visible = metadata.current(bookId),
            notified = false,
            detail = detail,
        )

    /**
     * Discards [range] only when every byte lies beyond the committed upper bound. Bytes below
     * it belong to committed pieces or an older orphan and are left for background collection.
     */
    private fun discardUnreferenced(bookId: String, range: AppendRange) {
        val committed = metadata.current(bookId)?.committedBytes ?: 0L
        if (range.start < committed) {
            journal.record(
                FaultCodes.CONTENT_ORPHAN_RETAINED,
                "book" to bookId,
                "start" to range.start,
                "length" to range.length,
                "reason" to "overlaps_committed_range",
            )
            return
        }
        try {
            if (content.discard(bookId, range)) {
                journal.record(
                    FaultCodes.CONTENT_DISCARDED,
                    "book" to bookId,
                    "start" to range.start,
                    "length" to range.length,
                )
            } else {
                journal.record(
                    FaultCodes.CONTENT_ORPHAN_RETAINED,
                    "book" to bookId,
                    "start" to range.start,
                    "length" to range.length,
                    "reason" to "not_at_tail",
                )
            }
        } catch (e: Exception) {
            journal.record(
                FaultCodes.CONTENT_DISCARD_FAILED,
                "book" to bookId,
                "start" to range.start,
                "length" to range.length,
                "error" to errorText(e),
            )
        }
    }

    private fun logRejection(bookId: String, sequence: Long, stage: String, decision: SequenceDecision) {
        when (decision) {
            SequenceDecision.STALE -> journal.record(
                FaultCodes.SAVE_STALE,
                "book" to bookId,
                "sequence" to sequence,
                "stage" to stage,
            )
            SequenceDecision.CANCELLED -> journal.record(
                FaultCodes.SAVE_CANCELLED,
                "book" to bookId,
                "sequence" to sequence,
                "stage" to stage,
            )
            SequenceDecision.DUPLICATE -> journal.record(
                FaultCodes.SAVE_REJECTED,
                "book" to bookId,
                "sequence" to sequence,
                "stage" to stage,
                "reason" to "duplicate",
            )
            SequenceDecision.ACCEPTED -> Unit
        }
    }

    private fun statusFor(decision: SequenceDecision): SaveStatus = when (decision) {
        SequenceDecision.STALE -> SaveStatus.STALE
        SequenceDecision.DUPLICATE -> SaveStatus.DUPLICATE
        SequenceDecision.CANCELLED -> SaveStatus.CANCELLED
        SequenceDecision.ACCEPTED -> error("an accepted decision is not a failure")
    }

    private fun decisionDetail(decision: SequenceDecision): String = when (decision) {
        SequenceDecision.STALE -> "a newer save sequence superseded this completion"
        SequenceDecision.DUPLICATE -> "save sequence was already accepted"
        SequenceDecision.CANCELLED -> "save was cancelled"
        SequenceDecision.ACCEPTED -> ""
    }

    private fun errorText(error: Throwable): String = error.message ?: error.javaClass.simpleName

    private sealed class TxResult {
        data class Published(val version: PublishedVersion) : TxResult()
        data class Rejected(val decision: SequenceDecision) : TxResult()
        data class Conflict(val currentVersion: Long) : TxResult()
    }
}

/** A single-use byte source. [read] may return fewer bytes than requested (short read). */
interface ContentSource : Closeable {
    val sourceId: String
    fun read(buffer: ByteArray, offset: Int, count: Int, cancellation: CancellationSignal? = null): Int
}

/** Replaceable content provider (file, SAF, batch scan, Wi-Fi import). */
fun interface ContentSourceProvider {
    fun open(sourceId: String): ContentSource
}

/** Production default backed by real files. */
class FileContentSourceProvider(private val fileFor: (String) -> File) : ContentSourceProvider {
    override fun open(sourceId: String): ContentSource = FileContentSource(fileFor(sourceId), sourceId)
}

private class FileContentSource(private val file: File, override val sourceId: String) : ContentSource {
    private val input = FileInputStream(file)

    override fun read(buffer: ByteArray, offset: Int, count: Int, cancellation: CancellationSignal?): Int {
        require(offset >= 0 && count >= 0 && offset <= buffer.size - count) {
            "invalid read range offset=$offset count=$count size=${buffer.size}"
        }
        cancellation?.throwIfCancelled()
        if (count == 0) return 0
        return input.read(buffer, offset, count)
    }

    override fun close() {
        input.close()
    }
}

/**
 * Import-session policy: one source may be opened only once so probing and decoding consume
 * the same stream. Use a fresh wrapper per import session; distinct source ids remain allowed.
 */
class SingleOpenContentSourceProvider(
    private val delegate: ContentSourceProvider,
    private val journal: EventLog? = null,
) : ContentSourceProvider {
    private val opened = HashSet<String>()

    @Synchronized
    override fun open(sourceId: String): ContentSource {
        if (!opened.add(sourceId)) {
            journal?.record(FaultCodes.CONTENT_OPEN_REFUSED, "source" to sourceId)
            throw IllegalStateException("content source '$sourceId' can only be opened once per session")
        }
        journal?.record(FaultCodes.CONTENT_OPENED, "source" to sourceId)
        return try {
            delegate.open(sourceId)
        } catch (t: Throwable) {
            // A failed open did not consume the source; allow the caller's retry.
            synchronized(this) { opened.remove(sourceId) }
            throw t
        }
    }
}

/** Platform TTS settings snapshot. Invalid values are rejected before they reach an engine. */
data class TtsConfig(
    val engine: String? = null,
    val languageTag: String = "zh-CN",
    val speechRate: Float = 1.0f,
    val pitch: Float = 1.0f,
) {
    init {
        require(languageTag.isNotBlank()) { "languageTag must not be blank" }
        require(speechRate.isFinite() && speechRate > 0f) { "speechRate must be finite and positive: $speechRate" }
        require(pitch.isFinite() && pitch > 0f) { "pitch must be finite and positive: $pitch" }
    }
}

/** Replaceable TTS settings boundary. Production persists to a properties file. */
interface TtsConfigStore {
    fun load(): TtsConfig
    fun save(config: TtsConfig)
}

class InMemoryTtsConfigStore(initial: TtsConfig = TtsConfig()) : TtsConfigStore {
    @Volatile private var current = initial
    override fun load(): TtsConfig = current
    override fun save(config: TtsConfig) {
        current = config
    }
}

/**
 * Production properties-file store (temp file + rename) so TTS settings survive a process
 * restart. Missing keys or malformed values fall back to defaults instead of failing playback.
 */
class FileTtsConfigStore(private val file: File, private val journal: EventLog? = null) : TtsConfigStore {
    @Synchronized
    override fun load(): TtsConfig {
        if (!file.isFile) return TtsConfig()
        val properties = Properties()
        try {
            file.inputStream().use { properties.load(it) }
        } catch (e: IOException) {
            journal?.record(FaultCodes.TTS_CONFIG_UNREADABLE, "error" to (e.message ?: e.javaClass.simpleName))
            return TtsConfig()
        }
        val defaults = TtsConfig()
        val engine = properties.getProperty("engine")?.trim()?.takeIf { it.isNotEmpty() }
        val language = properties.getProperty("languageTag")?.trim()?.takeIf { it.isNotEmpty() } ?: defaults.languageTag
        val rate = properties.getProperty("speechRate")?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f }
            ?: defaults.speechRate
        val pitch = properties.getProperty("pitch")?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f }
            ?: defaults.pitch
        return TtsConfig(engine = engine, languageTag = language, speechRate = rate, pitch = pitch)
    }

    @Synchronized
    override fun save(config: TtsConfig) {
        val properties = Properties()
        config.engine?.let { properties.setProperty("engine", it) }
        properties.setProperty("languageTag", config.languageTag)
        properties.setProperty("speechRate", config.speechRate.toString())
        properties.setProperty("pitch", config.pitch.toString())
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.outputStream().use { properties.store(it, "ShuLi Reader TTS config") }
        if (file.exists() && !file.delete()) {
            temp.delete()
            throw IOException("cannot replace TTS config ${file.name}")
        }
        if (!temp.renameTo(file)) {
            temp.copyTo(file, overwrite = true)
            temp.delete()
        }
        journal?.record(
            FaultCodes.TTS_CONFIG_SAVED,
            "language" to config.languageTag,
            "engine" to (config.engine ?: ""),
            "rate" to config.speechRate,
            "pitch" to config.pitch,
        )
    }
}

/** Identity of one spoken utterance: session, content version and sentence ordinal. */
data class TtsUtteranceId(val sessionId: Long, val contentVersion: Long, val sentenceIndex: Int) {
    init {
        require(sessionId >= 0 && contentVersion >= 0 && sentenceIndex >= 0) {
            "TTS identity values must be non-negative: $this"
        }
    }

    fun encode(): String = "shuli:$sessionId:$contentVersion:$sentenceIndex"

    companion object {
        fun decode(value: String?): TtsUtteranceId? {
            val parts = value?.split(':') ?: return null
            if (parts.size != 4 || parts[0] != "shuli") return null
            val session = parts[1].toLongOrNull() ?: return null
            val version = parts[2].toLongOrNull() ?: return null
            val sentence = parts[3].toIntOrNull() ?: return null
            if (session < 0 || version < 0 || sentence < 0) return null
            return TtsUtteranceId(session, version, sentence)
        }
    }
}

/**
 * Latest-wins callback gate for TTS. Only callbacks for the currently attached utterance are
 * delivered; older sessions/versions/sentences, duplicates and malformed ids are ignored.
 * Terminal callbacks (onDone/onError/onStop) finish the utterance so a repeated terminal
 * callback cannot advance playback twice.
 */
class TtsUtteranceGate(private val journal: EventLog? = null) {
    private var current: TtsUtteranceId? = null

    @Synchronized
    fun attach(id: TtsUtteranceId): String {
        current = id
        val utterance = id.encode()
        journal?.record(
            FaultCodes.TTS_UTTERANCE_ATTACHED,
            "utterance" to utterance,
            "session" to id.sessionId,
            "version" to id.contentVersion,
            "sentence" to id.sentenceIndex,
        )
        return utterance
    }

    @Synchronized
    fun invalidate() {
        current = null
    }

    @Synchronized
    fun onCallback(utteranceId: String?, callback: String): Boolean {
        val decoded = TtsUtteranceId.decode(utteranceId)
        val accepted = decoded != null && decoded == current
        journal?.record(
            if (accepted) FaultCodes.TTS_CALLBACK_ACCEPTED else FaultCodes.TTS_CALLBACK_IGNORED,
            "utterance" to (utteranceId ?: ""),
            "callback" to callback,
            "current" to (current?.encode() ?: ""),
        )
        if (accepted && callback in TERMINAL_CALLBACKS) current = null
        return accepted
    }

    private companion object {
        val TERMINAL_CALLBACKS = setOf("onDone", "onError", "onStop")
    }
}
