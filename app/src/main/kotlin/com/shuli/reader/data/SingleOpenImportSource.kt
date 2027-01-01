package com.shuli.reader.data

import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.io.SequenceInputStream
import java.nio.charset.Charset

enum class ImportEncodingReason {
    BomUtf8,
    BomUtf16Le,
    BomUtf16Be,
    Utf8Heuristic,
    Gb18030Heuristic,
    Utf16LeHeuristic,
    Utf16BeHeuristic,
}

/** I01: chosen source decoding plus the number of BOM bytes at the file head. */
data class ImportEncoding(
    val charset: Charset,
    val bomBytes: Int,
    val reason: ImportEncodingReason,
)

/** I01: pure detection over probe bytes; never decodes the whole book. */
object ImportEncodingProbe {
    private val GB18030: Charset = Charset.forName("GB18030")
    private val UTF16_LE: Charset = Charsets.UTF_16LE
    private val UTF16_BE: Charset = Charsets.UTF_16BE

    fun detect(bytes: ByteArray, length: Int = bytes.size): ImportEncoding {
        require(length in 0..bytes.size) { "Probe length $length outside ${bytes.size}" }
        // BOM has priority over any content heuristic, even when the rest of the sample
        // would fail a strict UTF-8 validity check (I02 reports those bytes later).
        if (length >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return ImportEncoding(Charsets.UTF_8, 3, ImportEncodingReason.BomUtf8)
        }
        if (length >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return ImportEncoding(UTF16_LE, 2, ImportEncodingReason.BomUtf16Le)
        }
        if (length >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return ImportEncoding(UTF16_BE, 2, ImportEncodingReason.BomUtf16Be)
        }
        sniffUtf16WithoutBom(bytes, length)?.let { return it }
        if (isValidUtf8(bytes, length)) {
            return ImportEncoding(Charsets.UTF_8, 0, ImportEncodingReason.Utf8Heuristic)
        }
        return ImportEncoding(GB18030, 0, ImportEncodingReason.Gb18030Heuristic)
    }

    /**
     * Returns true when the sample is a valid UTF-8 prefix. An incomplete trailing sequence
     * is a truncated sample tail, not an error: the decoder will see the remaining bytes
     * after the replay prefix, so the probe must not switch encoding because of the cut.
     */
    private fun isValidUtf8(bytes: ByteArray, length: Int): Boolean {
        var i = 0
        while (i < length) {
            val first = bytes[i].toInt() and 0xFF
            val need = when {
                first < 0x80 -> 0
                first in 0xC2..0xDF -> 1
                first in 0xE0..0xEF -> 2
                first in 0xF0..0xF4 -> 3
                else -> return false
            }
            if (i + need >= length) return true
            if (need >= 1) {
                val second = bytes[i + 1].toInt() and 0xFF
                if (first == 0xE0 && second < 0xA0) return false
                if (first == 0xED && second >= 0xA0) return false
                if (first == 0xF0 && second < 0x90) return false
                if (first == 0xF4 && second >= 0x90) return false
            }
            for (k in 1..need) {
                if ((bytes[i + k].toInt() and 0xC0) != 0x80) return false
            }
            i += need + 1
        }
        return true
    }

    /**
     * BOM-less UTF-16 appears in older Chinese TXT files. ASCII line breaks/spaces leave NUL
     * bytes on one endian lane; only a clear lane majority is accepted, otherwise we stay
     * with UTF-8/GB18030 and let I02 report ambiguity.
     */
    private fun sniffUtf16WithoutBom(bytes: ByteArray, length: Int): ImportEncoding? {
        if (length < 4) return null
        var zeroEven = 0
        var zeroOdd = 0
        for (i in 0 until length) {
            if (bytes[i].toInt() == 0) {
                if (i % 2 == 0) zeroEven += 1 else zeroOdd += 1
            }
        }
        val minZeros = maxOf(2, length / 16)
        val margin = maxOf(1, length / 32)
        if (zeroOdd >= minZeros && zeroOdd >= zeroEven + margin && plausibleUtf16(bytes, length, UTF16_LE)) {
            return ImportEncoding(UTF16_LE, 0, ImportEncodingReason.Utf16LeHeuristic)
        }
        if (zeroEven >= minZeros && zeroEven >= zeroOdd + margin && plausibleUtf16(bytes, length, UTF16_BE)) {
            return ImportEncoding(UTF16_BE, 0, ImportEncodingReason.Utf16BeHeuristic)
        }
        return null
    }

    private fun plausibleUtf16(bytes: ByteArray, length: Int, charset: Charset): Boolean {
        val decoded = String(bytes, 0, length, charset)
        if (decoded.isEmpty()) return true
        var replacements = 0
        for (ch in decoded) if (ch == '\uFFFD') replacements += 1
        return replacements * 4 <= decoded.length
    }
}

/**
 * I01 stream exposed after probing. [probeBytes] are the exact bytes consumed while probing
 * (including any trailing partial character); reading from this object replays those bytes
 * ahead of the unread source bytes so one decoder sees the original stream with no gap.
 */
class ProbedTextStream internal constructor(
    replay: InputStream,
    probeBytes: ByteArray,
    val encoding: ImportEncoding,
    val probeTruncated: Boolean,
) : Closeable {
    private val replay: InputStream = replay
    private val probeSnapshot: ByteArray = probeBytes.copyOf()
    private var readerOpened = false
    private var closed = false

    val probeBytes: ByteArray get() = probeSnapshot.copyOf()
    val charset: Charset get() = encoding.charset
    val bomBytes: Int get() = encoding.bomBytes

    fun openReader(): Reader {
        check(!closed) { "Probed import stream is closed" }
        check(!readerOpened) { "Decoded reader has already been opened" }
        readerOpened = true
        val decoded = InputStreamReader(replay, encoding.charset)
        if (encoding.bomBytes <= 0) return decoded
        // A BOM is decoded to U+FEFF by the explicit charset; strip only that file-head BOM.
        val buffered = BufferedReader(decoded, 8192)
        buffered.mark(1)
        val first = buffered.read()
        if (first >= 0 && first != 0xFEFF) buffered.reset()
        return buffered
    }

    fun readAllText(): String = openReader().use { it.readText() }

    override fun close() {
        if (closed) return
        closed = true
        replay.close()
    }
}

/**
 * I01 single-use import source. [openProbed] calls [open] at most once, keeps the probe bytes
 * and hands them back to the decoder, so callers never reopen a SAF/local/Wi-Fi source.
 */
class SingleUseTextSource(
    private val open: () -> InputStream,
    private val probeLimit: Int = DEFAULT_PROBE_BYTES,
) {
    private var opened = false

    init {
        require(probeLimit > 0) { "probeLimit must be positive: $probeLimit" }
    }

    fun openProbed(): ProbedTextStream {
        check(!opened) { "Import source can only be opened once" }
        opened = true
        val input = open()
        try {
            val probe = ByteArray(probeLimit)
            var got = 0
            while (got < probeLimit) {
                val read = input.read(probe, got, probeLimit - got)
                if (read < 0) break
                if (read == 0) {
                    val single = input.read()
                    if (single < 0) break
                    probe[got] = single.toByte()
                    got += 1
                } else {
                    got += read
                }
            }
            val encoding = ImportEncodingProbe.detect(probe, got)
            val exactProbe = probe.copyOf(got)
            val replay = SequenceInputStream(ByteArrayInputStream(exactProbe.copyOf()), input)
            return ProbedTextStream(replay, exactProbe, encoding, probeTruncated = got == probeLimit)
        } catch (error: Throwable) {
            runCatching { input.close() }
            throw error
        }
    }

    companion object {
        const val DEFAULT_PROBE_BYTES: Int = 1 shl 20
    }
}
