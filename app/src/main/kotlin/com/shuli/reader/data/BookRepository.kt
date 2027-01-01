package com.shuli.reader.data

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import reader.layout.BookOpener
import reader.layout.BookSearchEngine
import reader.layout.ChapterFile
import reader.layout.GlobalSearchHit
import reader.layout.SourceFingerprint
import reader.layout.TextPreprocessor
import reader.layout.TocRule
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 本地书库（单一权威源：`.slb` 章节缓存 + `index.json` + `revisions.json`）。
 *
 * - 锁分离：`stateMutex` 仅保护内存状态与轻量元数据写入；重型 `.slb` 重写/导出使用按书粒度的 `bookLocks`，互不阻塞。
 * - 句柄缓存：有界 LRU 限制同时打开的 `.slb` 句柄数与索引内存。
 * - 进度写入：相同进度短路，磁盘 `index.json` 节流合并（3 秒防抖 + 退出冲刷）。
 */
class BookRepository(context: Context) {

    private val appContext = context.applicationContext
    private val root: File = File(appContext.filesDir, "library").apply { mkdirs() }
    private val snapshotsDir: File = File(root, "snapshots").apply { mkdirs() }
    val coversDir: File = File(root, "covers").apply { mkdirs() }
    private val store = BookMetadataStore(root)

    private val _books = MutableStateFlow<List<LocalBook>>(emptyList())
    val books: StateFlow<List<LocalBook>> = _books.asStateFlow()

    private val _groups = MutableStateFlow<List<BookGroup>>(emptyList())
    val groups: StateFlow<List<BookGroup>> = _groups.asStateFlow()

    private val _revisions = MutableStateFlow<List<ChapterRevision>>(emptyList())
    val revisions: StateFlow<List<ChapterRevision>> = _revisions.asStateFlow()

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateMutex = Mutex()
    private val bookLocks = ConcurrentHashMap<String, Mutex>()
    private val openHandles = LinkedHashMap<String, ChapterFile>(16, 0.75f, true)
    private val indexingDeferreds = ConcurrentHashMap<String, CompletableDeferred<Result<ChapterFile>>>()
    @Volatile private var progressDirty = false
    @Volatile private var progressFlushJob: Job? = null

    private fun bookLock(bookId: String): Mutex = bookLocks.computeIfAbsent(bookId) { Mutex() }

    private fun putHandleLocked(bookId: String, handle: ChapterFile) {
        openHandles[bookId] = handle
        evictHandlesIfNeededLocked(keepId = bookId)
    }

    private fun evictHandlesIfNeededLocked(keepId: String? = null) {
        if (openHandles.size <= MAX_OPEN_HANDLES) return
        val iter = openHandles.entries.iterator()
        while (openHandles.size > MAX_OPEN_HANDLES && iter.hasNext()) {
            val (id, cf) = iter.next()
            if (id != keepId && cf.isComplete && !indexingDeferreds.containsKey(id)) {
                iter.remove()
                cf.close()
            }
        }
    }

    private val groupStore = BookGroupStore(store, stateMutex, _books, _groups)
    private val editor = BookChapterEditor(
        appContext = appContext,
        root = root,
        snapshotsDir = snapshotsDir,
        store = store,
        stateMutex = stateMutex,
        bookLockFn = ::bookLock,
        ioScope = ioScope,
        booksFlow = _books,
        revisionsFlow = _revisions,
        openHandles = openHandles,
        putHandleLocked = ::putHandleLocked,
        openBookFn = ::openBook,
        pageCacheFileFn = ::pageCacheFile,
    )

    suspend fun load() = withContext(Dispatchers.IO) {
        stateMutex.withLock {
            val loadedBooks = store.readIndex()
            val loadedGroups = store.readGroups()
            val validGroupIds = loadedGroups.mapTo(HashSet()) { it.id }
            var booksChanged = false
            val cleanedBooks = loadedBooks.map { b ->
                if (b.groupId != null && b.groupId !in validGroupIds) {
                    booksChanged = true
                    b.copy(groupId = null)
                } else b
            }
            val usedGroupIds = cleanedBooks.mapNotNullTo(HashSet()) { it.groupId }
            val cleanedGroups = loadedGroups.filter { it.id in usedGroupIds }
            if (booksChanged) store.writeIndex(cleanedBooks)
            if (cleanedGroups.size != loadedGroups.size) store.writeGroups(cleanedGroups)
            _books.value = cleanedBooks
            _groups.value = cleanedGroups
            _revisions.value = store.readRevisions()
        }
        editor.warmSnapshotCache()
    }

    fun hasOriginalSnapshot(bookId: String, chapterIndex: Int): Boolean =
        editor.hasOriginalSnapshot(bookId, chapterIndex)

    fun pageCacheFile(bookId: String): File = File(root, "$bookId.pages")

    suspend fun import(
        uri: Uri,
        mergeHardWraps: Boolean = true,
        knownName: String? = null,
        knownSize: Long? = null,
    ): Result<LocalBook> = withContext(Dispatchers.IO) {
        runCatching {
            var writableUri: String? = null
            try {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                appContext.contentResolver.takePersistableUriPermission(uri, flags)
                writableUri = uri.toString()
            } catch (_: Exception) {
                try {
                    appContext.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                } catch (_: Exception) {
                }
            }

            val (displayName, reportedSize) = if (knownName != null && knownSize != null) {
                knownName to knownSize
            } else {
                queryUriMeta(appContext, uri).let { (n, s) -> (knownName ?: n) to (knownSize ?: s) }
            }
            val options = TextPreprocessor.Options(
                normalizePunctuation = true,
                detectChapters = true,
                mergeHardWraps = mergeHardWraps,
            )
            val pre = TextPreprocessor(options)
            val rulesVersion = rulesVersionFor(mergeHardWraps)

            val sampleBuf = ByteArray(TextPreprocessor.SAMPLE_LIMIT)
            var got = 0
            var eof = false
            val firstStream = appContext.contentResolver.openInputStream(uri)
                ?: error("无法读取所选文件")
            var ownershipTransferred = false
            try {
                while (got < sampleBuf.size) {
                    val r = firstStream.read(sampleBuf, got, sampleBuf.size - got)
                    if (r < 0) {
                        eof = true
                        break
                    }
                    got += r
                }
                if (eof) firstStream.close()
                require(got > 0) { "文件内容为空" }

                val profile = pre.analyzeBytes(sampleBuf, got, truncated = !eof)
                val id = "book-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}"
                val cacheFile = File(root, "$id.slb")
                val fileSize = if (eof) got.toLong() else maxOf(reportedSize, got.toLong())
                val doneDeferred = CompletableDeferred<Result<ChapterFile>>()
                indexingDeferreds[id] = doneDeferred

                ownershipTransferred = !eof
                val opened = BookOpener.buildFromStream(
                    cache = cacheFile,
                    fp = SourceFingerprint(fileSize, 0L),
                    profile = profile,
                    pre = pre,
                    rulesVersion = rulesVersion,
                    openStream = {
                        // 复用已打开的首个流与已读取的 1 MiB 样本缓冲，避免二次 openInputStream 与重复读取
                        val prefix = ByteArrayInputStream(sampleBuf, 0, got)
                        if (eof) prefix else SequenceInputStream(prefix, firstStream)
                    },
                    onComplete = { finished ->
                        ioScope.launch {
                            stateMutex.withLock {
                                var changed = false
                                val next = _books.value.map { b ->
                                    if (b.id != id) b
                                    else {
                                        changed = true
                                        b.copy(
                                            chapterCount = finished.chapterCount,
                                            totalChars = finished.totalChars,
                                            isIndexing = false,
                                        )
                                    }
                                }
                                if (changed) {
                                    store.writeIndex(next)
                                    _books.value = next
                                }
                            }
                        }
                    },
                    onFinished = { result ->
                        indexingDeferreds.remove(id)
                        doneDeferred.complete(result)
                    },
                )

                val chapterFile = opened.book
                val ready = chapterFile.awaitChapter(0, 15_000)
                if (!ready) {
                    val cause = chapterFile.failure
                    chapterFile.abort()
                    opened.job?.join(5_000)
                    chapterFile.close()
                    cacheFile.delete()
                    indexingDeferreds.remove(id)
                    throw cause ?: IllegalArgumentException("文件内容为空或无法解析")
                }

                val book = LocalBook(
                    id = id,
                    title = displayName.toBookTitle(),
                    sourceName = displayName,
                    charset = profile.charset.name(),
                    byteSize = fileSize,
                    chapterCount = chapterFile.chapterCount,
                    totalChars = chapterFile.totalChars,
                    importedAt = System.currentTimeMillis(),
                    lastChapter = 0,
                    lastCharOffset = 0,
                    progress = 0f,
                    rulesVersion = rulesVersion,
                    linkedSourceUri = writableUri,
                    prefersCrlf = profile.prefersCrlf,
                    isIndexing = !chapterFile.isComplete,
                )

                stateMutex.withLock {
                    putHandleLocked(id, chapterFile)
                    val next = _books.value + book
                    store.writeIndex(next)
                    _books.value = next
                }
                book
            } catch (e: Throwable) {
                if (!ownershipTransferred) {
                    try { firstStream.close() } catch (_: Exception) {}
                }
                throw e
            }
        }
    }

    /** 顺序批量导入，使用 CompletableDeferred 零轮询等待当前书建库完成并及时释放句柄。 */
    suspend fun importBatch(
        uris: List<Uri>,
        mergeHardWraps: Boolean = true,
        onProgress: suspend (completed: Int, total: Int) -> Unit = { _, _ -> },
    ): ImportBatchOutcome = withContext(Dispatchers.IO) {
        val imported = ArrayList<LocalBook>()
        val failed = ArrayList<ImportFailure>()
        val total = uris.size

        uris.forEachIndexed { index, uri ->
            val (knownName, knownSize) = queryUriMeta(appContext, uri)
            val result = import(uri, mergeHardWraps, knownName = knownName, knownSize = knownSize)
            result.fold(
                onSuccess = { book ->
                    val deferred = indexingDeferreds[book.id]
                    val finished = if (deferred == null) {
                        true
                    } else {
                        withTimeoutOrNull(300_000L) { deferred.await() }?.isSuccess == true
                    }
                    val buildFailure = stateMutex.withLock { openHandles[book.id]?.failure }
                    if (buildFailure != null || !finished) {
                        delete(book.id)
                        failed += ImportFailure(
                            uri = uri.toString(),
                            name = knownName,
                            message = buildFailure?.message ?: "解析超时或失败，请稍后重试",
                        )
                    } else {
                        // 批量导入完成后主动释放多余句柄，避免大书库堆积 FD 与索引内存
                        stateMutex.withLock {
                            if (openHandles.size > MAX_OPEN_HANDLES) {
                                openHandles.remove(book.id)?.close()
                            }
                        }
                        imported += book
                    }
                },
                onFailure = { error ->
                    failed += ImportFailure(
                        uri = uri.toString(),
                        name = knownName,
                        message = error.message ?: "导入失败",
                    )
                },
            )
            onProgress(index + 1, total)
        }
        ImportBatchOutcome(imported = imported, failed = failed)
    }

    suspend fun openBook(book: LocalBook): ChapterFile? = withContext(Dispatchers.IO) {
        stateMutex.withLock {
            openHandles[book.id]?.let { existing ->
                if (existing.failure == null) return@withLock existing
            }
            val cacheFile = File(root, "${book.id}.slb")
            val cf = ChapterFile.openComplete(cacheFile, book.rulesVersion) ?: return@withLock null
            putHandleLocked(book.id, cf)
            cf
        }
    }

    suspend fun editChapter(
        bookId: String,
        chapterIndex: Int,
        newText: String,
        source: String = "chapter",
    ): Result<ChapterFile> = editor.editChapter(bookId, chapterIndex, newText, source)

    suspend fun revertChapterToOriginal(
        bookId: String,
        chapterIndex: Int,
    ): Result<ChapterFile> = editor.revertChapterToOriginal(bookId, chapterIndex)

    suspend fun replaceAllInBook(
        bookId: String,
        target: String,
        replacement: String,
    ): Result<Pair<ChapterFile, Int>> = editor.replaceAllInBook(bookId, target, replacement)

    suspend fun renameChapters(
        bookId: String,
        newTitles: Map<Int, String>,
    ): Result<ChapterFile> = editor.renameChapters(bookId, newTitles)

    suspend fun applyCleanupRules(
        bookId: String,
        rules: List<CleanupRule>,
    ): Result<Pair<ChapterFile, Int>> = editor.applyCleanupRules(bookId, rules)

    suspend fun exportToUri(
        book: LocalBook,
        targetUri: Uri,
        preferOriginalCharset: Boolean = true,
    ): Result<String> = editor.exportToUri(book, targetUri, preferOriginalCharset)

    suspend fun exportToUri(
        book: LocalBook,
        targetUri: Uri,
        options: ExportOptions,
    ): Result<String> = editor.exportToUri(book, targetUri, options)

    fun coverFileFor(book: LocalBook): File? {
        val name = book.customCoverFile ?: return null
        val f = File(coversDir, name)
        return if (f.isFile) f else null
    }

    /** 更新书籍元数据（书名、作者、简介、标签）。 */
    suspend fun updateBookMetadata(
        bookId: String,
        title: String,
        author: String,
        summary: String,
        tags: List<String>,
    ) = withContext(Dispatchers.IO) {
        val cleanTitle = title.trim().ifEmpty { "未命名" }.take(80)
        val cleanAuthor = author.trim().take(40)
        val cleanSummary = summary.trim().take(600)
        val cleanTags = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(8)
        stateMutex.withLock {
            val next = _books.value.map { b ->
                if (b.id != bookId) b
                else b.copy(
                    title = cleanTitle,
                    author = cleanAuthor,
                    summary = cleanSummary,
                    tags = cleanTags,
                )
            }
            store.writeIndex(next)
            _books.value = next
        }
    }

    /** 更新程序化封面的底色与质感样式（纯色 / 细纹 / 雾光 / 线框）。 */
    suspend fun updateBookAppearance(
        bookId: String,
        coverStyle: String,
        coverColorArgb: Int?,
    ) = withContext(Dispatchers.IO) {
        val cleanStyle = coverStyle.takeIf { it in setOf("solid", "linen", "mist", "frame") } ?: "solid"
        stateMutex.withLock {
            val next = _books.value.map { book ->
                if (book.id != bookId) book
                else book.copy(coverStyle = cleanStyle, coverColorArgb = coverColorArgb)
            }
            store.writeIndex(next)
            _books.value = next
        }
    }

    /** 导入自定义书籍封面（等比压缩至宽度 ≤ 600px JPEG，避免书架滚动 OOM 与掉帧）。 */
    suspend fun importBookCover(bookId: String, uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val outName = "${bookId}_${System.currentTimeMillis()}.jpg"
            val outFile = File(coversDir, outName)
            decodeAndSaveScaledJpeg(appContext, uri, outFile, maxDimPx = 600, quality = 85)
            stateMutex.withLock {
                var oldName: String? = null
                val next = _books.value.map { b ->
                    if (b.id != bookId) b
                    else {
                        oldName = b.customCoverFile
                        b.copy(customCoverFile = outName)
                    }
                }
                store.writeIndex(next)
                _books.value = next
                if (oldName != null && oldName != outName) {
                    File(coversDir, oldName).delete()
                }
            }
            outName
        }
    }

    suspend fun clearBookCover(bookId: String) = withContext(Dispatchers.IO) {
        stateMutex.withLock {
            var oldName: String? = null
            val next = _books.value.map { b ->
                if (b.id != bookId) b
                else {
                    oldName = b.customCoverFile
                    b.copy(customCoverFile = null)
                }
            }
            if (oldName != null) {
                File(coversDir, oldName).delete()
                store.writeIndex(next)
                _books.value = next
            }
        }
    }

    /**
     * 使用指定目录规则重新切分单本书籍的 `.slb` 章节缓存：
     * - 流式读取当前 `.slb` 章节内容喂给 [TextPreprocessor]，保留已有校对修改与标点清洗结果；
     * - 通过全书字符偏移映射尽量保持用户当前阅读位置不漂移。
     */
    suspend fun resegmentBook(
        bookId: String,
        rule: TocRule?,
    ): Result<LocalBook> = withContext(Dispatchers.IO) {
        runCatching {
            bookLock(bookId).withLock {
                val (book, oldHandle) = stateMutex.withLock {
                    val b = _books.value.firstOrNull { it.id == bookId } ?: error("书籍不存在")
                    val h = openHandles[bookId]
                        ?: ChapterFile.openComplete(File(root, "$bookId.slb"), b.rulesVersion)
                        ?: error("无法打开书籍缓存")
                    b to h
                }
                check(oldHandle.isComplete) { "书籍正在建库中，请稍后再试" }

                val oldGlobalOffset = oldHandle.chapterCharOffset(book.lastChapter.coerceIn(0, (oldHandle.chapterCount - 1).coerceAtLeast(0))) +
                    book.lastCharOffset.coerceAtLeast(0)
                val targetRules = rule?.let { listOf(it) }
                val options = TextPreprocessor.Options(
                    normalizePunctuation = false,
                    detectChapters = true,
                    mergeHardWraps = false,
                    tocRules = targetRules,
                    tocRuleId = rule?.id,
                )
                val pre = TextPreprocessor(options)
                val profile = TextPreprocessor.Profile(
                    charset = Charsets.UTF_8,
                    columns = false,
                    wrapWidth = 0,
                    fullAt = 0,
                    useIndent = false,
                    explicitBreaks = true,
                    prefersCrlf = book.prefersCrlf,
                    tocRule = rule,
                    tocPattern = rule?.rule?.takeIf { it.isNotEmpty() }?.let {
                        java.util.regex.Pattern.compile(it, java.util.regex.Pattern.MULTILINE)
                    },
                    fallbackSplit = rule != null && rule.rule.isEmpty(),
                )

                val tmpCache = File(root, "$bookId.reseg.tmp")
                val finalCache = File(root, "$bookId.slb")
                try {
                    val (tmpCf, writer) = ChapterFile.startBuilding(
                        file = tmpCache,
                        fp = SourceFingerprint(book.byteSize, 0L),
                        rulesVersion = book.rulesVersion,
                        flushPerChapter = false,
                    )
                    try {
                        ChapterFileReader(oldHandle).use { chReader ->
                            pre.process(chReader, profile, writer)
                        }
                        writer.complete()
                    } catch (e: Throwable) {
                        writer.failed(e)
                        tmpCf.close()
                        throw e
                    }
                    tmpCf.close()

                    val reopenedCheck = ChapterFile.openComplete(tmpCache, book.rulesVersion)
                        ?: error("重分章结果校验失败")
                    reopenedCheck.close()

                    val oldToClose = stateMutex.withLock {
                        openHandles.remove(bookId)
                    }
                    oldToClose?.close()

                    if (!tmpCache.renameTo(finalCache)) {
                        tmpCache.copyTo(finalCache, overwrite = true)
                        tmpCache.delete()
                    }
                    pageCacheFile(bookId).delete()
                    editor.deleteSnapshots(bookId)

                    val newHandle = ChapterFile.openComplete(finalCache, book.rulesVersion)
                        ?: error("无法重新打开缓存")
                    val (newChapter, newCharOffset) = locateGlobalOffset(newHandle, oldGlobalOffset)
                    val newProgress = if (newHandle.totalChars > 0L) {
                        (oldGlobalOffset.toDouble() / newHandle.totalChars.toDouble()).toFloat().coerceIn(0f, 1f)
                    } else 0f

                    val updatedBook = book.copy(
                        chapterCount = newHandle.chapterCount,
                        totalChars = newHandle.totalChars,
                        lastChapter = newChapter,
                        lastCharOffset = newCharOffset,
                        progress = newProgress,
                        tocRuleId = rule?.id,
                        isIndexing = false,
                    )
                    stateMutex.withLock {
                        putHandleLocked(bookId, newHandle)
                        val next = _books.value.map { if (it.id == bookId) updatedBook else it }
                        store.writeIndex(next)
                        _books.value = next
                    }
                    updatedBook
                } finally {
                    if (tmpCache.exists()) tmpCache.delete()
                }
            }
        }
    }

    /**
     * 跨书全文检索：按顺序扫描书架内 `.slb` 缓存，对未驻留 LRU 的书籍打开临时句柄并在单本扫描后立即关闭，
     * 避免大书库撑爆文件句柄或内存。
     */
    suspend fun searchAllBooks(
        query: String,
        hiddenGroupIds: Set<String> = emptySet(),
        includeHidden: Boolean = false,
        maxTotalHits: Int = 150,
        maxHitsPerBook: Int = 15,
        isCancelled: () -> Boolean = { false },
    ): List<GlobalSearchHit> = withContext(Dispatchers.IO) {
        val needle = query.trim()
        if (needle.isEmpty()) return@withContext emptyList()
        val snapshot = stateMutex.withLock { _books.value }
            .filter { includeHidden || it.groupId == null || it.groupId !in hiddenGroupIds }
            .sortedByDescending { it.lastReadAt ?: it.importedAt }
        val results = ArrayList<GlobalSearchHit>()
        for (book in snapshot) {
            if (isCancelled() || results.size >= maxTotalHits) break
            // 始终在书级互斥锁内使用句柄，避免并发 LRU 驱逐/编辑/删除关闭通道触发 ClosedChannelException
            bookLock(book.id).withLock {
                val cachedHandle = stateMutex.withLock { openHandles[book.id] }
                val handle = cachedHandle ?: ChapterFile.openComplete(File(root, "${book.id}.slb"), book.rulesVersion)
                    ?: return@withLock
                try {
                    if (!handle.isComplete) return@withLock
                    val remaining = (maxTotalHits - results.size).coerceAtMost(maxHitsPerBook)
                    val hits = BookSearchEngine.searchBookForLibrary(
                        bookId = book.id,
                        bookTitle = book.title,
                        chapterFile = handle,
                        query = needle,
                        maxHitsPerBook = remaining,
                        isCancelled = isCancelled,
                    )
                    results.addAll(hits)
                } finally {
                    if (cachedHandle == null) handle.close()
                }
            }
        }
        results
    }

    suspend fun syncToLinkedSource(book: LocalBook): Result<String> =
        editor.syncToLinkedSource(book)

    suspend fun setSyncToSource(bookId: String, enabled: Boolean) =
        editor.setSyncToSource(bookId, enabled)

    fun flushPendingSync(bookId: String) {
        editor.flushPendingSync(bookId)
        flushPendingProgress()
    }

    suspend fun togglePin(bookId: String) = withContext(Dispatchers.IO) {
        stateMutex.withLock {
            val next = _books.value.map { b ->
                if (b.id != bookId) b else b.copy(isPinned = !b.isPinned)
            }
            store.writeIndex(next)
            _books.value = next
        }
    }

    suspend fun updateProgress(
        bookId: String,
        chapterIndex: Int,
        charOffset: Int,
        progress: Float,
        sequence: Long = -1L,
    ) = withContext(Dispatchers.IO) {
        val ch = chapterIndex.coerceAtLeast(0)
        val off = charOffset.coerceAtLeast(0)
        val prog = progress.coerceIn(0f, 1f)
        stateMutex.withLock {
            val current = _books.value
            val idx = current.indexOfFirst { it.id == bookId }
            if (idx < 0) return@withLock
            val target = current[idx]
            // Negative sequence is an explicit unsequenced override (e.g. metadata sheet); it
            // advances the persisted generation. Versioned saves older than or equal to the
            // persisted generation are stale and must not overwrite a newer visible position.
            val effectiveSeq = if (sequence >= 0L) {
                if (sequence <= target.lastReadSeq) return@withLock
                sequence
            } else {
                if (target.lastReadSeq == Long.MAX_VALUE) Long.MAX_VALUE else target.lastReadSeq + 1L
            }
            if (target.lastChapter == ch && target.lastCharOffset == off &&
                target.progress == prog && target.lastReadSeq == effectiveSeq
            ) {
                return@withLock
            }
            val next = current.toMutableList()
            next[idx] = target.copy(
                lastChapter = ch,
                lastCharOffset = off,
                progress = prog,
                lastReadSeq = effectiveSeq,
                lastReadAt = System.currentTimeMillis(),
            )
            _books.value = next
            progressDirty = true
            if (progressFlushJob?.isActive != true) {
                progressFlushJob = ioScope.launch {
                    delay(PROGRESS_FLUSH_DELAY_MS)
                    flushProgressLocked()
                }
            }
        }
    }

    fun flushPendingProgress() {
        if (!progressDirty) return
        progressFlushJob?.cancel()
        progressFlushJob = null
        ioScope.launch { flushProgressLocked() }
    }

    /** N06: explicit completion flag, independent from the displayed progress ratio. */
    suspend fun setFinished(bookId: String, finished: Boolean) = withContext(Dispatchers.IO) {
        stateMutex.withLock {
            val current = _books.value
            val idx = current.indexOfFirst { it.id == bookId }
            if (idx < 0) return@withLock
            val target = current[idx]
            if (target.isFinished == finished) return@withLock
            val next = current.toMutableList()
            next[idx] = target.copy(isFinished = finished)
            _books.value = next
            // The library can be cleared while a deferred completion write is in flight;
            // losing this cache write must never crash the app process.
            runCatching { store.writeIndex(next) }
        }
    }

    private suspend fun flushProgressLocked() {
        stateMutex.withLock {
            if (!progressDirty) return
            progressDirty = false
            runCatching { store.writeIndex(_books.value) }
        }
    }

    fun saveProgressInBackground(
        bookId: String,
        chapterIndex: Int,
        charOffset: Int,
        progress: Float,
        sequence: Long = -1L,
    ) {
        ioScope.launch {
            updateProgress(bookId, chapterIndex, charOffset, progress, sequence)
            flushPendingProgress()
        }
    }

    suspend fun delete(bookId: String) = withContext(Dispatchers.IO) {
        bookLock(bookId).withLock {
            stateMutex.withLock {
                indexingDeferreds.remove(bookId)
                openHandles.remove(bookId)?.let { handle ->
                    handle.abort()
                    handle.close()
                }
                File(root, "$bookId.slb").delete()
                pageCacheFile(bookId).delete()
                val deletedBook = _books.value.firstOrNull { it.id == bookId }
                val deletedGroupId = deletedBook?.groupId
                deletedBook?.customCoverFile?.let { File(coversDir, it).delete() }
                val next = _books.value.filterNot { it.id == bookId }
                val pruned = groupStore.pruneInMemory(
                    books = next,
                    groups = _groups.value,
                    dissolveSingleIds = deletedGroupId?.let(::setOf) ?: emptySet(),
                )
                store.writeIndex(pruned.books)
                _books.value = pruned.books
                if (pruned.groupsChanged) {
                    store.writeGroups(pruned.groups)
                    _groups.value = pruned.groups
                }

                val nextRevs = _revisions.value.filterNot { it.bookId == bookId }
                if (nextRevs.size != _revisions.value.size) {
                    store.writeRevisions(nextRevs)
                    _revisions.value = nextRevs
                }
                editor.deleteSnapshots(bookId)
            }
            // 保留轻量 Mutex 条目，消除 remove 瞬间的双锁并发竞态
        }
    }

    suspend fun createGroupWithBooks(
        name: String,
        bookIds: Collection<String>,
    ): BookGroup = groupStore.createGroupWithBooks(name, bookIds)

    suspend fun moveBooksToGroup(
        bookIds: Collection<String>,
        groupId: String?,
    ) = groupStore.moveBooksToGroup(bookIds, groupId)

    suspend fun renameGroup(groupId: String, newName: String) =
        groupStore.renameGroup(groupId, newName)

    suspend fun toggleGroupPin(groupId: String) =
        groupStore.toggleGroupPin(groupId)

    suspend fun dissolveGroup(groupId: String) =
        groupStore.dissolveGroup(groupId)

    suspend fun applyManualOrder(
        bookOrders: Map<String, Int>,
        groupOrders: Map<String, Int>,
    ) = groupStore.applyManualOrder(bookOrders, groupOrders)

    companion object {
        const val BASE_RULES_VERSION = 4
        const val MAX_OPEN_HANDLES = 6
        private const val PROGRESS_FLUSH_DELAY_MS = 3_000L

        fun rulesVersionFor(mergeHardWraps: Boolean): Int =
            BASE_RULES_VERSION * 10 + (if (mergeHardWraps) 1 else 0)
    }
}

/** 将 `.slb` 缓存的各章内容以零转码 UTF-16 `Reader` 顺序吐出，彻底消除重分章时的 UTF-16→UTF-8→UTF-16 往返拷贝。 */
private class ChapterFileReader(private val cf: ChapterFile) : java.io.Reader() {
    private var nextChapter = 0
    private var curBuf: CharArray? = null
    private var curLen = 0
    private var curPos = 0
    private var emitNewline = false

    private fun ensureChunk(): Boolean {
        while (true) {
            if (curPos < curLen) return true
            if (emitNewline) return true
            if (nextChapter >= cf.chapterCount) return false
            val ch = nextChapter++
            val len = cf.chapterChars(ch)
            curBuf = cf.readChapterInto(ch, curBuf)
            curLen = len
            curPos = 0
            emitNewline = true
        }
    }

    override fun read(cbuf: CharArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!ensureChunk()) return -1
        var copied = 0
        while (copied < len) {
            if (curPos < curLen) {
                val take = minOf(len - copied, curLen - curPos)
                System.arraycopy(curBuf!!, curPos, cbuf, off + copied, take)
                curPos += take
                copied += take
            } else if (emitNewline) {
                cbuf[off + copied] = '\n'
                copied++
                emitNewline = false
            } else if (!ensureChunk()) {
                break
            }
        }
        return if (copied == 0) -1 else copied
    }

    override fun close() {
        curBuf = null
    }
}

internal fun locateGlobalOffset(cf: ChapterFile, globalOffset: Long): Pair<Int, Int> {
    if (cf.chapterCount <= 0) return 0 to 0
    val clamped = globalOffset.coerceIn(0L, cf.totalChars.coerceAtLeast(0L))
    var lo = 0
    var hi = cf.chapterCount - 1
    while (lo < hi) {
        val mid = (lo + hi + 1) ushr 1
        if (cf.chapterCharOffset(mid) <= clamped) lo = mid else hi = mid - 1
    }
    val chStart = cf.chapterCharOffset(lo)
    val chLen = cf.chapterChars(lo)
    return lo to (clamped - chStart).toInt().coerceIn(0, (chLen - 1).coerceAtLeast(0))
}

/** 等比缩放并保存本地图片为 JPEG，统一供自定义封面与背景纸图复用。 */
internal fun decodeAndSaveScaledJpeg(
    context: Context,
    uri: Uri,
    outFile: File,
    maxDimPx: Int,
    quality: Int,
) {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, bounds)
    } ?: error("无法读取所选图片")
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "图片格式不受支持" }

    var sample = 1
    while (bounds.outWidth / sample > maxDimPx * 2 || bounds.outHeight / sample > maxDimPx * 2) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val decoded = context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, opts)
    } ?: error("无法解码图片")

    val maxSide = maxOf(decoded.width, decoded.height)
    val finalBmp = if (maxSide > maxDimPx) {
        val scale = maxDimPx.toFloat() / maxSide.toFloat()
        val w = (decoded.width * scale).toInt().coerceAtLeast(1)
        val h = (decoded.height * scale).toInt().coerceAtLeast(1)
        Bitmap.createScaledBitmap(decoded, w, h, true).also {
            if (it !== decoded) decoded.recycle()
        }
    } else decoded

    try {
        val tmp = File(outFile.parentFile, "${outFile.name}.tmp")
        FileOutputStream(tmp).use { fos ->
            finalBmp.compress(Bitmap.CompressFormat.JPEG, quality, fos)
            fos.flush()
        }
        if (!tmp.renameTo(outFile)) {
            tmp.copyTo(outFile, overwrite = true)
            tmp.delete()
        }
    } finally {
        finalBmp.recycle()
    }
}
