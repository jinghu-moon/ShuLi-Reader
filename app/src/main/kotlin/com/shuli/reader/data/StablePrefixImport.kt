package com.shuli.reader.data

import kotlinx.coroutines.CompletableDeferred
import reader.layout.SnapshotLeaseManager
import reader.layout.TextSnapshot
import reader.layout.TextSnapshotTruncatedException
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

data class ImportPrefixFailure(
    val code: String,
    val message: String,
)

/**
 * I05 published import prefix state. [readableCodeUnits] is append-only; [sealed] and
 * [failure] let consumers distinguish a slow source from EOF, an empty book and an error.
 */
data class ImportPrefixState(
    val generation: Long,
    val sourceBytes: Long,
    val readableCodeUnits: Long,
    val confirmedTitles: Int,
    val sealed: Boolean,
    val failure: ImportPrefixFailure? = null,
)

/** I05 file-backed append-only UTF-16LE prefix buffer; only the new chunk is materialized. */
internal class PrefixImportBuffer(file: File) : Closeable {
    private val lock = Any()
    private val raf = RandomAccessFile(file, "rw").apply { setLength(0) }
    private var writtenChars = 0L
    private var closed = false

    fun append(text: CharSequence): Long {
        if (text.isEmpty()) return 0L
        val bytes = ByteArray(text.length * 2)
        for (i in 0 until text.length) {
            val code = text[i].code
            bytes[i * 2] = (code and 0xFF).toByte()
            bytes[i * 2 + 1] = ((code ushr 8) and 0xFF).toByte()
        }
        synchronized(lock) {
            check(!closed) { "Prefix buffer is closed" }
            raf.seek(writtenChars * 2L)
            raf.write(bytes)
            writtenChars += text.length.toLong()
        }
        return text.length.toLong()
    }

    fun readRange(startChar: Long, dest: CharArray, offset: Int, count: Int): Int {
        synchronized(lock) {
            check(!closed) { "Prefix buffer is closed" }
            if (startChar >= writtenChars || count <= 0) return 0
            val actual = minOf(count.toLong(), writtenChars - startChar).toInt()
            val bytes = ByteArray(actual * 2)
            raf.seek(startChar * 2L)
            var read = 0
            while (read < bytes.size) {
                val n = raf.read(bytes, read, bytes.size - read)
                if (n < 0) break
                read += n
            }
            if (read != bytes.size) {
                throw TextSnapshotTruncatedException(
                    "Prefix file ended at ${startChar + read / 2} chars, expected ${startChar + actual}",
                )
            }
            for (i in 0 until actual) {
                val lo = bytes[i * 2].toInt() and 0xFF
                val hi = bytes[i * 2 + 1].toInt() and 0xFF
                dest[offset + i] = (lo or (hi shl 8)).toChar()
            }
            return actual
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            raf.close()
        }
    }
}

internal class PrefixTextSnapshot(
    private val buffer: PrefixImportBuffer,
    override val revisionId: String,
    override val readableEnd: Long,
    override val sealed: Boolean,
) : TextSnapshot {
    private var closed = false

    override suspend fun readInto(start: Long, dest: CharArray, offset: Int, count: Int): Int {
        check(!closed) { "Prefix snapshot $revisionId is closed" }
        require(start >= 0L) { "Read start must be non-negative: $start" }
        require(offset >= 0 && offset <= dest.size) {
            "Destination offset $offset out of bounds for ${dest.size}"
        }
        require(count >= 0) { "Read count must be non-negative: $count" }
        require(count <= dest.size - offset) {
            "Read count $count exceeds destination capacity ${dest.size - offset} at offset $offset"
        }
        if (count == 0) return 0
        require(start <= readableEnd) { "Read start $start exceeds readable end $readableEnd" }
        if (start == readableEnd) return if (sealed) -1 else 0
        val request = minOf(count.toLong(), readableEnd - start).toInt()
        val actual = buffer.readRange(start, dest, offset, request)
        if (actual != request) {
            throw TextSnapshotTruncatedException(
                "Prefix snapshot $revisionId expected $request chars at $start but read $actual",
            )
        }
        return actual
    }

    override fun close() {
        closed = true
    }
}

internal class PrefixSnapshotHandle internal constructor(
    private val lease: SnapshotLeaseManager<Long, PrefixTextSnapshot>.Lease,
) : Closeable {
    val snapshot: TextSnapshot get() = lease.value
    override fun close() = lease.close()
}

/**
 * I05 producer/consumer handoff. A file-backed append-only buffer publishes immutable prefix
 * snapshots with a fixed readable end; consumers lease a snapshot, switch on prefix events and
 * suspend in [awaitChange] instead of spinning while the source is slow.
 */
internal class PrefixImportSession(
    file: File,
    maxIdleSnapshots: Int = 4,
) : Closeable {
    private val buffer = PrefixImportBuffer(file)
    private val leases = SnapshotLeaseManager<Long, PrefixTextSnapshot>(maxIdleSnapshots) { it.close() }
    private val lock = Any()
    private var stateValue = ImportPrefixState(
        generation = 0L,
        sourceBytes = 0L,
        readableCodeUnits = 0L,
        confirmedTitles = 0,
        sealed = false,
        failure = null,
    )
    private val waiters = ArrayList<CompletableDeferred<ImportPrefixState>>()
    private var closed = false

    val state: ImportPrefixState get() = synchronized(lock) { stateValue }

    fun append(
        text: CharSequence,
        sourceBytesAdded: Long = text.length.toLong(),
        confirmedTitles: Int? = null,
    ) {
        require(sourceBytesAdded >= 0L) { "sourceBytesAdded must be non-negative" }
        val published: ImportPrefixState
        synchronized(lock) {
            check(!closed) { "PrefixImportSession is closed" }
            check(!stateValue.sealed) { "Prefix import is already sealed" }
            val added = buffer.append(text)
            stateValue = stateValue.copy(
                sourceBytes = stateValue.sourceBytes + sourceBytesAdded,
                readableCodeUnits = stateValue.readableCodeUnits + added,
                confirmedTitles = nextTitleCountLocked(confirmedTitles),
            )
            published = nextGenerationLocked()
        }
        wakeWaiters(published)
    }

    /** Appends all chunks of a batch and publishes exactly one new generation/notification. */
    fun appendBatch(
        chunks: List<CharSequence>,
        sourceBytesAdded: Long,
        confirmedTitles: Int? = null,
    ) {
        require(sourceBytesAdded >= 0L) { "sourceBytesAdded must be non-negative" }
        val published: ImportPrefixState
        synchronized(lock) {
            check(!closed) { "PrefixImportSession is closed" }
            check(!stateValue.sealed) { "Prefix import is already sealed" }
            var added = 0L
            for (chunk in chunks) added += buffer.append(chunk)
            stateValue = stateValue.copy(
                sourceBytes = stateValue.sourceBytes + sourceBytesAdded,
                readableCodeUnits = stateValue.readableCodeUnits + added,
                confirmedTitles = nextTitleCountLocked(confirmedTitles),
            )
            published = nextGenerationLocked()
        }
        wakeWaiters(published)
    }

    fun setConfirmedTitles(count: Int) {
        require(count >= 0) { "confirmedTitles must be non-negative" }
        val published: ImportPrefixState
        synchronized(lock) {
            check(!closed) { "PrefixImportSession is closed" }
            check(!stateValue.sealed) { "Prefix import is already sealed" }
            val next = maxOf(stateValue.confirmedTitles, count)
            if (next == stateValue.confirmedTitles) return
            stateValue = stateValue.copy(confirmedTitles = next)
            published = nextGenerationLocked()
        }
        wakeWaiters(published)
    }

    fun seal() {
        val published: ImportPrefixState?
        synchronized(lock) {
            check(!closed) { "PrefixImportSession is closed" }
            if (stateValue.sealed) return
            stateValue = stateValue.copy(sealed = true)
            published = nextGenerationLocked()
        }
        if (published != null) wakeWaiters(published)
    }

    fun fail(code: String, message: String) {
        require(code.isNotBlank()) { "Failure code must not be blank" }
        val published: ImportPrefixState
        synchronized(lock) {
            check(!closed) { "PrefixImportSession is closed" }
            stateValue = stateValue.copy(sealed = true, failure = ImportPrefixFailure(code, message))
            published = nextGenerationLocked()
        }
        wakeWaiters(published)
    }

    fun lease(): PrefixSnapshotHandle {
        val snapshotState: ImportPrefixState
        synchronized(lock) {
            check(!closed) { "PrefixImportSession is closed" }
            snapshotState = stateValue
        }
        val lease = leases.acquire(snapshotState.generation) {
            PrefixTextSnapshot(
                buffer = buffer,
                revisionId = "prefix-${snapshotState.generation}",
                readableEnd = snapshotState.readableCodeUnits,
                sealed = snapshotState.sealed,
            )
        }
        return PrefixSnapshotHandle(lease)
    }

    /**
     * Suspends until a generation newer than [observedGeneration] is published (or the
     * current state is already final). Waiters are completed with the latest state, so
     * several fast publishes/one batch wake a consumer once with the newest prefix.
     */
    suspend fun awaitChange(observedGeneration: Long): ImportPrefixState {
        val waiter: CompletableDeferred<ImportPrefixState>
        synchronized(lock) {
            if (closed ||
                stateValue.generation > observedGeneration ||
                stateValue.sealed ||
                stateValue.failure != null
            ) {
                return stateValue
            }
            waiter = CompletableDeferred()
            waiters += waiter
        }
        return try {
            waiter.await()
        } finally {
            synchronized(lock) { waiters.remove(waiter) }
        }
    }

    override fun close() {
        val finalState: ImportPrefixState
        val toWake: List<CompletableDeferred<ImportPrefixState>>
        synchronized(lock) {
            if (closed) return
            closed = true
            finalState = stateValue
            toWake = waiters.toList()
            waiters.clear()
        }
        toWake.forEach { it.complete(finalState) }
        leases.close()
        buffer.close()
    }

    private fun nextTitleCountLocked(confirmedTitles: Int?): Int {
        val supplied = confirmedTitles ?: stateValue.confirmedTitles
        require(supplied >= 0) { "confirmedTitles must be non-negative" }
        return maxOf(stateValue.confirmedTitles, supplied)
    }

    private fun nextGenerationLocked(): ImportPrefixState {
        stateValue = stateValue.copy(generation = stateValue.generation + 1L)
        return stateValue
    }

    private fun wakeWaiters(state: ImportPrefixState) {
        val toWake: List<CompletableDeferred<ImportPrefixState>>
        synchronized(lock) {
            toWake = waiters.toList()
            waiters.clear()
        }
        toWake.forEach { it.complete(state) }
    }
}
