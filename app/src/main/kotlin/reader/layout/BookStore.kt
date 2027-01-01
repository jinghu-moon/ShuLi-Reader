package reader.layout

import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.CRC32
import kotlin.concurrent.withLock

/**
 * 大文件"打开即读"的二进制章节存储层（`.slb`，兼容 Android API 24+）。
 * 写入端拆至 [ChapterFileWriter]，打开入口与段落定位工具拆至 [BookOpener]。
 */
class SourceFingerprint(val size: Long, val crc: Long) {
    companion object {
        val NONE = SourceFingerprint(0L, 0L)

        /** 文件大小 + 头尾各 64 KB 的 CRC32。 */
        fun of(file: File): SourceFingerprint {
            val size = file.length()
            val crc = CRC32()
            RandomAccessFile(file, "r").use { f ->
                val n = minOf(size, 65536L).toInt()
                val buf = ByteArray(n)
                f.readFully(buf)
                crc.update(buf, 0, n)
                if (size > n) {
                    val m = minOf(size - n, 65536L).toInt()
                    f.seek(size - m)
                    f.readFully(buf, 0, m)
                    crc.update(buf, 0, m)
                }
            }
            return SourceFingerprint(size, crc.value)
        }
    }
}

class ChapterFile private constructor(
    val file: File,
    internal val rulesVersion: Int,
    internal val fp: SourceFingerprint,
    private val raf: RandomAccessFile,
) {
    internal val reader: FileChannel = raf.channel
    internal val lock = ReentrantLock()
    private val stateChanged = lock.newCondition()
    internal var starts = LongArray(64)
    internal var lens = IntArray(64)
    internal var flags = IntArray(64)
    internal var charOffsets = LongArray(64)
    internal var titles = arrayOfNulls<String>(64)

    @Volatile private var count = 0
    @Volatile private var total = 0L
    @Volatile var isComplete = false
        private set
    @Volatile var failure: Throwable? = null
        private set
    @Volatile internal var aborted = false

    @Volatile var onProgress: ((Int) -> Unit)? = null

    val chapterCount: Int get() = count
    val totalChars: Long get() = total

    fun title(i: Int): String = lock.withLock {
        check(i in 0 until count) { "章节 $i 还没有就绪" }
        titles[i]!!
    }

    /** 一次性在锁内快照前 [limit] 章标题，消除千章目录缺名检测时的逐章加锁开销。 */
    fun titlesSnapshot(limit: Int = count): Array<String> = lock.withLock {
        val n = limit.coerceIn(0, count)
        Array(n) { i -> titles[i] ?: "第 ${i + 1} 章" }
    }

    fun chapterChars(i: Int): Int = lock.withLock {
        check(i in 0 until count) { "章节 $i 还没有就绪" }
        lens[i]
    }

    fun hasHeading(i: Int): Boolean = lock.withLock {
        check(i in 0 until count) { "章节 $i 还没有就绪" }
        (flags[i] and FLAG_HAS_HEADING) != 0
    }

    /** 第 i 章在全书中的起始字符偏移（用于精确的字符级全局进度）。 */
    fun chapterCharOffset(i: Int): Long = lock.withLock {
        if (i <= 0) 0L else if (i >= count) total else charOffsets[i]
    }

    /** 读出一章的全部文字（段落以 '\n' 分隔）。线程安全，复用有界线程本地 ByteBuffer。 */
    fun readChapter(i: Int): CharArray {
        val start: Long
        val len: Int
        lock.withLock {
            check(i in 0 until count) { "章节 $i 还没有就绪（已就绪 $count 章）" }
            start = starts[i]
            len = lens[i]
        }
        val out = CharArray(len)
        readInto(start, len, out)
        return out
    }

    /** 读出一章文字并尽量复用 [reuse] 数组。 */
    fun readChapterInto(i: Int, reuse: CharArray?): CharArray {
        val start: Long
        val len: Int
        lock.withLock {
            check(i in 0 until count) { "章节 $i 还没有就绪（已就绪 $count 章）" }
            start = starts[i]
            len = lens[i]
        }
        val out = if (reuse != null && reuse.size >= len) reuse else CharArray(len)
        readInto(start, len, out)
        return out
    }

    /**
     * Bounded preview read: at most [length] UTF-16 code units from [charOffset] of chapter [i].
     * Used by drag previews and other UI hints that must not materialize a whole long chapter.
     */
    fun readWindow(i: Int, charOffset: Int, length: Int): CharArray {
        if (length <= 0) return CharArray(0)
        val start: Long
        val chapterLen: Int
        lock.withLock {
            check(i in 0 until count) { "章节 $i 还没有就绪（已就绪 $count 章）" }
            start = starts[i]
            chapterLen = lens[i]
        }
        val safeOffset = charOffset.coerceIn(0, chapterLen)
        val safeLength = length.coerceAtMost(chapterLen - safeOffset)
        if (safeLength <= 0) return CharArray(0)
        val out = CharArray(safeLength)
        readInto(start + safeOffset.toLong() * 2L, safeLength, out)
        return out
    }

    private fun readInto(start: Long, len: Int, dst: CharArray) {
        if (len == 0) return
        val byteLen = len * 2
        var bytes = readBuffer.get()
        if (bytes == null || bytes.capacity() < byteLen) {
            bytes = ByteBuffer.allocate(maxOf(byteLen, 1 shl 15)).order(ByteOrder.LITTLE_ENDIAN)
            // 线程本地缓存上限 256 KB，避免 IO 线程池长期钉住 1 MiB/线程
            if (byteLen <= MAX_THREAD_LOCAL_READ_BYTES) readBuffer.set(bytes)
        }
        bytes.clear()
        bytes.limit(byteLen)
        var pos = start
        while (bytes.hasRemaining()) {
            val r = reader.read(bytes, pos)
            if (r < 0) throw EOFException("缓存文件被截断")
            pos += r
        }
        bytes.flip()
        bytes.asCharBuffer().get(dst, 0, len)
    }

    private fun awaitCondition(timeoutMs: Long, ready: () -> Boolean): Boolean {
        val budgetNanos = if (timeoutMs <= 0L) 0L else TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        var remaining = budgetNanos
        lock.withLock {
            while (!ready() && !isComplete && failure == null && !aborted) {
                if (remaining <= 0L) break
                remaining = try {
                    stateChanged.awaitNanos(remaining)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return ready()
                }
            }
            return ready()
        }
    }

    fun awaitChapter(i: Int, timeoutMs: Long): Boolean =
        awaitCondition(timeoutMs) { count > i }

    fun awaitComplete(timeoutMs: Long): Boolean =
        awaitCondition(timeoutMs) { isComplete }

    fun abort() {
        lock.withLock {
            aborted = true
            stateChanged.signalAll()
        }
    }

    fun close() {
        try { raf.close() } catch (_: Exception) {}
    }

    /**
     * 原子重写 `.slb` 以应用一或多章的编辑（保持单一权威源，零双份副本漂移）。
     * 未改动的连续章节区间一次性在锁内读取元数据，并通过 `transferTo` 零拷贝块传输。
     */
    fun rewriteChapters(
        replacements: Map<Int, CharArray>,
        newRulesVersion: Int = this.rulesVersion,
    ): ChapterFile {
        if (replacements.isEmpty() && newRulesVersion == this.rulesVersion) return this
        val tmpFile = File(file.parentFile, "${file.name}.edit.tmp")
        val (newCf, writer) = startBuilding(tmpFile, fp, newRulesVersion, flushPerChapter = false)
        try {
            val totalChapters = chapterCount
            var i = 0
            while (i < totalChapters) {
                val replaced = replacements[i]
                if (replaced != null) {
                    val h = hasHeading(i)
                    val t = if (h) {
                        val nl = replaced.indexOf('\n')
                        val end = if (nl >= 0) nl else replaced.size
                        String(replaced, 0, end).trim().ifEmpty { title(i) }
                    } else {
                        title(i)
                    }
                    writer.onChapter(t, h)
                    writer.onRawChapter(replaced)
                    i++
                } else {
                    val runStart = i
                    var j = i + 1
                    while (j < totalChapters && !replacements.containsKey(j)) j++
                    val runLen = j - runStart
                    val runLens = IntArray(runLen)
                    val runHeadings = BooleanArray(runLen)
                    val runTitles = arrayOfNulls<String>(runLen)
                    val srcStartByte: Long
                    val srcEndByte: Long
                    // 单次加锁快照整段未改动章节元数据，消除逐章 lock.withLock 争用
                    lock.withLock {
                        srcStartByte = starts[runStart]
                        val lastIdx = j - 1
                        srcEndByte = starts[lastIdx] + lens[lastIdx].toLong() * 2L
                        for (m in 0 until runLen) {
                            val k = runStart + m
                            runLens[m] = lens[k]
                            runHeadings[m] = (flags[k] and FLAG_HAS_HEADING) != 0
                            runTitles[m] = titles[k]
                        }
                    }
                    writer.flushPending()
                    var dstOffset = writer.currentPos
                    for (m in 0 until runLen) {
                        val lenChars = runLens[m]
                        newCf.register(dstOffset, lenChars, runTitles[m]!!, runHeadings[m], notify = false)
                        dstOffset += lenChars.toLong() * 2L
                    }
                    writer.transferFrom(reader, srcStartByte, srcEndByte - srcStartByte)
                    i = j
                }
            }
            writer.complete()
        } catch (e: Throwable) {
            writer.failed(e)
            tmpFile.delete()
            throw e
        }
        newCf.close()
        close()
        replaceFileSafely(tmpFile, file)
        return checkNotNull(openComplete(file, newRulesVersion)) { "重写后的章节缓存校验失败" }
    }

    internal fun register(start: Long, chars: Int, title: String, hasHeading: Boolean, notify: Boolean = true) {
        val newCount: Int
        lock.withLock {
            if (count == starts.size) {
                val next = count * 2
                starts = starts.copyOf(next)
                lens = lens.copyOf(next)
                flags = flags.copyOf(next)
                charOffsets = charOffsets.copyOf(next)
                titles = titles.copyOf(next)
            }
            starts[count] = start
            lens[count] = chars
            flags[count] = if (hasHeading) FLAG_HAS_HEADING else 0
            charOffsets[count] = total
            titles[count] = title
            total += chars
            count++
            newCount = count
            if (notify) stateChanged.signalAll()
        }
        if (notify) onProgress?.invoke(newCount)
    }

    internal fun markComplete() {
        lock.withLock {
            isComplete = true
            stateChanged.signalAll()
        }
        // Completion can arrive after the final chapter was already registered. Notify
        // observers so consumers that depend on the sealed state (completion semantics)
        // can recompute instead of waiting for a chapter count that will never change again.
        onProgress?.invoke(count)
    }

    internal fun fail(e: Throwable) {
        lock.withLock {
            failure = e
            stateChanged.signalAll()
        }
        close()
        file.delete()
    }

    companion object {
        const val HEADER_SIZE = 64
        const val FORMAT_VERSION = 2
        private const val FLAG_HAS_HEADING = 1
        private const val MAX_THREAD_LOCAL_READ_BYTES = 1 shl 18 // 256 KB
        private val readBuffer = ThreadLocal<ByteBuffer>()
        private val MAGIC = byteArrayOf('S'.code.toByte(), 'L'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte())
        internal val FOOTER = byteArrayOf('S'.code.toByte(), 'L'.code.toByte(), 'B'.code.toByte(), 'E'.code.toByte())

        internal fun header(
            rulesVersion: Int,
            fp: SourceFingerprint,
            state: Int,
            chapters: Int,
            indexLength: Int,
            totalChars: Long,
            indexOffset: Long,
        ): ByteBuffer {
            val b = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            b.put(MAGIC)
                .putInt(FORMAT_VERSION)
                .putInt(rulesVersion)
                .putInt(state)
                .putLong(fp.size)
                .putLong(fp.crc)
                .putInt(chapters)
                .putInt(indexLength)
                .putLong(totalChars)
                .putLong(indexOffset)
                .putLong(0L)
            b.position(0)
            return b
        }

        /**
         * 打开一份完整的 `.slb` 缓存（使用 `Long` 算术防畸形头整数溢出）。
         */
        fun openComplete(file: File, rulesVersion: Int, expectedFp: SourceFingerprint? = null): ChapterFile? {
            val fileLen = file.length()
            if (!file.isFile || fileLen < HEADER_SIZE + 4L) return null
            val raf = try {
                RandomAccessFile(file, "r")
            } catch (_: Exception) {
                return null
            }
            val ch = raf.channel
            try {
                val h = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
                if (ch.read(h, 0) < HEADER_SIZE) {
                    raf.close()
                    return null
                }
                h.flip()
                val magic = ByteArray(4)
                h.get(magic)
                if (!magic.contentEquals(MAGIC) || h.int != FORMAT_VERSION || h.int != rulesVersion || h.int != 1) {
                    raf.close()
                    return null
                }
                val fpSize = h.long
                val fpCrc = h.long
                if (expectedFp != null && (fpSize != expectedFp.size || fpCrc != expectedFp.crc)) {
                    raf.close()
                    return null
                }
                val n = h.int
                val indexLength = h.int
                val totalChars = h.long
                val indexOffset = h.long
                if (n < 0 || indexOffset < HEADER_SIZE.toLong() || indexLength < 0 ||
                    indexOffset + indexLength.toLong() + 4L != fileLen ||
                    indexLength.toLong() + 4L > Int.MAX_VALUE.toLong()
                ) {
                    raf.close()
                    return null
                }

                val idx = ByteBuffer.allocate(indexLength + 4).order(ByteOrder.LITTLE_ENDIAN)
                var p = indexOffset
                while (idx.hasRemaining()) {
                    val r = ch.read(idx, p)
                    if (r < 0) {
                        raf.close()
                        return null
                    }
                    p += r
                }
                idx.flip()

                val cf = ChapterFile(file, rulesVersion, SourceFingerprint(fpSize, fpCrc), raf)
                val cap = maxOf(n, 1)
                cf.starts = LongArray(cap)
                cf.lens = IntArray(cap)
                cf.flags = IntArray(cap)
                cf.charOffsets = LongArray(cap)
                cf.titles = arrayOfNulls(cap)

                var offsetAcc = 0L
                var titleBuf = CharArray(64)
                for (i in 0 until n) {
                    if (idx.remaining() < 20) {
                        raf.close()
                        return null
                    }
                    val s = idx.long
                    val len = idx.int
                    val fl = idx.int
                    val tl = idx.int
                    val needed = tl.toLong() * 2L + 4L
                    if (len < 0 || tl < 0 || idx.remaining().toLong() < needed ||
                        s < HEADER_SIZE.toLong() || s + len.toLong() * 2L > indexOffset
                    ) {
                        raf.close()
                        return null
                    }
                    if (titleBuf.size < tl) titleBuf = CharArray(maxOf(tl, titleBuf.size * 2))
                    for (k in 0 until tl) titleBuf[k] = idx.char
                    cf.starts[i] = s
                    cf.lens[i] = len
                    cf.flags[i] = fl
                    cf.charOffsets[i] = offsetAcc
                    cf.titles[i] = String(titleBuf, 0, tl)
                    offsetAcc += len
                }
                val foot = ByteArray(4)
                idx.get(foot)
                if (!foot.contentEquals(FOOTER)) {
                    raf.close()
                    return null
                }
                cf.count = n
                cf.total = totalChars
                cf.isComplete = true
                return cf
            } catch (_: Exception) {
                try { raf.close() } catch (_: Exception) {}
                return null
            }
        }

        /** 新建一份"建库中"的 `.slb`，返回边建边读的 [ChapterFile] 和写入端。 */
        fun startBuilding(
            file: File,
            fp: SourceFingerprint,
            rulesVersion: Int,
            flushPerChapter: Boolean = true,
        ): Pair<ChapterFile, ChapterFileWriter> {
            file.parentFile?.mkdirs()
            file.delete()
            val wraf = RandomAccessFile(file, "rw")
            val wch = wraf.channel
            val h = header(rulesVersion, fp, state = 0, chapters = 0, indexLength = 0, totalChars = 0, indexOffset = 0)
            while (h.hasRemaining()) wch.write(h)
            wch.position(HEADER_SIZE.toLong())
            val rraf = RandomAccessFile(file, "r")
            val cf = ChapterFile(file, rulesVersion, fp, rraf)
            return cf to ChapterFileWriter(cf, wraf, flushPerChapter)
        }
    }
}
