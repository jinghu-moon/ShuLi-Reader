package reader.layout

import java.io.File
import java.io.Reader

/** 打开一本书的入口：有效缓存直接用，没有就后台建库并立刻返回。 */
object BookOpener {
    class Opened(val book: ChapterFile, val fromCache: Boolean, val job: Thread?)

    fun open(source: File, cache: File, pre: TextPreprocessor, rulesVersion: Int): Opened {
        val fp = SourceFingerprint.of(source)
        ChapterFile.openComplete(cache, rulesVersion, fp)?.let { return Opened(it, true, null) }

        val (book, writer) = ChapterFile.startBuilding(cache, fp, rulesVersion)
        val job = Thread({
            try {
                pre.processFile(source, writer)
                writer.complete()
            } catch (e: Throwable) {
                writer.failed(e)
            }
        }, "book-build")
        job.isDaemon = true
        job.start()
        return Opened(book, false, job)
    }

    /**
     * 从已探测并回放的单次解码 Reader 建库（如 Android SAF Uri），不需要先把源文件拷贝
     * 一份到磁盘，也不得为建库再次打开来源。
     */
    fun buildFromReader(
        cache: File,
        fp: SourceFingerprint,
        profile: TextPreprocessor.Profile,
        pre: TextPreprocessor,
        rulesVersion: Int,
        openReader: () -> Reader,
        onComplete: ((ChapterFile) -> Unit)? = null,
        onFinished: ((Result<ChapterFile>) -> Unit)? = null,
    ): Opened {
        val (book, writer) = ChapterFile.startBuilding(cache, fp, rulesVersion)
        val job = Thread({
            try {
                openReader().use { reader ->
                    pre.process(reader, profile, writer)
                }
                writer.complete()
                onComplete?.invoke(book)
                onFinished?.invoke(Result.success(book))
            } catch (e: Throwable) {
                writer.failed(e)
                onFinished?.invoke(Result.failure(e))
            }
        }, "book-build")
        job.isDaemon = true
        job.start()
        return Opened(book, false, job)
    }
}

/** 阅读位置：章 + 段 + 段内偏移。 */
data class ReadingPosition(val chapter: Int, val paragraph: Int, val offset: Int)

object ChapterText {
    /** 各段落在章文本里的起点。 */
    fun paragraphStarts(text: CharArray): IntArray {
        if (text.isEmpty()) return intArrayOf(0)
        var n = 1
        for (c in text) if (c == '\n') n++
        val out = IntArray(n)
        var k = 1
        for (i in text.indices) if (text[i] == '\n') out[k++] = i + 1
        return out
    }

    fun locate(chapter: Int, text: CharArray, charOffset: Int): ReadingPosition {
        val off = charOffset.coerceIn(0, text.size)
        var para = 0
        var paraStart = 0
        for (i in 0 until off) {
            if (text[i] == '\n') {
                para++
                paraStart = i + 1
            }
        }
        return ReadingPosition(chapter, para, off - paraStart)
    }

    fun charOffset(text: CharArray, p: ReadingPosition): Int {
        if (text.isEmpty()) return 0
        val targetPara = p.paragraph.coerceAtLeast(0)
        var para = 0
        var paraStart = 0
        var i = 0
        while (i < text.size && para < targetPara) {
            if (text[i] == '\n') {
                para++
                paraStart = i + 1
            }
            i++
        }
        var paraEnd = paraStart
        while (paraEnd < text.size && text[paraEnd] != '\n') paraEnd++
        return (paraStart + p.offset).coerceIn(paraStart, paraEnd)
    }
}
