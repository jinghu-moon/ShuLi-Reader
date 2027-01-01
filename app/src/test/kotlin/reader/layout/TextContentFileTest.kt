package reader.layout

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.zip.CRC32

class TextContentFileTest {
    private lateinit var dir: File

    private class CountingIo(private val delegate: ContentFileIo) : ContentFileIo {
        var bytesRead: Long = 0L
            private set
        override val size: Long get() = delegate.size
        override fun readFully(position: Long, dest: ByteArray, offset: Int, length: Int) {
            bytesRead += length
            delegate.readFully(position, dest, offset, length)
        }
        override fun close() = delegate.close()
    }

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("shuli-s02").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun sampleText(length: Int = 20): String =
        (0 until length).joinToString("") { ((('0'.code + (it % 10))).toChar()).toString() }

    private fun sourceDigest(bytes: ByteArray = "original-source-bytes".encodeToByteArray()): ByteArray =
        TextContentFiles.sha256(bytes)

    private fun writeSample(text: String, blockChars: Int = 8): File {
        val file = File(dir, "sample-${text.length}-$blockChars.slb3")
        TextContentFiles.write(file, text, sourceDigest(), blockChars)
        return file
    }

    private fun bodyStart(textLength: Int, blockChars: Int): Long {
        val blockCount = if (textLength == 0) 0 else (textLength - 1) / blockChars + 1
        return TextContentFiles.HEADER_BYTES.toLong() + blockCount * TextContentFiles.BLOCK_HASH_BYTES
    }

    private fun flipByte(file: File, position: Long) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(position)
            val old = raf.read()
            raf.seek(position)
            raf.write(old xor 0x5A)
        }
    }

    @Test
    fun rangeReadRejectsCorruptedMiddle() = runBlocking {
        val text = "0123456789ABCDEFGHIJ" // 20 chars, 3 blocks at blockChars=8
        val file = writeSample(text, blockChars = 8)
        val body = bodyStart(text.length, 8)
        val snapshot = TextContentFiles.open(file, "rev-1")
        assertEquals(20L, snapshot.readableEnd)
        assertTrue(snapshot.sealed)

        val dest = CharArray(20)
        assertEquals(8, snapshot.readInto(0, dest, 0, 8))
        assertArrayEquals("01234567".toCharArray(), dest.copyOfRange(0, 8))

        // Corrupt a UTF-16LE byte inside the middle block (chapter text is after the table).
        flipByte(file, body + 8 * 2L + 3L)
        val error = assertThrows(TextContentCorruptedException::class.java) {
            runBlocking { snapshot.readInto(8, dest, 0, 8) }
        }
        assertTrue(error.message!!.contains("checksum"))

        // A fresh hot open does not scan the body, so it can open; a full verification must fail.
        val counting = CountingIo(RandomAccessFileIo(file))
        val fresh = TextContentFiles.open(counting, "rev-1")
        assertThrows(TextContentCorruptedException::class.java) { fresh.verifyAll() }
        // The untouched first block still reads successfully.
        assertEquals(8, fresh.readInto(0, dest, 0, 8))
    }

    @Test
    fun shortHeaderTruncatedTailAndExtraBytesAreRejected() {
        val file = writeSample("这是一段用于校验的正文")
        val bytes = file.readBytes()

        val shortHeader = File(dir, "short-header.slb3").apply { writeBytes(bytes.copyOfRange(0, 20)) }
        assertThrows(TextContentCorruptedException::class.java) {
            TextContentFiles.open(shortHeader, "rev")
        }
        val shortTail = File(dir, "short-tail.slb3").apply { writeBytes(bytes.copyOfRange(0, bytes.size - 10)) }
        assertThrows(TextContentCorruptedException::class.java) {
            TextContentFiles.open(shortTail, "rev")
        }
        val extra = File(dir, "extra.slb3").apply { writeBytes(bytes + byteArrayOf(1, 2)) }
        assertThrows(TextContentCorruptedException::class.java) {
            TextContentFiles.open(extra, "rev")
        }
    }

    @Test
    fun forgedHeaderLengthIsRejectedEvenWithValidHeaderCrc() {
        val file = writeSample("0123456789ABCDEFGHIJ", blockChars = 8)
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(16) // totalChars field in the fixed little-endian header
            val old = raf.readLong()
            raf.seek(16)
            raf.writeLong(old + 1L)
            // Recompute header CRC32 so the forged length cannot hide behind a stale CRC.
            val header = ByteArray(TextContentFiles.HEADER_BYTES)
            raf.seek(0)
            raf.readFully(header)
            val crc = CRC32().apply { update(header, 0, TextContentFiles.HEADER_BYTES - 4) }.value.toInt()
            raf.seek((TextContentFiles.HEADER_BYTES - 4).toLong())
            raf.writeInt(crc)
        }
        assertThrows(TextContentCorruptedException::class.java) {
            TextContentFiles.open(file, "rev")
        }
    }

    @Test
    fun hotOpenDoesNotScanBodyAndVerifyAllDoes() {
        val text = "甲".repeat(50_000)
        val file = writeSample(text, blockChars = TextContentFiles.DEFAULT_BLOCK_CHARS)
        val counting = CountingIo(RandomAccessFileIo(file))
        val snapshot = TextContentFiles.open(counting, "rev")
        val openedBytes = counting.bytesRead
        assertTrue(
            "hot open must not scan the body: read=$openedBytes bodyChars=${text.length}",
            openedBytes < text.length * 2L,
        )
        assertEquals(text.length.toLong(), snapshot.readableEnd)
        assertTrue(snapshot.sealed)

        snapshot.verifyAll()
        assertTrue(
            "full verification must touch the whole body",
            counting.bytesRead >= text.length * 2L,
        )
    }

    @Test
    fun textAndSourceDigestsAreStoredSeparatelyAndUtf16AddressingIsUsed() = runBlocking {
        val text = "甲乙丙丁戊己庚辛"
        val source = sourceDigest("different-source-bytes".encodeToByteArray())
        val file = File(dir, "digests.slb3")
        TextContentFiles.write(file, text, source, blockChars = 4)
        val snapshot = TextContentFiles.open(file, "rev-9")

        assertArrayEquals(source, snapshot.sourceDigest)
        val expectedTextDigest = TextContentFiles.sha256(text.toByteArray(Charsets.UTF_16LE))
        assertArrayEquals(expectedTextDigest, snapshot.textDigest)
        assertTrue(!snapshot.sourceDigest.contentEquals(snapshot.textDigest))

        val dest = CharArray(4)
        val start = 1L
        val n = snapshot.readInto(start, dest, 1, 2) // bodyStart + 2*start addressing
        assertEquals(2, n)
        assertEquals('乙', dest[1])
        assertEquals('丙', dest[2])
        snapshot.verifyAll()
    }

    @Test
    fun largeReadReturnsFirstWindowAndCursorContinues() = runBlocking {
        val text = "0123456789".repeat(2_000) // 20,000 chars > 16Ki window
        val file = writeSample(text)
        val snapshot = TextContentFiles.open(file, "rev")
        val cursor = TextSnapshotCursor(snapshot)
        val dest = CharArray(20_000)
        val first = cursor.read(dest, 0, 20_000)
        assertEquals(TextContentFiles.WINDOW_CHARS, first)
        assertEquals(first.toLong(), cursor.position)
        assertEquals('0', dest[0])
        assertEquals('9', dest[9])
        val second = cursor.read(dest, first, 20_000 - first)
        assertEquals(20_000 - first, second)
        assertEquals(20_000L, cursor.position)
        assertArrayEquals(text.toCharArray(), dest)
    }
}
