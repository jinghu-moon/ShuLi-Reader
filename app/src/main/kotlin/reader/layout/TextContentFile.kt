package reader.layout

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32

/**
 * S02: continuous UTF-16LE content file with a fixed header, per-block SHA-256 table and a
 * sealed tail (total chars, byte length, whole-text digest and separate source-byte digest).
 *
 * Layout (little endian):
 *   header 40 bytes | block hashes (32 bytes each) | UTF-16LE body | tail 84 bytes
 * Opening verifies only header/tail/length. A window read verifies every block it touches;
 * import/backup style [TextContentSnapshot.verifyAll] verifies all blocks and the whole digest.
 */
class TextContentCorruptedException(message: String) : IOException(message)

internal interface ContentFileIo : Closeable {
    val size: Long
    fun readFully(position: Long, dest: ByteArray, offset: Int, length: Int)
}

internal class RandomAccessFileIo(file: File) : ContentFileIo {
    private val raf = RandomAccessFile(file, "r")
    override val size: Long get() = raf.length()
    override fun readFully(position: Long, dest: ByteArray, offset: Int, length: Int) {
        raf.seek(position)
        raf.readFully(dest, offset, length)
    }
    override fun close() = raf.close()
}

internal class TextContentSnapshot internal constructor(
    private val io: ContentFileIo,
    override val revisionId: String,
    private val header: Header,
    private val tail: Tail,
) : TextSnapshot {
    internal data class Header(
        val blockChars: Int,
        val totalChars: Long,
        val blockCount: Int,
        val bodyStart: Long,
    )

    internal data class Tail(
        val totalChars: Long,
        val bodyBytes: Long,
        val textDigest: ByteArray,
        val sourceDigest: ByteArray,
    )

    override val readableEnd: Long get() = header.totalChars
    override val sealed: Boolean get() = true
    val textDigest: ByteArray get() = tail.textDigest.copyOf()
    val sourceDigest: ByteArray get() = tail.sourceDigest.copyOf()

    private var closed = false
    private val bounded = BoundedTextSnapshot(
        revisionId = revisionId,
        readableEnd = header.totalChars,
        sealed = true,
        source = { start, dest, offset, count ->
            readWindow(start, dest, offset, count)
        },
        onClose = {
            if (!closed) {
                closed = true
                io.close()
            }
        },
    )

    private suspend fun readWindow(start: Long, dest: CharArray, offset: Int, count: Int): Int {
        if (count <= 0) return 0
        val actual = minOf(count, TextContentFiles.WINDOW_CHARS)
        val firstBlock = (start / header.blockChars).toInt()
        val lastBlock = ((start + actual - 1L) / header.blockChars).toInt()
        for (block in firstBlock..lastBlock) verifyBlock(block)
        val bytes = ByteArray(actual * 2)
        readBodyChecked(header.bodyStart + start * 2L, bytes, 0, bytes.size)
        for (i in 0 until actual) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt() and 0xFF
            dest[offset + i] = ((hi shl 8) or lo).toChar()
        }
        return actual
    }

    override suspend fun readInto(start: Long, dest: CharArray, offset: Int, count: Int): Int =
        bounded.readInto(start, dest, offset, count)

    /** Full verification used by import/backup paths: every block and the whole-body digest. */
    fun verifyAll() {
        check(!closed) { "TextContentSnapshot $revisionId is closed" }
        for (block in 0 until header.blockCount) verifyBlock(block)

        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(TextContentFiles.WINDOW_CHARS * 2)
        var remaining = header.totalChars * 2L
        var position = header.bodyStart
        while (remaining > 0L) {
            val length = minOf(buffer.size.toLong(), remaining).toInt()
            readBodyChecked(position, buffer, 0, length)
            digest.update(buffer, 0, length)
            position += length
            remaining -= length
        }
        if (!digest.digest().contentEquals(tail.textDigest)) {
            throw TextContentCorruptedException("Whole body checksum mismatch for $revisionId")
        }
    }

    private fun verifyBlock(block: Int) {
        val stored = ByteArray(TextContentFiles.BLOCK_HASH_BYTES)
        val hashPosition = TextContentFiles.HEADER_BYTES.toLong() +
            block.toLong() * TextContentFiles.BLOCK_HASH_BYTES
        readChecked(hashPosition, stored, 0, stored.size)
        val startChar = block.toLong() * header.blockChars
        val chars = minOf(header.blockChars.toLong(), header.totalChars - startChar).toInt()
        val blockBytes = ByteArray(chars * 2)
        readBodyChecked(header.bodyStart + startChar * 2L, blockBytes, 0, blockBytes.size)
        val actual = TextContentFiles.sha256(blockBytes)
        if (!actual.contentEquals(stored)) {
            throw TextContentCorruptedException(
                "Block $block checksum mismatch for $revisionId",
            )
        }
    }

    private fun readBodyChecked(position: Long, dest: ByteArray, offset: Int, length: Int) {
        readChecked(position, dest, offset, length)
        if (position < 0L || position > Long.MAX_VALUE - length) {
            throw TextContentCorruptedException("Body range overflow for $revisionId")
        }
    }

    private fun readChecked(position: Long, dest: ByteArray, offset: Int, length: Int) {
        try {
            io.readFully(position, dest, offset, length)
        } catch (error: IOException) {
            throw TextContentCorruptedException(
                "Truncated or unreadable content for $revisionId: ${error.message}",
            )
        }
    }

    override fun close() {
        bounded.close()
    }
}

internal object TextContentFiles {
    const val HEADER_BYTES = 40
    const val TAIL_BYTES = 84
    const val BLOCK_HASH_BYTES = 32
    const val DEFAULT_BLOCK_CHARS = 16_384
    const val WINDOW_CHARS = 16_384
    private const val FORMAT_VERSION = 1
    private val HEADER_MAGIC = byteArrayOf('T'.code.toByte(), 'S'.code.toByte(), 'N'.code.toByte(), '3'.code.toByte())
    private val TAIL_MAGIC = byteArrayOf('T'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte())

    fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    fun write(
        file: File,
        text: String,
        sourceDigest: ByteArray,
        blockChars: Int = DEFAULT_BLOCK_CHARS,
    ) {
        require(blockChars > 0) { "blockChars must be positive" }
        require(sourceDigest.size == BLOCK_HASH_BYTES) { "sourceDigest must be SHA-256 (32 bytes)" }
        val body = text.toByteArray(Charsets.UTF_16LE)
        require(body.size == text.length * 2) { "Text must be encodable as UTF-16LE" }
        val blockCount = if (text.isEmpty()) 0 else (text.length - 1) / blockChars + 1
        val bodyStart = HEADER_BYTES.toLong() + blockCount.toLong() * BLOCK_HASH_BYTES

        val table = ByteArray(blockCount * BLOCK_HASH_BYTES)
        val whole = MessageDigest.getInstance("SHA-256")
        for (block in 0 until blockCount) {
            val startChar = block * blockChars
            val chars = minOf(blockChars, text.length - startChar)
            val byteOffset = startChar * 2
            val byteLength = chars * 2
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(body, byteOffset, byteLength)
            val hash = digest.digest()
            System.arraycopy(hash, 0, table, block * BLOCK_HASH_BYTES, BLOCK_HASH_BYTES)
            whole.update(body, byteOffset, byteLength)
        }
        val textDigest = whole.digest()

        val header = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(HEADER_MAGIC)
            putInt(FORMAT_VERSION)
            putInt(HEADER_BYTES)
            putInt(blockChars)
            putLong(text.length.toLong())
            putInt(blockCount)
            putLong(bodyStart)
        }.array()
        val crc = CRC32().apply { update(header, 0, HEADER_BYTES - 4) }.value.toInt()
        ByteBuffer.wrap(header, HEADER_BYTES - 4, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(crc)

        val tail = ByteBuffer.allocate(TAIL_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(TAIL_MAGIC)
            putLong(text.length.toLong())
            putLong(body.size.toLong())
            put(textDigest)
            put(sourceDigest)
        }.array()

        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(header)
            out.write(table)
            out.write(body)
            out.write(tail)
            out.fd.sync()
        }
        tmp.copyTo(file, overwrite = true)
        tmp.delete()
    }

    fun open(file: File, revisionId: String): TextContentSnapshot =
        open(RandomAccessFileIo(file), revisionId)

    fun open(io: ContentFileIo, revisionId: String): TextContentSnapshot {
        try {
            if (io.size < HEADER_BYTES + TAIL_BYTES) {
                throw TextContentCorruptedException("Content file is shorter than header plus tail")
            }
            val headerBytes = ByteArray(HEADER_BYTES)
            io.readFully(0L, headerBytes, 0, HEADER_BYTES)
            val hb = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4).also { hb.get(it) }
            if (!magic.contentEquals(HEADER_MAGIC)) throw TextContentCorruptedException("Bad header magic")
            val version = hb.int
            if (version != FORMAT_VERSION) throw TextContentCorruptedException("Unsupported format version $version")
            val headerSize = hb.int
            val blockChars = hb.int
            val totalChars = hb.long
            val blockCount = hb.int
            val bodyStart = hb.long
            val storedCrc = hb.int
            val computedCrc = CRC32().apply { update(headerBytes, 0, HEADER_BYTES - 4) }.value.toInt()
            if (headerSize != HEADER_BYTES || storedCrc != computedCrc) {
                throw TextContentCorruptedException("Header size or CRC mismatch")
            }
            if (blockChars <= 0 || totalChars < 0L || blockCount < 0) {
                throw TextContentCorruptedException("Invalid header counts")
            }
            val expectedBlocks = if (totalChars == 0L) 0L else (totalChars - 1L) / blockChars + 1L
            if (expectedBlocks != blockCount.toLong()) {
                throw TextContentCorruptedException("Header block count does not match sealed length")
            }
            val expectedBodyStart = HEADER_BYTES.toLong() + blockCount.toLong() * BLOCK_HASH_BYTES
            if (bodyStart != expectedBodyStart) {
                throw TextContentCorruptedException("Header body start does not match checksum table")
            }
            // Guard tail address computation against Long overflow.
            if (totalChars > (Long.MAX_VALUE - bodyStart - TAIL_BYTES) / 2L) {
                throw TextContentCorruptedException("Sealed length overflows file addressing")
            }
            val tailPosition = bodyStart + totalChars * 2L
            val expectedSize = tailPosition + TAIL_BYTES
            if (io.size != expectedSize) {
                throw TextContentCorruptedException(
                    "Content file length ${io.size} does not match sealed length $expectedSize",
                )
            }
            val tailBytes = ByteArray(TAIL_BYTES)
            io.readFully(tailPosition, tailBytes, 0, TAIL_BYTES)
            val tb = ByteBuffer.wrap(tailBytes).order(ByteOrder.LITTLE_ENDIAN)
            val tailMagic = ByteArray(4).also { tb.get(it) }
            if (!tailMagic.contentEquals(TAIL_MAGIC)) throw TextContentCorruptedException("Bad tail magic")
            val tailChars = tb.long
            val tailBytesCount = tb.long
            val textDigest = ByteArray(32).also { tb.get(it) }
            val sourceDigest = ByteArray(32).also { tb.get(it) }
            if (tailChars != totalChars || tailBytesCount != totalChars * 2L) {
                throw TextContentCorruptedException("Tail sealed length does not match header")
            }
            return TextContentSnapshot(
                io = io,
                revisionId = revisionId,
                header = TextContentSnapshot.Header(blockChars, totalChars, blockCount, bodyStart),
                tail = TextContentSnapshot.Tail(totalChars, tailBytesCount, textDigest, sourceDigest),
            )
        } catch (error: Throwable) {
            runCatching { io.close() }
            throw error
        }
    }
}
