package com.shuli.reader.data

import reader.layout.TextSnapshot
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** O01: semantic original text or formatted reading version. */
enum class TxtExportVersion { ORIGINAL, READING }

enum class TxtExportNewline(val text: String) { LF("\n"), CRLF("\r\n") }

data class TxtExportOptions(
    val version: TxtExportVersion = TxtExportVersion.ORIGINAL,
    val charsetName: String = "UTF-8",
    val newline: TxtExportNewline = TxtExportNewline.LF,
    /** First-line indent applied exactly once to ordinary body paragraphs in READING. */
    val userIndent: String = "\u3000\u3000",
    val windowChars: Int = 4096,
)

/** Structure captured for one export: real headings are titles; virtual sections are never emitted. */
data class TxtExportChapter(
    val chapterId: String,
    val title: String,
    val start: Long,
    val endExclusive: Long,
    val headingStart: Long = start,
    val headingEndExclusive: Long = start,
    val virtual: Boolean = false,
)

data class TxtExportStructure(val structureId: String, val chapters: List<TxtExportChapter>)

data class TxtExportResult(
    val revisionId: String,
    val structureId: String,
    val version: TxtExportVersion,
    val charsetUsed: String,
    val fallbackToUtf8: Boolean,
    val newlineUsed: TxtExportNewline,
    val bytesWritten: Long,
    val charsRead: Long,
    val readCalls: Int,
    val maxRequest: Int,
    val virtualHeadingsSkipped: Int,
)

interface TxtExportSink {
    fun write(bytes: ByteArray, offset: Int, length: Int)
    fun close()
}

fun interface TxtExportSinkFactory {
    fun open(): TxtExportSink
}

class ByteArrayTxtExportSink : TxtExportSink {
    private val out = ByteArrayOutputStream()
    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        out.write(bytes, offset, length)
    }
    override fun close() {}
    fun toByteArray(): ByteArray = out.toByteArray()
}

/** Opens a fresh sink per attempt so an encoding fallback never mixes partial bytes. */
class ByteArrayTxtExportSinkFactory : TxtExportSinkFactory {
    var lastSink: ByteArrayTxtExportSink? = null
        private set
    var attempts: Int = 0
        private set
    override fun open(): TxtExportSink {
        attempts++
        return ByteArrayTxtExportSink().also { lastSink = it }
    }
}

class FileTxtExportSinkFactory(private val file: File) : TxtExportSinkFactory {
    override fun open(): TxtExportSink = object : TxtExportSink {
        private val out = FileOutputStream(file, false)
        override fun write(bytes: ByteArray, offset: Int, length: Int) = out.write(bytes, offset, length)
        override fun close() {
            out.flush()
            out.fd.sync()
            out.close()
        }
    }
}

/**
 * O01 exporter over one pinned sealed [TextSnapshot]. ORIGINAL writes the stored semantic text
 * (indentation and blank lines unchanged, only the requested LF/CRLF conversion); READING applies
 * the F02 basic rules line by line (real title lines from the captured structure are never
 * indented, ordinary body paragraphs get [TxtExportOptions.userIndent] exactly once, dialogue /
 * scene breaks / separators / author notes keep their text with collapsed blank intervals).
 * Virtual C04 sections are counted but no title is ever inserted. Text is read in bounded windows
 * and encoded incrementally; if the requested charset cannot encode a character the whole export
 * restarts from the first snapshot window on a fresh UTF-8 sink, so no partial mixed output remains.
 */
object TxtExporter {
    private class Stats {
        var charsRead: Long = 0L
        var readCalls: Int = 0
        var maxRequest: Int = 0
    }

    suspend fun export(
        snapshotFactory: () -> TextSnapshot,
        expectedRevisionId: String,
        structure: TxtExportStructure,
        options: TxtExportOptions,
        sinkFactory: TxtExportSinkFactory,
    ): TxtExportResult {
        require(options.windowChars > 0) { "windowChars must be positive" }
        val requestedCharset = runCatching { Charset.forName(options.charsetName) }.getOrDefault(Charsets.UTF_8)
        val snapshot = snapshotFactory()
        try {
            require(snapshot.revisionId == expectedRevisionId) {
                "Export snapshot revision ${snapshot.revisionId} does not match expected revision $expectedRevisionId"
            }
            require(snapshot.sealed) { "Export requires a sealed snapshot of revision $expectedRevisionId" }
            val virtualHeadingsSkipped = structure.chapters.count { it.virtual }
            val headingRanges = structure.chapters
                .filter { !it.virtual && it.headingEndExclusive > it.headingStart }
                .map { it.headingStart to it.headingEndExclusive }
            val newline = options.newline.text
            var charset = requestedCharset
            var fallbackToUtf8 = false
            while (true) {
                val sink = sinkFactory.open()
                val writer = EncodingSinkWriter(charset, sink)
                val stats = Stats()
                try {
                    when (options.version) {
                        TxtExportVersion.ORIGINAL ->
                            streamOriginal(snapshot, newline, options.windowChars, writer, stats)
                        TxtExportVersion.READING ->
                            streamReading(snapshot, newline, options, headingRanges, writer, stats)
                    }
                    writer.finish()
                    sink.close()
                    return TxtExportResult(
                        revisionId = snapshot.revisionId,
                        structureId = structure.structureId,
                        version = options.version,
                        charsetUsed = charset.name(),
                        fallbackToUtf8 = fallbackToUtf8,
                        newlineUsed = options.newline,
                        bytesWritten = writer.bytesWritten,
                        charsRead = stats.charsRead,
                        readCalls = stats.readCalls,
                        maxRequest = stats.maxRequest,
                        virtualHeadingsSkipped = virtualHeadingsSkipped,
                    )
                } catch (e: CharacterCodingException) {
                    runCatching { sink.close() }
                    if (charset != Charsets.UTF_8 && !fallbackToUtf8) {
                        charset = Charsets.UTF_8
                        fallbackToUtf8 = true
                        continue
                    }
                    throw e
                } catch (e: Throwable) {
                    runCatching { sink.close() }
                    throw e
                }
            }
        } finally {
            runCatching { snapshot.close() }
        }
    }

    private suspend fun streamOriginal(
        snapshot: TextSnapshot,
        newline: String,
        windowChars: Int,
        writer: EncodingSinkWriter,
        stats: Stats,
    ) {
        val chars = CharArray(windowChars)
        var position = 0L
        val end = snapshot.readableEnd
        while (position < end) {
            val ask = minOf(windowChars.toLong(), end - position).toInt()
            stats.readCalls++
            stats.maxRequest = maxOf(stats.maxRequest, ask)
            val n = snapshot.readInto(position, chars, 0, ask)
            if (n < 0) break
            if (n == 0) throw IOException("Sealed snapshot returned 0 readable chars at $position")
            stats.charsRead += n
            val piece = String(chars, 0, n)
            if (newline == "\n") writer.write(piece) else writer.write(piece.replace("\n", newline))
            position += n
        }
    }

    private suspend fun streamReading(
        snapshot: TextSnapshot,
        newline: String,
        options: TxtExportOptions,
        headingRanges: List<Pair<Long, Long>>,
        writer: EncodingSinkWriter,
        stats: Stats,
    ) {
        val reader = SnapshotLineReader(snapshot, options.windowChars)
        val line = StringBuilder()
        var lineStart = 0L
        var pendingBlanks = 0
        var previousRole: ParagraphRole? = null
        var hasPrevious = false
        while (reader.readLine(line, stats)) {
            val rawLength = line.length.toLong()
            val lineText = if (line.isNotEmpty() && line[line.length - 1] == '\r') {
                line.substring(0, line.length - 1)
            } else {
                line.toString()
            }
            val lineEnd = lineStart + lineText.length
            if (lineText.isBlank()) {
                pendingBlanks++
                lineStart += rawLength + 1L
                continue
            }
            val role = roleFor(lineText, lineStart, lineEnd, headingRanges)
            val text = when (role) {
                ParagraphRole.ChapterTitle -> lineText.trim()
                ParagraphRole.Body -> options.userIndent + lineText.trim()
                else -> lineText.trimEnd()
            }
            val gap = when {
                !hasPrevious -> 0
                role == ParagraphRole.SceneBreak || role == ParagraphRole.Separator -> 1
                previousRole == ParagraphRole.SceneBreak || previousRole == ParagraphRole.Separator -> 1
                previousRole == ParagraphRole.ChapterTitle -> 1
                pendingBlanks > 0 && (isUncertain(role) || isUncertain(previousRole)) -> 1
                else -> 0
            }
            if (hasPrevious) writer.write(if (gap == 1) newline + newline else newline)
            writer.write(text)
            hasPrevious = true
            previousRole = role
            pendingBlanks = 0
            lineStart += rawLength + 1L
        }
        if (hasPrevious) writer.write(newline)
    }

    private fun roleFor(
        text: String,
        lineStart: Long,
        lineEnd: Long,
        headingRanges: List<Pair<Long, Long>>,
    ): ParagraphRole {
        for ((headingStart, headingEnd) in headingRanges) {
            if (lineStart < headingEnd && lineEnd > headingStart) return ParagraphRole.ChapterTitle
        }
        return ParagraphProjection.classify(text)
    }

    private fun isUncertain(role: ParagraphRole?): Boolean = when (role) {
        ParagraphRole.Dialogue, ParagraphRole.AuthorNote, ParagraphRole.SceneBreak, ParagraphRole.Separator -> true
        null, ParagraphRole.ChapterTitle, ParagraphRole.Body -> false
    }

    /** Bounded line reader over a snapshot: only one source line is accumulated at a time. */
    private class SnapshotLineReader(
        private val snapshot: TextSnapshot,
        windowChars: Int,
    ) {
        private val buffer = CharArray(windowChars)
        private var position = 0L
        private var length = 0
        private var index = 0
        private var eof = false

        private suspend fun fill(stats: Stats): Boolean {
            if (index < length) return true
            if (eof) return false
            val end = snapshot.readableEnd
            if (position >= end) {
                eof = true
                return false
            }
            val ask = minOf(buffer.size.toLong(), end - position).toInt()
            stats.readCalls++
            stats.maxRequest = maxOf(stats.maxRequest, ask)
            val n = snapshot.readInto(position, buffer, 0, ask)
            if (n < 0) {
                eof = true
                return false
            }
            if (n == 0) throw IOException("Sealed snapshot returned 0 readable chars at $position")
            stats.charsRead += n
            position += n
            length = n
            index = 0
            return true
        }

        suspend fun readLine(out: StringBuilder, stats: Stats): Boolean {
            out.setLength(0)
            var any = false
            while (true) {
                if (!fill(stats)) return any
                val start = index
                while (index < length && buffer[index] != '\n') index++
                if (index > start) {
                    out.append(buffer, start, index - start)
                    any = true
                }
                if (index < length && buffer[index] == '\n') {
                    index++
                    return true
                }
            }
        }
    }

    /** Incremental strict encoder: any unmappable character aborts the attempt for a full retry. */
    private class EncodingSinkWriter(charset: Charset, private val sink: TxtExportSink) {
        private val encoder = charset.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        private val out = ByteBuffer.allocate(8192)
        var bytesWritten: Long = 0L
            private set

        fun write(text: CharSequence) {
            if (text.isEmpty()) return
            val input = CharBuffer.wrap(text)
            while (input.hasRemaining()) {
                out.clear()
                val result = encoder.encode(input, out, false)
                emit()
                if (result.isUnderflow) break
                if (result.isOverflow) continue
                result.throwException()
            }
        }

        fun finish() {
            while (true) {
                out.clear()
                val result = encoder.encode(CharBuffer.allocate(0), out, true)
                emit()
                if (result.isUnderflow) break
                if (result.isOverflow) continue
                result.throwException()
            }
            while (true) {
                out.clear()
                val result = encoder.flush(out)
                emit()
                if (result.isUnderflow) break
                if (result.isOverflow) continue
                result.throwException()
            }
        }

        private fun emit() {
            out.flip()
            val n = out.remaining()
            if (n > 0) {
                sink.write(out.array(), out.position(), n)
                bytesWritten += n
            }
        }
    }
}
