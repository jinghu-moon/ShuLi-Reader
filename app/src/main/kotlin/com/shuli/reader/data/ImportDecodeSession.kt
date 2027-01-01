package com.shuli.reader.data

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class DecodeIssueKind { MalformedBytes, TruncatedTail }

enum class DecodeIssueHandling { Replaced }

/** I02: one visible decode problem with its absolute source byte position and handling. */
data class DecodeIssue(
    val byteOffset: Long,
    val byteCount: Int,
    val kind: DecodeIssueKind,
    val handling: DecodeIssueHandling = DecodeIssueHandling.Replaced,
)

data class DecodeChunk(
    val text: String,
    val issues: List<DecodeIssue>,
    val pendingBytes: Int,
    val endOfInput: Boolean,
)

data class DecodeResult(
    val text: String,
    val issues: List<DecodeIssue>,
    val invalidByteCount: Int,
    val truncatedTail: Boolean,
) {
    val hasErrors: Boolean get() = issues.isNotEmpty()
    val isClean: Boolean get() = issues.isEmpty()
}

/**
 * I02 incremental decoder. Real malformed bytes inside the stream are reported immediately;
 * a valid but incomplete sequence at the end of a chunk waits for the next chunk (pending
 * bytes, no issue). Only when input is declared finished does a still-incomplete tail become
 * a [DecodeIssueKind.TruncatedTail], never a silent clean EOF.
 */
class SourceDecodeSession(
    private val charset: Charset,
    private val baseOffset: Int = 0,
) {
    init {
        require(baseOffset >= 0) { "baseOffset must be non-negative: $baseOffset" }
    }

    private val decoder: CharsetDecoder = charset.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    private var pending = ByteArray(0)
    private var nextOffset: Long = baseOffset.toLong()
    private var finished = false
    private val discovered = ArrayList<DecodeIssue>()
    private var invalidBytes = 0
    private var sawTruncatedTail = false

    val issues: List<DecodeIssue> get() = discovered.toList()
    val invalidByteCount: Int get() = invalidBytes
    val truncatedTail: Boolean get() = sawTruncatedTail
    val pendingBytes: Int get() = pending.size
    val isFinished: Boolean get() = finished

    fun feed(
        bytes: ByteArray,
        offset: Int = 0,
        length: Int = bytes.size,
        endOfInput: Boolean = false,
    ): DecodeChunk {
        check(!finished) { "Decode session is already finished" }
        require(offset >= 0 && length >= 0 && offset <= bytes.size - length) {
            "Invalid feed range offset=$offset length=$length size=${bytes.size}"
        }
        val combined = ByteArray(pending.size + length)
        System.arraycopy(pending, 0, combined, 0, pending.size)
        System.arraycopy(bytes, offset, combined, pending.size, length)
        val base = nextOffset
        // Some platform decoders retain an incomplete trailing sequence inside the decoder
        // itself. Keep those bytes in this session instead so waiting/EOF reporting and
        // pendingBytes stay identical on JVM and Android.
        val hold = trailingTruncatedPrefixLength(combined, charset)
        val processLength = combined.size - hold
        val input = ByteBuffer.wrap(combined, 0, processLength)
        var output = CharBuffer.allocate(maxOf(16, combined.size * 2 + 16))
        val newIssues = ArrayList<DecodeIssue>()

        fun grow(buffer: CharBuffer): CharBuffer {
            buffer.flip()
            val next = CharBuffer.allocate(buffer.capacity() * 2 + 16)
            next.put(buffer)
            return next
        }

        fun emitIssue(position: Int, count: Int, kind: DecodeIssueKind) {
            val issue = DecodeIssue(base + position.toLong(), count, kind, DecodeIssueHandling.Replaced)
            newIssues += issue
            discovered += issue
            invalidBytes += count
            if (kind == DecodeIssueKind.TruncatedTail) sawTruncatedTail = true
            if (output.remaining() == 0) output = grow(output)
            output.put('\uFFFD')
        }

        while (true) {
            val result = decoder.decode(input, output, endOfInput)
            if (result.isUnderflow) break
            if (result.isOverflow) {
                output = grow(output)
                continue
            }
            // Platforms disagree on whether a malformed result leaves the position at the
            // malformed bytes (JVM) or just after them (Android). Probe the reported bytes and
            // the preceding window to find which one is actually the malformed sequence start.
            val after = input.position()
            val remaining = input.remaining()
            val malformedLength = result.length().coerceAtLeast(1)
            if (endOfInput && remaining > 0 && isTruncatedPrefix(combined, after, remaining, charset)) {
                emitIssue(after, remaining, DecodeIssueKind.TruncatedTail)
                input.position(input.limit())
                break
            }
            val malformedStart = when {
                malformedStartsAt(combined, after, malformedLength, charset) -> after
                after >= malformedLength &&
                    malformedStartsAt(combined, after - malformedLength, malformedLength, charset) ->
                    after - malformedLength
                else -> after
            }
            emitIssue(malformedStart, malformedLength, DecodeIssueKind.MalformedBytes)
            input.position(minOf(input.limit(), maxOf(after, malformedStart + malformedLength)))
        }

        var remainingPosition = input.position()
        val remainingCount = input.remaining()
        if (endOfInput && remainingCount > 0) {
            // Fallback for decoders that underflow instead of reporting malformed at EOF.
            val truncated = isTruncatedPrefix(combined, remainingPosition, remainingCount, charset)
            emitIssue(
                remainingPosition,
                remainingCount,
                if (truncated) DecodeIssueKind.TruncatedTail else DecodeIssueKind.MalformedBytes,
            )
            remainingPosition = input.limit()
        }
        if (endOfInput && hold > 0) {
            // The withheld suffix is a valid incomplete sequence at declared EOF. Report it
            // here instead of relying on platform decoder behaviour for truncated input.
            emitIssue(processLength, hold, DecodeIssueKind.TruncatedTail)
            remainingPosition = combined.size
        }
        pending = ByteArray(combined.size - remainingPosition)
        System.arraycopy(combined, remainingPosition, pending, 0, pending.size)
        nextOffset = base + remainingPosition.toLong()

        if (endOfInput) {
            finished = true
            while (true) {
                if (output.remaining() == 0) output = grow(output)
                val flushed = decoder.flush(output)
                if (flushed.isUnderflow) break
                if (flushed.isOverflow) {
                    output = grow(output)
                    continue
                }
                break
            }
        }
        output.flip()
        return DecodeChunk(output.toString(), newIssues.toList(), pending.size, endOfInput)
    }

    fun finish(): DecodeChunk {
        check(!finished) { "Decode session is already finished" }
        return feed(ByteArray(0), 0, 0, endOfInput = true)
    }
}

private fun trailingTruncatedPrefixLength(bytes: ByteArray, charset: Charset): Int {
    if (bytes.isEmpty()) return 0
    val name = charset.name().uppercase(Locale.ROOT)
    if (name == "GB18030") return gb18030TruncatedTailLength(bytes)
    if (name == "UTF-16LE") return utf16TruncatedTailLength(bytes, littleEndian = true)
    if (name == "UTF-16BE") return utf16TruncatedTailLength(bytes, littleEndian = false)
    val max = if (name == "UTF-8") 3 else 0
    for (len in minOf(max, bytes.size) downTo 1) {
        if (isTruncatedPrefix(bytes, bytes.size - len, len, charset)) return len
    }
    return 0
}

private fun utf16TruncatedTailLength(bytes: ByteArray, littleEndian: Boolean): Int {
    var i = 0
    val size = bytes.size
    while (i < size) {
        if (i + 1 >= size) return size - i
        val first = utf16UnitAt(bytes, i, littleEndian)
        if (first in 0xD800..0xDBFF) {
            if (i + 3 >= size) return size - i
            val second = utf16UnitAt(bytes, i + 2, littleEndian)
            i += if (second in 0xDC00..0xDFFF) 4 else 2
            continue
        }
        i += 2
    }
    return 0
}

private fun utf16UnitAt(bytes: ByteArray, offset: Int, littleEndian: Boolean): Int {
    val b0 = bytes[offset].toInt() and 0xFF
    val b1 = bytes[offset + 1].toInt() and 0xFF
    return if (littleEndian) b0 or (b1 shl 8) else (b0 shl 8) or b1
}

/**
 * GB18030 lead and trail byte ranges overlap, so a suffix check alone cannot tell a trail
 * byte from the lead of an incomplete next character. Walk sequences from the start,
 * skipping bytes a reporting decoder would reject, and report only a valid incomplete
 * sequence at the chunk tail.
 */
private fun gb18030TruncatedTailLength(bytes: ByteArray): Int {
    var i = 0
    val size = bytes.size
    while (i < size) {
        val first = bytes[i].toInt() and 0xFF
        if (first <= 0x7F) {
            i += 1
            continue
        }
        if (first !in 0x81..0xFE) {
            i += 1
            continue
        }
        if (i + 1 >= size) return size - i
        val second = bytes[i + 1].toInt() and 0xFF
        if (second in 0x30..0x39) {
            if (i + 2 >= size) return size - i
            val third = bytes[i + 2].toInt() and 0xFF
            if (third !in 0x81..0xFE) {
                i += 1
                continue
            }
            if (i + 3 >= size) return size - i
            val fourth = bytes[i + 3].toInt() and 0xFF
            i += if (fourth in 0x30..0x39) 4 else 1
            continue
        }
        if (second in 0x40..0xFE && second != 0x7F) {
            i += 2
            continue
        }
        i += 1
    }
    return 0
}

private fun isTruncatedPrefix(bytes: ByteArray, offset: Int, length: Int, charset: Charset): Boolean {
    if (length <= 0 || offset < 0 || offset + length > bytes.size) return false
    return when (charset.name().uppercase(Locale.ROOT)) {
        "UTF-8" -> isTruncatedUtf8(bytes, offset, length)
        "UTF-16LE" -> isTruncatedUtf16(bytes, offset, length, littleEndian = true)
        "UTF-16BE" -> isTruncatedUtf16(bytes, offset, length, littleEndian = false)
        "GB18030" -> isTruncatedGb18030(bytes, offset, length)
        else -> false
    }
}

/** True when a fresh reporting decoder flags the window starting at [start] as malformed. */
private fun malformedStartsAt(bytes: ByteArray, start: Int, length: Int, charset: Charset): Boolean {
    if (start < 0 || length <= 0 || start + length > bytes.size) return false
    return try {
        val probe = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val result = probe.decode(
            ByteBuffer.wrap(bytes, start, length),
            CharBuffer.allocate(8),
            false,
        )
        result.isMalformed || result.isUnmappable
    } catch (_: Throwable) {
        false
    }
}

private fun isTruncatedUtf8(bytes: ByteArray, offset: Int, length: Int): Boolean {
    if (length > 3) return false
    val first = bytes[offset].toInt() and 0xFF
    val expected = when (first) {
        in 0xC2..0xDF -> 2
        in 0xE0..0xEF -> 3
        in 0xF0..0xF4 -> 4
        else -> return false
    }
    if (length >= expected) return false
    for (k in 1 until length) {
        val continuation = bytes[offset + k].toInt() and 0xFF
        if (continuation !in 0x80..0xBF) return false
        if (k == 1) {
            when (first) {
                0xE0 -> if (continuation < 0xA0) return false
                0xED -> if (continuation >= 0xA0) return false
                0xF0 -> if (continuation < 0x90) return false
                0xF4 -> if (continuation >= 0x90) return false
            }
        }
    }
    return true
}

private fun isTruncatedUtf16(bytes: ByteArray, offset: Int, length: Int, littleEndian: Boolean): Boolean {
    if (length % 2 == 1) return true
    if (length != 2) return false
    val b0 = bytes[offset].toInt() and 0xFF
    val b1 = bytes[offset + 1].toInt() and 0xFF
    val unit = if (littleEndian) b0 or (b1 shl 8) else (b0 shl 8) or b1
    return unit in 0xD800..0xDBFF
}

private fun isTruncatedGb18030(bytes: ByteArray, offset: Int, length: Int): Boolean {
    if (length !in 1..3) return false
    val first = bytes[offset].toInt() and 0xFF
    if (first !in 0x81..0xFE) return false
    if (length == 1) return true
    val second = bytes[offset + 1].toInt() and 0xFF
    if (second !in 0x30..0x39) return false
    if (length == 2) return true
    val third = bytes[offset + 2].toInt() and 0xFF
    return third in 0x81..0xFE
}

fun decodeAll(bytes: ByteArray, charset: Charset, baseOffset: Int = 0): DecodeResult {
    val session = SourceDecodeSession(charset, baseOffset)
    val chunk = session.feed(bytes, 0, bytes.size, endOfInput = true)
    return DecodeResult(chunk.text, session.issues, session.invalidByteCount, session.truncatedTail)
}

enum class ImportConfidence { High, Low }

data class ImportEncodingCandidate(
    val charset: Charset,
    val confidence: ImportConfidence,
    val reason: ImportEncodingReason,
    val sample: String,
)

/** I02: BOM gives one high-confidence candidate; heuristic detection lists alternatives. */
object ImportEncodingCandidates {
    private val GB18030: Charset = Charset.forName("GB18030")

    fun candidates(
        bytes: ByteArray,
        length: Int = bytes.size,
        sampleChars: Int = 48,
    ): List<ImportEncodingCandidate> {
        require(length in 0..bytes.size) { "Probe length $length outside ${bytes.size}" }
        require(sampleChars > 0) { "sampleChars must be positive: $sampleChars" }
        val detected = ImportEncodingProbe.detect(bytes, length)
        val highConfidence = detected.bomBytes > 0
        val result = ArrayList<ImportEncodingCandidate>()
        result += ImportEncodingCandidate(
            charset = detected.charset,
            confidence = if (highConfidence) ImportConfidence.High else ImportConfidence.Low,
            reason = detected.reason,
            sample = sampleOf(bytes, length, detected.charset, detected.bomBytes, sampleChars),
        )
        if (!highConfidence) {
            if (detected.charset != Charsets.UTF_8) {
                result += ImportEncodingCandidate(
                    Charsets.UTF_8,
                    ImportConfidence.Low,
                    ImportEncodingReason.Utf8Heuristic,
                    sampleOf(bytes, length, Charsets.UTF_8, 0, sampleChars),
                )
            }
            if (detected.charset != GB18030) {
                result += ImportEncodingCandidate(
                    GB18030,
                    ImportConfidence.Low,
                    ImportEncodingReason.Gb18030Heuristic,
                    sampleOf(bytes, length, GB18030, 0, sampleChars),
                )
            }
        }
        return result
    }

    private fun sampleOf(
        bytes: ByteArray,
        length: Int,
        charset: Charset,
        bomBytes: Int,
        maxChars: Int,
    ): String {
        val from = bomBytes.coerceAtMost(length)
        val decoded = String(bytes, from, length - from, charset)
        val snippet = StringBuilder()
        for (ch in decoded) {
            if (snippet.length >= maxChars) break
            snippet.append(if (ch == '\r' || ch == '\n') ' ' else ch)
        }
        return snippet.toString()
    }
}

/** I02 per-book encoding choice; retry decodes the same bytes with the selected charset. */
class BookEncodingSelections {
    private val selectedByBook = ConcurrentHashMap<String, Charset>()

    fun select(bookId: String, charset: Charset) {
        require(bookId.isNotBlank()) { "Book id must not be blank" }
        selectedByBook[bookId] = charset
    }

    fun selected(bookId: String): Charset? = selectedByBook[bookId]

    fun retry(bookId: String, bytes: ByteArray, baseOffset: Int = 0): DecodeResult? =
        selectedByBook[bookId]?.let { decodeAll(bytes, it, baseOffset) }

    fun clear(bookId: String) {
        selectedByBook.remove(bookId)
    }
}
