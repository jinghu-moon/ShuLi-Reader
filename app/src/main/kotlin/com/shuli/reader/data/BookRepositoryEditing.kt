package com.shuli.reader.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import reader.layout.ChapterFile
import reader.layout.EditDiff
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.UnmappableCharacterException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** 精校 TXT 导出选项：`null` 表示跟随原书检测到的编码或换行风格。 */
data class ExportOptions(
    val charsetName: String? = null,
    val useCrlf: Boolean? = null,
)

/**
 * 章节内容编辑、原文快照还原、全书替换、安全导出与外链写回同步。
 *
 * - 重型 `.slb` 重写与导出使用按书粒度的 [bookLockFn]，仅在替换句柄与提交元数据时短暂持 [stateMutex]。
 * - 原文快照按书分目录存储，并在内存缓存已存在章节集合，彻底消除 UI 线程 `File.isFile` 系统调用。
 * - 导出改为单遍流式写入，避免全书双读、逐行 `split` 与逐行 `toByteArray`。
 */
internal class BookChapterEditor(
    private val appContext: Context,
    private val root: File,
    private val snapshotsDir: File,
    private val store: BookMetadataStore,
    private val stateMutex: Mutex,
    private val bookLockFn: (String) -> Mutex,
    private val ioScope: CoroutineScope,
    private val booksFlow: MutableStateFlow<List<LocalBook>>,
    private val revisionsFlow: MutableStateFlow<List<ChapterRevision>>,
    private val openHandles: LinkedHashMap<String, ChapterFile>,
    private val putHandleLocked: (String, ChapterFile) -> Unit,
    private val openBookFn: suspend (LocalBook) -> ChapterFile?,
    private val pageCacheFileFn: (String) -> File,
) {
    private val syncJobs = ConcurrentHashMap<String, Job>()
    private val snapshotIndex = ConcurrentHashMap<String, MutableSet<Int>>()

    private fun bookSnapshotDir(bookId: String): File = File(snapshotsDir, bookId)

    fun snapshotFile(bookId: String, chapterIndex: Int): File =
        File(bookSnapshotDir(bookId), "ch$chapterIndex.orig")

    /** 仅查询内存缓存，零主线程磁盘 I/O。 */
    fun hasOriginalSnapshot(bookId: String, chapterIndex: Int): Boolean =
        snapshotIndex[bookId]?.contains(chapterIndex) == true

    fun warmSnapshotCache() {
        val dirs = snapshotsDir.listFiles() ?: return
        for (entry in dirs) {
            if (entry.isDirectory) {
                val set = ConcurrentHashMap.newKeySet<Int>()
                entry.listFiles()?.forEach { f ->
                    val name = f.name
                    if (name.startsWith("ch") && name.endsWith(".orig")) {
                        name.substring(2, name.length - 5).toIntOrNull()?.let { set.add(it) }
                    }
                }
                if (set.isNotEmpty()) snapshotIndex[entry.name] = set
            }
        }
    }

    private fun markSnapshotExists(bookId: String, chapterIndex: Int) {
        snapshotIndex.computeIfAbsent(bookId) { ConcurrentHashMap.newKeySet() }.add(chapterIndex)
    }

    private fun markSnapshotRemoved(bookId: String, chapterIndex: Int) {
        snapshotIndex[bookId]?.remove(chapterIndex)
    }

    fun deleteSnapshots(bookId: String) {
        snapshotIndex.remove(bookId)
        bookSnapshotDir(bookId).deleteRecursively()
    }

    /** 编辑单章并原子写回 `.slb`，同时保存首次原文快照、写入修订 Diff 历史并失效页数缓存。 */
    suspend fun editChapter(
        bookId: String,
        chapterIndex: Int,
        newText: String,
        source: String = "chapter",
    ): Result<ChapterFile> = withContext(Dispatchers.IO) {
        runCatching {
            bookLockFn(bookId).withLock {
                editChapterLocked(bookId, chapterIndex, newText, source)
            }
        }
    }

    private suspend fun editChapterLocked(
        bookId: String,
        chapterIndex: Int,
        newText: String,
        source: String,
    ): ChapterFile {
        val (book, handle) = stateMutex.withLock {
            val b = booksFlow.value.firstOrNull { it.id == bookId } ?: error("书籍不存在")
            val h = openHandles[bookId]
                ?: ChapterFile.openComplete(File(root, "$bookId.slb"), b.rulesVersion)
                ?: error("无法打开书籍缓存")
            b to h
        }
        check(handle.isComplete) { "书籍正在建库中，请稍后再编辑" }

        val oldChars = handle.readChapter(chapterIndex)
        val oldSeq = CharBuffer.wrap(oldChars)
        val edit = EditDiff.compute(oldSeq, newText) ?: return handle

        // 仅在该章首次被编辑时落盘一次原始规范化文本，支持任意时刻一键还原原文
        val snap = snapshotFile(bookId, chapterIndex)
        if (!hasOriginalSnapshot(bookId, chapterIndex) && !snap.isFile) {
            snap.parentFile?.mkdirs()
            BufferedWriter(OutputStreamWriter(FileOutputStream(snap), Charsets.UTF_8)).use { w ->
                w.write(oldChars)
            }
            markSnapshotExists(bookId, chapterIndex)
        }

        val chapterTitle = runCatching { handle.title(chapterIndex) }.getOrDefault("第 ${chapterIndex + 1} 章")
        val snippet = EditDiff.extractSnippet(oldSeq, newText, edit)
        val now = System.currentTimeMillis()
        val revision = ChapterRevision(
            id = "rev-$now-${UUID.randomUUID().toString().take(6)}",
            bookId = bookId,
            chapterIndex = chapterIndex,
            chapterTitle = chapterTitle,
            editStart = edit.start,
            oldSnippet = snippet.oldSnippet,
            newSnippet = snippet.newSnippet,
            contextBefore = snippet.contextBefore,
            contextAfter = snippet.contextAfter,
            delta = edit.delta,
            timestamp = now,
            source = source,
        )

        val updatedHandle = handle.rewriteChapters(mapOf(chapterIndex to newText.toCharArray()))
        pageCacheFileFn(bookId).delete()

        stateMutex.withLock {
            putHandleLocked(bookId, updatedHandle)
            val curRevs = revisionsFlow.value
            val nextRevisions = ArrayList<ChapterRevision>(minOf(curRevs.size + 1, MAX_REVISIONS)).apply {
                add(revision)
                val take = minOf(curRevs.size, MAX_REVISIONS - 1)
                for (k in 0 until take) add(curRevs[k])
            }
            store.writeRevisions(nextRevisions)
            revisionsFlow.value = nextRevisions

            val nextBooks = booksFlow.value.map { b ->
                if (b.id != bookId) b
                else b.copy(
                    totalChars = updatedHandle.totalChars,
                    editCount = b.editCount + 1,
                )
            }
            store.writeIndex(nextBooks)
            booksFlow.value = nextBooks
        }
        scheduleAutoSync(bookId)
        return updatedHandle
    }

    /** 批量更新章节标题（仅重写受影响章节的首行标题，未改章节零拷贝），用于「补全章节名」与「编辑单章」。 */
    suspend fun renameChapters(
        bookId: String,
        newTitles: Map<Int, String>,
    ): Result<ChapterFile> = withContext(Dispatchers.IO) {
        runCatching {
            bookLockFn(bookId).withLock {
                val (book, handle) = stateMutex.withLock {
                    val b = booksFlow.value.firstOrNull { it.id == bookId } ?: error("书籍不存在")
                    val h = openHandles[bookId]
                        ?: ChapterFile.openComplete(File(root, "$bookId.slb"), b.rulesVersion)
                        ?: error("无法打开书籍缓存")
                    b to h
                }
                check(handle.isComplete) { "书籍正在建库中，请稍后再编辑" }
                val replacements = LinkedHashMap<Int, CharArray>()
                for ((idx, rawTitle) in newTitles) {
                    val clean = rawTitle.trim().replace('\n', ' ').replace('\r', ' ')
                    if (clean.isEmpty() || idx !in 0 until handle.chapterCount) continue
                    val oldChars = handle.readChapter(idx)
                    val outChars = if (handle.hasHeading(idx)) {
                        var nl = -1
                        for (k in oldChars.indices) {
                            if (oldChars[k] == '\n') { nl = k; break }
                        }
                        if (nl >= 0) {
                            val suffixLen = oldChars.size - nl
                            val buf = CharArray(clean.length + suffixLen)
                            clean.toCharArray(buf, 0, 0, clean.length)
                            System.arraycopy(oldChars, nl, buf, clean.length, suffixLen)
                            buf
                        } else {
                            clean.toCharArray()
                        }
                    } else {
                        val buf = CharArray(clean.length + 1 + oldChars.size)
                        clean.toCharArray(buf, 0, 0, clean.length)
                        buf[clean.length] = '\n'
                        System.arraycopy(oldChars, 0, buf, clean.length + 1, oldChars.size)
                        buf
                    }
                    replacements[idx] = outChars
                }
                if (replacements.isEmpty()) return@withLock handle
                val updatedHandle = handle.rewriteChapters(replacements)
                pageCacheFileFn(bookId).delete()
                stateMutex.withLock {
                    putHandleLocked(bookId, updatedHandle)
                    val nextBooks = booksFlow.value.map { b ->
                        if (b.id != bookId) b
                        else b.copy(
                            totalChars = updatedHandle.totalChars,
                            editCount = b.editCount + replacements.size,
                        )
                    }
                    store.writeIndex(nextBooks)
                    booksFlow.value = nextBooks
                }
                scheduleAutoSync(bookId)
                updatedHandle
            }
        }
    }

    /** 一键还原某章到首次编辑前的原始规范化文本，并记录一条还原日志（同一把书锁下原子执行）。 */
    suspend fun revertChapterToOriginal(
        bookId: String,
        chapterIndex: Int,
    ): Result<ChapterFile> = withContext(Dispatchers.IO) {
        runCatching {
            bookLockFn(bookId).withLock {
                val snap = snapshotFile(bookId, chapterIndex)
                check(snap.isFile) { "本章暂无可还原的原文快照" }
                val original = snap.readText(Charsets.UTF_8)
                val updated = editChapterLocked(bookId, chapterIndex, original, source = "revert")
                snap.delete()
                markSnapshotRemoved(bookId, chapterIndex)
                updated
            }
        }
    }

    /**
     * 全书精确替换错别字（单遍流式扫描与复用缓冲 + 最多保留 500 条修订日志），
     * 避免全书三遍扫描与多余的 UUID/String/快照风暴。
     */
    suspend fun replaceAllInBook(
        bookId: String,
        target: String,
        replacement: String,
    ): Result<Pair<ChapterFile, Int>> = withContext(Dispatchers.IO) {
        runCatching {
            require(target.isNotEmpty()) { "查找词不能为空" }
            bookLockFn(bookId).withLock {
                val (book, handle) = stateMutex.withLock {
                    val b = booksFlow.value.firstOrNull { it.id == bookId } ?: error("书籍不存在")
                    val h = openHandles[bookId]
                        ?: ChapterFile.openComplete(File(root, "$bookId.slb"), b.rulesVersion)
                        ?: error("无法打开书籍缓存")
                    b to h
                }
                check(handle.isComplete) { "书籍正在建库中，请稍后再替换" }

                val replacements = HashMap<Int, CharArray>()
                val newRevs = ArrayList<ChapterRevision>()
                val now = System.currentTimeMillis()
                var totalHits = 0
                var readBuf: CharArray? = null
                val outBuf = StringBuilder(4096)
                val targetLen = target.length
                val snapDir = bookSnapshotDir(bookId)

                for (i in 0 until handle.chapterCount) {
                    val chLen = handle.chapterChars(i)
                    val chars = handle.readChapterInto(i, readBuf)
                    readBuf = chars
                    var hits = 0
                    var firstHit = -1
                    var cursor = 0
                    while (true) {
                        val found = indexOf(chars, chLen, target, cursor)
                        if (found < 0) break
                        if (hits == 0) {
                            firstHit = found
                            outBuf.setLength(0)
                            outBuf.ensureCapacity(chLen + 64)
                        }
                        outBuf.append(chars, cursor, found - cursor)
                        outBuf.append(replacement)
                        hits++
                        cursor = found + targetLen
                    }
                    if (hits > 0) {
                        outBuf.append(chars, cursor, chLen - cursor)
                        totalHits += hits
                        val snap = File(snapDir, "ch$i.orig")
                        if (!hasOriginalSnapshot(bookId, i) && !snap.isFile) {
                            snap.parentFile?.mkdirs()
                            BufferedWriter(OutputStreamWriter(FileOutputStream(snap), Charsets.UTF_8)).use { w ->
                                w.write(chars, 0, chLen)
                            }
                            markSnapshotExists(bookId, i)
                        }
                        val outArr = copyCharSequenceToArray(outBuf)
                        replacements[i] = outArr

                        if (newRevs.size < MAX_REVISIONS) {
                            val seq = CharBuffer.wrap(chars, 0, chLen)
                            val chTitle = runCatching { handle.title(i) }.getOrDefault("第 ${i + 1} 章")
                            val ctxS = (firstHit - 12).coerceAtLeast(0)
                            val ctxE = (firstHit + targetLen + 12).coerceAtMost(chLen)
                            newRevs += ChapterRevision(
                                id = "rev-$now-$i-${newRevs.size}",
                                bookId = bookId,
                                chapterIndex = i,
                                chapterTitle = chTitle,
                                editStart = firstHit,
                                oldSnippet = if (hits > 1) "$target (×$hits)" else target,
                                newSnippet = if (hits > 1) "$replacement (×$hits)" else replacement,
                                contextBefore = seq.subSequence(ctxS, firstHit).toString().replace('\n', ' '),
                                contextAfter = seq.subSequence(firstHit + targetLen, ctxE).toString().replace('\n', ' '),
                                delta = (replacement.length - targetLen) * hits,
                                timestamp = now,
                                source = "replace_all",
                            )
                        }
                    }
                }
                if (totalHits == 0) return@withLock handle to 0

                val updatedHandle = handle.rewriteChapters(replacements)
                pageCacheFileFn(bookId).delete()

                stateMutex.withLock {
                    putHandleLocked(bookId, updatedHandle)
                    if (newRevs.isNotEmpty()) {
                        val curRevs = revisionsFlow.value
                        val nextRevisions = ArrayList<ChapterRevision>(minOf(newRevs.size + curRevs.size, MAX_REVISIONS)).apply {
                            for (r in newRevs) if (size < MAX_REVISIONS) add(r)
                            for (r in curRevs) if (size < MAX_REVISIONS) add(r)
                        }
                        store.writeRevisions(nextRevisions)
                        revisionsFlow.value = nextRevisions
                    }

                    val nextBooks = booksFlow.value.map { b ->
                        if (b.id != bookId) b
                        else b.copy(
                            totalChars = updatedHandle.totalChars,
                            editCount = b.editCount + totalHits,
                        )
                    }
                    store.writeIndex(nextBooks)
                    booksFlow.value = nextBooks
                }
                scheduleAutoSync(bookId)
                updatedHandle to totalHits
            }
        }
    }

    /** 按启用的净化规则批量处理全书，保留原始快照与修订日志，支持随时回滚。 */
    suspend fun applyCleanupRules(
        bookId: String,
        rules: List<CleanupRule>,
    ): Result<Pair<ChapterFile, Int>> = withContext(Dispatchers.IO) {
        runCatching {
            val compiledRules = CleanupRuleStore.compileActiveRules(rules)
            require(compiledRules.isNotEmpty()) { "请先启用至少一条有效的净化规则" }
            bookLockFn(bookId).withLock {
                val (book, handle) = stateMutex.withLock {
                    val b = booksFlow.value.firstOrNull { it.id == bookId } ?: error("书籍不存在")
                    val h = openHandles[bookId]
                        ?: ChapterFile.openComplete(File(root, "$bookId.slb"), b.rulesVersion)
                        ?: error("无法打开书籍缓存")
                    b to h
                }
                check(handle.isComplete) { "书籍正在建库中，请稍后再净化" }

                val replacements = HashMap<Int, CharArray>()
                val newRevs = ArrayList<ChapterRevision>()
                val now = System.currentTimeMillis()
                var totalHits = 0
                var readBuf: CharArray? = null
                val snapDir = bookSnapshotDir(bookId)

                for (i in 0 until handle.chapterCount) {
                    val chLen = handle.chapterChars(i)
                    val chars = handle.readChapterInto(i, readBuf)
                    readBuf = chars
                    var current: CharSequence = CharBuffer.wrap(chars, 0, chLen)
                    var chHits = 0
                    for (compiled in compiledRules) {
                        val (nextSeq, hits) = compiled.apply(current)
                        if (hits > 0) {
                            current = nextSeq
                            chHits += hits
                        }
                    }
                    if (chHits > 0) {
                        totalHits += chHits
                        val snap = File(snapDir, "ch$i.orig")
                        if (!hasOriginalSnapshot(bookId, i) && !snap.isFile) {
                            snap.parentFile?.mkdirs()
                            BufferedWriter(OutputStreamWriter(FileOutputStream(snap), Charsets.UTF_8)).use { w ->
                                w.write(chars, 0, chLen)
                            }
                            markSnapshotExists(bookId, i)
                        }
                        val outArr = copyCharSequenceToArray(current)
                        replacements[i] = outArr
                        if (newRevs.size < MAX_REVISIONS) {
                            val chTitle = runCatching { handle.title(i) }.getOrDefault("第 ${i + 1} 章")
                            newRevs += ChapterRevision(
                                id = "rev-cln-$now-$i-${newRevs.size}",
                                bookId = bookId,
                                chapterIndex = i,
                                chapterTitle = chTitle,
                                editStart = 0,
                                oldSnippet = "净化规则 (×$chHits)",
                                newSnippet = "已清理 $chHits 处",
                                contextBefore = "",
                                contextAfter = "",
                                delta = outArr.size - chLen,
                                timestamp = now,
                                source = "cleanup",
                            )
                        }
                    }
                }
                if (totalHits == 0) return@withLock handle to 0

                val updatedHandle = handle.rewriteChapters(replacements)
                pageCacheFileFn(bookId).delete()

                stateMutex.withLock {
                    putHandleLocked(bookId, updatedHandle)
                    if (newRevs.isNotEmpty()) {
                        val curRevs = revisionsFlow.value
                        val nextRevisions = ArrayList<ChapterRevision>(minOf(newRevs.size + curRevs.size, MAX_REVISIONS)).apply {
                            for (r in newRevs) if (size < MAX_REVISIONS) add(r)
                            for (r in curRevs) if (size < MAX_REVISIONS) add(r)
                        }
                        store.writeRevisions(nextRevisions)
                        revisionsFlow.value = nextRevisions
                    }
                    val nextBooks = booksFlow.value.map { b ->
                        if (b.id != bookId) b
                        else b.copy(totalChars = updatedHandle.totalChars, editCount = b.editCount + totalHits)
                    }
                    store.writeIndex(nextBooks)
                    booksFlow.value = nextBooks
                }
                scheduleAutoSync(bookId)
                updatedHandle to totalHits
            }
        }
    }

    /**
     * 导出精校 TXT 到 SAF 目标 URI：
     * - 单遍流式写入（跳过全书双读、逐行 `split` 与逐行 `toByteArray`）；
     * - 非 UTF-8 编码遇无法编码字符时抛出 [UnmappableCharacterException] 并直接回退为 UTF-8；
     * - UTF-8 直接流式写入目标 URI，避免额外临时文件双写。
     */
    suspend fun exportToUri(
        book: LocalBook,
        targetUri: Uri,
        preferOriginalCharset: Boolean = true,
    ): Result<String> = exportToUri(
        book = book,
        targetUri = targetUri,
        options = ExportOptions(
            charsetName = if (preferOriginalCharset) null else Charsets.UTF_8.name(),
            useCrlf = null,
        ),
    )

    suspend fun exportToUri(
        book: LocalBook,
        targetUri: Uri,
        options: ExportOptions,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            bookLockFn(book.id).withLock {
                val handle = openBookFn(book) ?: error("无法打开书籍缓存")
                check(handle.isComplete) { "书籍仍在建库中，请稍后导出" }

                val requestedCharset = runCatching {
                    Charset.forName(options.charsetName ?: book.charset)
                }.getOrDefault(Charsets.UTF_8)
                val nl = if (options.useCrlf ?: book.prefersCrlf) "\r\n" else "\n"
                val nlLabel = if (nl == "\r\n") "CRLF" else "LF"
                var finalCharset = requestedCharset
                var upgradedToUtf8 = false

                if (requestedCharset != Charsets.UTF_8) {
                    val tmp = File(root, "${book.id}.${System.nanoTime()}.export.tmp")
                    try {
                        try {
                            writeFormattedBook(handle, tmp, requestedCharset, nl)
                        } catch (_: UnmappableCharacterException) {
                            finalCharset = Charsets.UTF_8
                            upgradedToUtf8 = true
                            writeFormattedBook(handle, tmp, Charsets.UTF_8, nl)
                        }
                        val outStream = appContext.contentResolver.openOutputStream(targetUri, "wt")
                            ?: error("目标位置不可写")
                        outStream.use { out ->
                            tmp.inputStream().use { input -> input.copyTo(out, bufferSize = 64 * 1024) }
                            out.flush()
                        }
                    } finally {
                        tmp.delete()
                    }
                } else {
                    val outStream = appContext.contentResolver.openOutputStream(targetUri, "wt")
                        ?: error("目标位置不可写")
                    outStream.use { raw ->
                        streamFormattedBook(handle, BufferedOutputStream(raw, 64 * 1024), Charsets.UTF_8, nl)
                    }
                }

                if (upgradedToUtf8) {
                    "已导出为 UTF-8 / $nlLabel（原文含 ${requestedCharset.name()} 无法编码的字符）"
                } else {
                    "已导出为 ${finalCharset.name()} / $nlLabel"
                }
            }
        }
    }

    private suspend fun writeFormattedBook(
        handle: ChapterFile,
        tmp: File,
        charset: Charset,
        nl: String,
    ) {
        BufferedOutputStream(FileOutputStream(tmp), 64 * 1024).use { raw ->
            streamFormattedBook(handle, raw, charset, nl)
        }
    }

    private suspend fun streamFormattedBook(
        handle: ChapterFile,
        out: BufferedOutputStream,
        charset: Charset,
        nl: String,
    ) {
        val encoder = charset.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val writer = BufferedWriter(OutputStreamWriter(out, encoder), 32 * 1024)
        val indent = "\u3000\u3000"
        var readBuf: CharArray? = null
        val ctx = currentCoroutineContext()
        for (i in 0 until handle.chapterCount) {
            ctx.ensureActive()
            val len = handle.chapterChars(i)
            val chars = handle.readChapterInto(i, readBuf)
            readBuf = chars
            val hasHeading = handle.hasHeading(i)
            var s = 0
            var lineIdx = 0
            while (s <= len) {
                var e = s
                while (e < len && chars[e] != '\n') e++
                val lineLen = e - s
                val blank = if (lineLen == 0) true else isBlankRange(chars, s, e)
                val isHeading = lineIdx == 0 && hasHeading
                if (!isHeading && !blank) writer.write(indent)
                if (lineLen > 0) writer.write(chars, s, lineLen)
                writer.write(nl)
                if (e >= len) break
                s = e + 1
                lineIdx++
            }
            writer.write(nl)
        }
        writer.flush()
    }

    private fun isBlankRange(chars: CharArray, start: Int, end: Int): Boolean {
        for (k in start until end) if (!chars[k].isWhitespace()) return false
        return true
    }

    private fun indexOf(chars: CharArray, len: Int, target: String, fromIndex: Int): Int {
        val tLen = target.length
        val maxStart = len - tLen
        if (fromIndex > maxStart) return -1
        val first = target[0]
        var i = fromIndex
        while (i <= maxStart) {
            if (chars[i] != first) {
                i++
                continue
            }
            var j = 1
            while (j < tLen && chars[i + j] == target[j]) j++
            if (j == tLen) return i
            i++
        }
        return -1
    }

    /** 尝试同步写回原文件 URI；只读或丢失时自动降级并提示。 */
    suspend fun syncToLinkedSource(book: LocalBook): Result<String> = withContext(Dispatchers.IO) {
        val raw = book.linkedSourceUri ?: return@withContext Result.failure(
            IllegalStateException("该书无可用外部写回链接，已保持应用内保存"),
        )
        exportToUri(book, Uri.parse(raw), preferOriginalCharset = true).onFailure {
            stateMutex.withLock {
                val next = booksFlow.value.map { b ->
                    if (b.id != book.id) b else b.copy(linkedSourceUri = null, syncToSource = false)
                }
                store.writeIndex(next)
                booksFlow.value = next
            }
        }
    }

    suspend fun setSyncToSource(bookId: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        stateMutex.withLock {
            val next = booksFlow.value.map { b ->
                if (b.id != bookId) b
                else b.copy(syncToSource = enabled && b.linkedSourceUri != null)
            }
            store.writeIndex(next)
            booksFlow.value = next
        }
        if (!enabled) {
            syncJobs.remove(bookId)?.cancel()
        }
    }

    /** 连续编辑停止 15 秒后在后台自动写回已关联外部原文件。 */
    private fun scheduleAutoSync(bookId: String) {
        val book = booksFlow.value.firstOrNull { it.id == bookId } ?: return
        if (!book.syncToSource || book.linkedSourceUri == null) return
        syncJobs.remove(bookId)?.cancel()
        syncJobs[bookId] = ioScope.launch {
            delay(15_000)
            val latest = booksFlow.value.firstOrNull { it.id == bookId } ?: return@launch
            if (latest.syncToSource && latest.linkedSourceUri != null) {
                syncToLinkedSource(latest)
            }
        }
    }

    /** 退出阅读页时立即冲刷挂起的自动同步任务。 */
    fun flushPendingSync(bookId: String) {
        val pending = syncJobs.remove(bookId) ?: return
        pending.cancel()
        ioScope.launch {
            val latest = booksFlow.value.firstOrNull { it.id == bookId } ?: return@launch
            if (latest.syncToSource && latest.linkedSourceUri != null) {
                syncToLinkedSource(latest)
            }
        }
    }

    private companion object {
        const val MAX_REVISIONS = 500
    }
}

/**
 * 将任意 [CharSequence] 零中间 `String` 地拷贝为独立 [CharArray]。
 * 使用 Kotlin 标准库推荐的 `toCharArray(destination, destinationOffset, startIndex, endIndex)` 重载。
 */
internal fun copyCharSequenceToArray(seq: CharSequence): CharArray {
    val len = seq.length
    if (len == 0) return CharArray(0)
    if (seq is StringBuffer) return seq.toString().toCharArray()
    val outArr = CharArray(len)
    when (seq) {
        is StringBuilder -> seq.toCharArray(outArr, 0, 0, len)
        is String -> seq.toCharArray(outArr, 0, 0, len)
        else -> for (k in 0 until len) outArr[k] = seq[k]
    }
    return outArr
}
