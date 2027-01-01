package reader.layout

import java.io.Closeable
import java.io.IOException

/**
 * S01: versioned range-read contract. [readInto] never exposes a whole chapter string:
 * positive results are the actual written code units, 0 means an open prefix has no more
 * readable code units yet, -1 means a sealed snapshot reached its end.
 */
interface TextSnapshot : Closeable {
    val revisionId: String
    val readableEnd: Long
    val sealed: Boolean
    suspend fun readInto(start: Long, dest: CharArray, offset: Int, count: Int): Int
}

/** Source of UTF-16 code units behind one snapshot. May return a short read. */
fun interface TextRangeSource {
    suspend fun read(start: Long, dest: CharArray, offset: Int, count: Int): Int
}

/** Distinct from wait/EOF: physical source ended before the committed readable range. */
class TextSnapshotTruncatedException(message: String) : IOException(message)

internal class BoundedTextSnapshot(
    override val revisionId: String,
    override val readableEnd: Long,
    override val sealed: Boolean,
    private val source: TextRangeSource,
    private val onClose: () -> Unit = {},
) : TextSnapshot {
    private var closed = false

    override suspend fun readInto(start: Long, dest: CharArray, offset: Int, count: Int): Int {
        check(!closed) { "TextSnapshot $revisionId is closed" }
        require(start >= 0L) { "Read start must be non-negative: $start" }
        require(offset >= 0 && offset <= dest.size) {
            "Destination offset $offset out of bounds for ${dest.size}"
        }
        require(count >= 0) { "Read count must be non-negative: $count" }
        require(count <= dest.size - offset) {
            "Read count $count exceeds destination capacity ${dest.size - offset} at offset $offset"
        }
        if (count == 0) return 0
        require(start <= readableEnd) {
            "Read start $start exceeds readable end $readableEnd"
        }
        if (start == readableEnd) return if (sealed) -1 else 0

        // Clamp without start + count so a request near Long.MAX_VALUE cannot wrap.
        val available = readableEnd - start
        val request = minOf(count.toLong(), available).toInt()
        val actual = source.read(start, dest, offset, request)
        if (actual < 0 || actual > request) {
            throw IOException(
                "Range source returned $actual code units for a $request-unit request",
            )
        }
        return actual
    }

    override fun close() {
        if (closed) return
        closed = true
        onClose()
    }
}

/** Cursor that advances only by the number of code units actually read. */
internal class TextSnapshotCursor(
    private val snapshot: TextSnapshot,
    start: Long = 0L,
) : Closeable {
    var position: Long = start
        private set

    init {
        require(start >= 0L) { "Cursor start must be non-negative: $start" }
    }

    suspend fun read(dest: CharArray, offset: Int, count: Int): Int {
        val actual = snapshot.readInto(position, dest, offset, count)
        if (actual > 0) position += actual
        return actual
    }

    override fun close() {
        snapshot.close()
    }
}
