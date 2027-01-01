package reader.layout

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.CharBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.CancellationException
import kotlin.concurrent.withLock

/**
 * `.slb` 章节缓存写入端与零拷贝原子重写逻辑（从 [BookStore.kt] 拆出）。
 * - 安全替换：绝不在新文件替换成功前删除旧 `.slb`，失败时回滚临时文件并保持旧文件完整。
 */
internal fun replaceFileSafely(tmpFile: File, targetFile: File) {
    if (tmpFile.renameTo(targetFile)) return
    // 同目录原子 rename 失败时先备份旧文件（绝不直接 delete 原文件，防崩溃永久丢失）
    val backup = File(targetFile.parentFile, "${targetFile.name}.bak")
    if (backup.exists()) backup.delete()
    val backedUp = targetFile.exists() && targetFile.renameTo(backup)
    if (tmpFile.renameTo(targetFile)) {
        if (backedUp) backup.delete()
        return
    }
    // 替换仍失败：恢复原文件并清理临时文件
    if (backedUp && !targetFile.exists()) {
        backup.renameTo(targetFile)
    }
    tmpFile.delete()
    throw IOException("无法原子替换章节缓存文件：${targetFile.name}")
}

class ChapterFileWriter internal constructor(
    private val owner: ChapterFile,
    private val rafWriter: RandomAccessFile,
    private val flushPerChapter: Boolean = true,
) : PreprocessSink {
    private val channel: FileChannel = rafWriter.channel
    private val out = ByteBuffer.allocateDirect(1 shl 18).order(ByteOrder.LITTLE_ENDIAN)
    private val charOut: CharBuffer = out.asCharBuffer()
    private var pos = ChapterFile.HEADER_SIZE.toLong()
    private var curTitle: String? = null
    private var curHasHeading = false
    private var curStart = 0L
    private var curChars = 0
    private var curParas = 0
    private var unflushedCount = 0

    internal val currentPos: Long get() = pos

    private val pendingTitles = ArrayList<String>(32)
    private val pendingStarts = ArrayList<Long>(32)
    private val pendingLens = ArrayList<Int>(32)
    private val pendingHeadings = ArrayList<Boolean>(32)

    override fun onChapter(title: String, hasHeading: Boolean) {
        finishChapter()
        curTitle = title
        curHasHeading = hasHeading
        curStart = pos
        curChars = 0
        curParas = 0
    }

    override fun onParagraph(buf: CharArray, len: Int) {
        if (owner.aborted) throw CancellationException("建库被取消")
        if (curTitle == null) onChapter("前言", hasHeading = false)
        if (curParas > 0) putChar('\n')
        putChars(buf, 0, len)
        curParas++
    }

    /** 直接写入整章已规范化文本（段落间已含 `\n`），供原子编辑重写使用。 */
    fun onRawChapter(chars: CharArray, len: Int = chars.size) {
        if (owner.aborted) throw CancellationException("建库被取消")
        if (curTitle == null) onChapter("前言", hasHeading = false)
        putChars(chars, 0, len)
        curParas = if (len == 0) 0 else 1
    }

    private fun putChar(c: Char) {
        if (!charOut.hasRemaining()) flush()
        charOut.put(c)
        pos += 2
        curChars++
    }

    private fun putChars(buf: CharArray, offset: Int, len: Int) {
        var off = offset
        var rem = len
        while (rem > 0) {
            var space = charOut.remaining()
            if (space == 0) {
                flush()
                space = charOut.remaining()
            }
            val chunk = minOf(rem, space)
            charOut.put(buf, off, chunk)
            off += chunk
            rem -= chunk
        }
        pos += len.toLong() * 2L
        curChars += len
    }

    internal fun flushPending() {
        finishChapter()
        if (charOut.position() > 0) flush()
    }

    internal fun transferFrom(src: FileChannel, srcOffset: Long, byteCount: Long) {
        var remaining = byteCount
        var srcPos = srcOffset
        channel.position(pos)
        while (remaining > 0L) {
            val moved = src.transferTo(srcPos, remaining, channel)
            if (moved <= 0L) throw EOFException("章节块拷贝中断")
            srcPos += moved
            remaining -= moved
        }
        pos += byteCount
        channel.position(pos)
    }

    private fun flush() {
        val bytesWritten = charOut.position() * 2
        if (bytesWritten == 0) return
        out.clear()
        out.limit(bytesWritten)
        while (out.hasRemaining()) channel.write(out)
        out.clear()
        charOut.clear()
    }

    private fun finishChapter() {
        val t = curTitle ?: return
        if (!flushPerChapter) {
            owner.register(curStart, curChars, t, curHasHeading, notify = false)
        } else if (owner.chapterCount == 0 || charOut.position() >= 16_384) {
            pendingTitles.add(t)
            pendingStarts.add(curStart)
            pendingLens.add(curChars)
            pendingHeadings.add(curHasHeading)
            flushPendingChapters()
        } else {
            pendingTitles.add(t)
            pendingStarts.add(curStart)
            pendingLens.add(curChars)
            pendingHeadings.add(curHasHeading)
            unflushedCount++
            if (unflushedCount >= 32) flushPendingChapters()
        }
        curTitle = null
    }

    private fun flushPendingChapters() {
        if (pendingTitles.isEmpty()) return
        flush()
        for (k in pendingTitles.indices) {
            owner.register(
                pendingStarts[k],
                pendingLens[k],
                pendingTitles[k],
                pendingHeadings[k],
                notify = k == pendingTitles.lastIndex,
            )
        }
        pendingTitles.clear()
        pendingStarts.clear()
        pendingLens.clear()
        pendingHeadings.clear()
        unflushedCount = 0
    }

    fun complete() {
        finishChapter()
        flushPendingChapters()
        flush()
        val n = owner.chapterCount
        var idxBytes = 4L
        owner.lock.withLock {
            for (i in 0 until n) idxBytes += 20L + owner.titles[i]!!.length.toLong() * 2L
        }
        check(idxBytes in 4L..Int.MAX_VALUE.toLong()) { "目录索引过大" }
        val idx = ByteBuffer.allocate(idxBytes.toInt()).order(ByteOrder.LITTLE_ENDIAN)
        owner.lock.withLock {
            for (i in 0 until n) {
                val t = owner.titles[i]!!
                idx.putLong(owner.starts[i])
                    .putInt(owner.lens[i])
                    .putInt(owner.flags[i])
                    .putInt(t.length)
                for (k in 0 until t.length) idx.putChar(t[k])
            }
        }
        idx.put(ChapterFile.FOOTER)
        idx.flip()
        val indexOffset = pos
        while (idx.hasRemaining()) channel.write(idx)
        channel.force(false)
        channel.position(0)
        val h = ChapterFile.header(
            rulesVersion = owner.rulesVersion,
            fp = owner.fp,
            state = 1,
            chapters = n,
            indexLength = (idxBytes - 4L).toInt(),
            totalChars = owner.totalChars,
            indexOffset = indexOffset,
        )
        while (h.hasRemaining()) channel.write(h)
        channel.force(false)
        rafWriter.close()
        owner.markComplete()
    }

    fun failed(e: Throwable) {
        try { rafWriter.close() } catch (_: Exception) {}
        owner.fail(e)
    }
}
