package com.shuli.reader.data

import java.security.MessageDigest

/** I03: one contiguous normalized run mapped back to source UTF-16 code units. */
data class OffsetSegment(
    val normalizedStart: Int,
    val sourceStart: Long,
    val length: Int,
)

class NormalizedOffsetMap internal constructor(
    private val segments: List<OffsetSegment>,
    private val sourceLength: Long,
) {
    private val normalizedLength: Int =
        segments.lastOrNull()?.let { it.normalizedStart + it.length } ?: 0

    /** Maps a normalized UTF-16 code-unit offset back to its original source code-unit offset. */
    fun sourceOffsetAt(normalizedOffset: Int): Long {
        require(normalizedOffset in 0..normalizedLength) {
            "Normalized offset $normalizedOffset outside 0..$normalizedLength"
        }
        if (normalizedOffset == normalizedLength) return sourceLength
        var low = 0
        var high = segments.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val segment = segments[mid]
            when {
                normalizedOffset < segment.normalizedStart -> high = mid - 1
                normalizedOffset >= segment.normalizedStart + segment.length -> low = mid + 1
                else -> return segment.sourceStart + (normalizedOffset - segment.normalizedStart)
            }
        }
        throw IllegalStateException("No source segment covers normalized offset $normalizedOffset")
    }
}

data class NormalizedText(
    val text: String,
    val sourceUtf16Length: Long,
    val normalizedUtf16Length: Int,
    val digest: ByteArray,
    val strippedLeadingBom: Boolean,
    val offsets: NormalizedOffsetMap,
)

/**
 * I03 streaming original-text normalizer. Only the file-head BOM is removed and line endings
 * are unified to LF (CRLF and lone CR become one LF, with CR held across chunk boundaries).
 * Indentation, blank lines, internal BOMs, joiners, combining marks and surrogate pairs stay
 * untouched; the source length counts original UTF-16 code units.
 */
class SourceTextNormalizer {
    private val output = StringBuilder()
    private val segments = ArrayList<OffsetSegment>()
    private val digest = MessageDigest.getInstance("SHA-256")
    private var digestSnapshot: ByteArray? = null
    private var sourceLength = 0L
    private var pendingCr = false
    private var pendingCrSource = 0L
    private var sawAnySource = false
    private var bomStripped = false
    private var finished = false

    val sourceUtf16Length: Long get() = sourceLength
    val normalizedUtf16Length: Int get() = output.length
    val strippedLeadingBom: Boolean get() = bomStripped

    fun accept(text: CharSequence): String {
        check(!finished) { "SourceTextNormalizer is already finished" }
        val startOutput = output.length
        for (i in 0 until text.length) {
            val c = text[i]
            val sourceOffset = sourceLength
            sourceLength += 1L
            val firstSourceCodeUnit = !sawAnySource
            sawAnySource = true
            if (firstSourceCodeUnit && c == '\uFEFF') {
                bomStripped = true
                continue
            }
            if (pendingCr) {
                pendingCr = false
                emit('\n', pendingCrSource)
                if (c == '\n') continue
            }
            when (c) {
                '\r' -> {
                    pendingCr = true
                    pendingCrSource = sourceOffset
                }
                '\n' -> emit('\n', sourceOffset)
                else -> emit(c, sourceOffset)
            }
        }
        return output.substring(startOutput)
    }

    fun finish(): String {
        check(!finished) { "SourceTextNormalizer is already finished" }
        finished = true
        val before = output.length
        if (pendingCr) {
            pendingCr = false
            emit('\n', pendingCrSource)
        }
        digestSnapshot = digest.digest()
        return output.substring(before)
    }

    fun digest(): ByteArray {
        val snapshot = digestSnapshot
        if (snapshot != null) return snapshot.copyOf()
        return (digest.clone() as MessageDigest).digest()
    }

    fun offsetMap(): NormalizedOffsetMap = NormalizedOffsetMap(segments.toList(), sourceLength)

    private fun emit(c: Char, sourceOffset: Long) {
        val outputIndex = output.length
        output.append(c)
        val code = c.code
        digest.update((code and 0xFF).toByte())
        digest.update(((code ushr 8) and 0xFF).toByte())
        val last = segments.lastOrNull()
        if (last != null &&
            last.normalizedStart + last.length == outputIndex &&
            last.sourceStart + last.length == sourceOffset
        ) {
            segments[segments.lastIndex] = last.copy(length = last.length + 1)
        } else {
            segments += OffsetSegment(normalizedStart = outputIndex, sourceStart = sourceOffset, length = 1)
        }
    }
}

fun normalizeOriginalText(text: CharSequence): NormalizedText {
    val normalizer = SourceTextNormalizer()
    val out = StringBuilder()
    out.append(normalizer.accept(text))
    out.append(normalizer.finish())
    return NormalizedText(
        text = out.toString(),
        sourceUtf16Length = normalizer.sourceUtf16Length,
        normalizedUtf16Length = normalizer.normalizedUtf16Length,
        digest = normalizer.digest(),
        strippedLeadingBom = normalizer.strippedLeadingBom,
        offsets = normalizer.offsetMap(),
    )
}
