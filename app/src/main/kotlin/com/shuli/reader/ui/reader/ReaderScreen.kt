package com.shuli.reader.ui.reader

import android.os.Process
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shuli.reader.data.ReadingSessionTracker
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.KeyEvent
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.withFrameNanos
import com.shuli.reader.MainActivity
import com.shuli.reader.data.AutoScrollSpeed
import com.shuli.reader.data.TapZoneAction
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.iconkit.tabler.outline.X
import com.shuli.reader.data.TocRuleStore
import com.shuli.reader.ui.pages.BookTocRuleSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.shuli.reader.data.BookRepository
import com.shuli.reader.data.BookmarkStore
import com.shuli.reader.data.CleanupRuleStore
import com.shuli.reader.data.CustomFontManager
import com.shuli.reader.data.HeaderFooterMode
import com.shuli.reader.data.LocalBook
import com.shuli.reader.data.PageMode
import com.shuli.reader.data.ProgressDisplayMode
import com.shuli.reader.data.ReaderBackground
import com.shuli.reader.data.ReaderPresetStore
import com.shuli.reader.data.ReaderSettings
import com.shuli.reader.data.ReadingPreferences
import com.shuli.reader.data.ReadingStatsStore
import com.shuli.reader.data.SlotContent
import com.shuli.reader.data.TapZoneMode
import com.shuli.reader.data.ThemeMode
import com.shuli.reader.ui.KeepScreenOnEffect
import com.shuli.reader.ui.ReaderBrightnessEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import reader.layout.AndroidFontMetrics
import reader.layout.BookPageCounts
import reader.layout.ChapterFile
import reader.layout.ChapterText
import reader.layout.Layouters
import reader.layout.PageMetrics
import reader.layout.ParagraphLayouter
import reader.layout.ProgressMath
import reader.layout.SourceRange
import reader.layout.fastCountPages
import reader.layout.readerPaint
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class PageCountRequest(
    val hash: Int,
    val metrics: PageMetrics,
    val spec: TypographySpec,
    val bodySizePx: Float,
    val contentWidthPx: Float,
)

/**
 * 阅读正文页：
 * - 调色板、导航器、顶栏与日期/电量格式器已拆分至 `ReaderChrome.kt`；
 * - 仅在活动页眉/页脚槽位包含时间/日期/电量时轮询 30s 刷新；
 * - `pageCountJob` 在进入 `withContext(Dispatchers.IO)` 前立即还原线程优先级，避免污染共享线程池。
 */
@Composable
fun ReaderScreen(
    book: LocalBook,
    repository: BookRepository,
    preferences: ReadingPreferences,
    fontManager: CustomFontManager,
    presetStore: ReaderPresetStore,
    bookmarkStore: BookmarkStore,
    cleanupRuleStore: CleanupRuleStore,
    tocRuleStore: TocRuleStore,
    statsStore: ReadingStatsStore,
    initialChapter: Int,
    initialCharOffset: Int,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val overrideVersion by preferences.bookOverrideVersion.collectAsState()
    val globalSettings by preferences.settings.collectAsState()
    val allRevisions by repository.revisions.collectAsState()
    val allBookmarks by bookmarkStore.bookmarks.collectAsState()
    val cleanupRules by cleanupRuleStore.rules.collectAsState()
    val bookBookmarks = remember(allBookmarks, book.id) {
        allBookmarks.filter { it.bookId == book.id }.sortedWith(compareBy({ it.chapterIndex }, { it.charOffset }))
    }
    val bookRevisions = remember(allRevisions, book.id) {
        allRevisions.filter { it.bookId == book.id }
    }
    val hasBookOverride = remember(book.id, overrideVersion) { preferences.hasBookOverride(book.id) }
    var isBookScoped by remember(book.id) { mutableStateOf(hasBookOverride) }
    val userPresets by presetStore.userPresets.collectAsState()
    val allPresets = remember(userPresets) { presetStore.builtinPresets + userPresets }
    val isSystemDark = isSystemInDarkTheme()
    val rawSettings = remember(book.id, globalSettings, overrideVersion, isBookScoped) {
        if (isBookScoped) preferences.effectiveSettings(book.id) else globalSettings
    }
    val settings = remember(rawSettings, isSystemDark, allPresets) {
        if (isBookScoped) rawSettings
        else ReaderPresetStore.resolveForSystemDark(rawSettings, isSystemDark, allPresets)
    }

    var chapterFile by remember(book.id) { mutableStateOf<ChapterFile?>(null) }
    var openFailed by remember(book.id) { mutableStateOf(false) }
    var readyChapterCount by remember(book.id) { mutableIntStateOf(0) }
    var totalChars by remember(book.id) { mutableStateOf(book.totalChars) }
    var chapterFileComplete by remember(book.id) { mutableStateOf(false) }
    var reloadToken by remember(book.id) { mutableIntStateOf(0) }

    var showMenu by remember { mutableStateOf(false) }
    var showToc by rememberSaveable { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showQuickEdit by remember { mutableStateOf(false) }
    var showFullEditor by remember { mutableStateOf(false) }
    var showCleanupSheet by remember { mutableStateOf(false) }
    var cleanupPreviewText by remember { mutableStateOf<String?>(null) }
    var showTocRuleSheet by remember { mutableStateOf(false) }
    var tocInitialTab by remember { mutableIntStateOf(0) }
    var tocInitialSearch by remember { mutableStateOf("") }
    var activeSelection by remember { mutableStateOf<ReaderTextSelection?>(null) }
    var quickEditReplaceAll by remember { mutableStateOf(false) }
    var quickEditFindText by remember { mutableStateOf("") }
    var toastMsg by remember { mutableStateOf<String?>(null) }
    var isAutoReading by remember(book.id) { mutableStateOf(false) }
    var autoReadPaused by remember(book.id) { mutableStateOf(false) }
    var autoPageProgress by remember(book.id) { mutableFloatStateOf(0f) }
    var showBrightnessHud by remember { mutableStateOf(false) }
    var brightnessHudValue by remember { mutableFloatStateOf(0.5f) }
    var isAppPaused by remember { mutableStateOf(false) }
    val clipboard = remember(context) { context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }

    val sessionTracker = remember(book.id) { ReadingSessionTracker() }
    val readingLedger = remember(book.id) { ReadingSessionLedger() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val navigator = remember { ReaderNavigator() }
    val ttsControllerRef = remember(book.id) { arrayOfNulls<ReaderTtsController>(1) }
    val ttsController = remember(book.id) {
        ReaderTtsController(
            context = context,
            onSentenceReached = { ch, off ->
                readingLedger.onJumpStarted()
                navigator.jumpToChapterOffset(ch, off)
            },
            onChapterFinished = { nextCh ->
                scope.launch {
                    val cf = chapterFile ?: return@launch
                    if (nextCh in 0 until cf.chapterCount) {
                        val chars = withContext(Dispatchers.IO) { cf.readChapter(nextCh) }
                        ttsControllerRef[0]?.start(nextCh, chars, 0, cf.chapterCount)
                    }
                }
            },
        ).also { ttsControllerRef[0] = it }
    }
    val ttsState by ttsController.state.collectAsState()

    var editParaIndex by remember { mutableIntStateOf(0) }
    var editParaText by remember { mutableStateOf("") }
    var editParaCursor by remember { mutableIntStateOf(0) }
    var editChapterFullText by remember { mutableStateOf("") }
    var editChapterCursor by remember { mutableIntStateOf(0) }

    var pageCountReq by remember(book.id) { mutableStateOf<PageCountRequest?>(null) }
    var bookPageCounts by remember(book.id) { mutableStateOf<BookPageCounts?>(null) }
    var estimatedBookPages by remember(book.id) { mutableIntStateOf(0) }
    var pageCountJob by remember(book.id) { mutableStateOf<Job?>(null) }

    val palette = readerPalette(settings.background, settings.customBackgroundArgb)
    val focusRequester = remember { FocusRequester() }

    val progressChapter = remember(book.id) { mutableIntStateOf(initialChapter.coerceAtLeast(0)) }
    val progressCharOffset = remember(book.id) { mutableIntStateOf(initialCharOffset.coerceAtLeast(0)) }
    val progressCharEnd = remember(book.id) { mutableIntStateOf(initialCharOffset.coerceAtLeast(0)) }
    val progressRatio = remember(book.id) { mutableFloatStateOf(book.progress.coerceIn(0f, 1f)) }
    val progressReady = remember(book.id) { mutableStateOf(false) }
    val currentChapterPageIndex = remember(book.id) { mutableIntStateOf(0) }
    val currentChapterPageCount = remember(book.id) { mutableIntStateOf(1) }
    val progressSession = remember(book.id) {
        ReaderProgressSession(initialSequence = book.lastReadSeq)
    }
    val relayoutFocusSession = remember(book.id) { RelayoutFocusSession() }
    var relayoutFocus by remember(book.id) { mutableStateOf<RelayoutAnchor?>(null) }
    var relayoutNonce by remember(book.id) { mutableIntStateOf(0) }

    LaunchedEffect(relayoutNonce) {
        if (relayoutNonce > 0) {
            delay(900)
            if (relayoutFocusSession.active) {
                relayoutFocusSession.finish()
                relayoutFocus = null
            }
        }
    }

    fun flushVisibleProgress() {
        val snapshot = progressSession.snapshotForBackground() ?: return
        repository.saveProgressInBackground(
            book.id,
            snapshot.anchor.chapterIndex,
            snapshot.anchor.charOffset,
            snapshot.anchor.ratio,
            snapshot.sequence,
        )
    }

    LaunchedEffect(progressChapter.intValue, currentChapterPageIndex.intValue) {
        activeSelection = null
    }

    DisposableEffect(book.id, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    isAppPaused = true
                    sessionTracker.onPause()
                    flushVisibleProgress()
                }
                Lifecycle.Event.ON_RESUME -> {
                    isAppPaused = false
                    sessionTracker.onResume()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            preferences.flush()
            ttsController.release()
            val elapsedSec = sessionTracker.drainActiveSeconds()
            val charsRead = readingLedger.takeUnreportedChars()
            if (elapsedSec >= 3L) {
                statsStore.recordSession(elapsedSec, charsRead)
            }
        }
    }

    LaunchedEffect(progressChapter.intValue, progressCharOffset.intValue, showMenu, showToc, showSettings) {
        sessionTracker.onActivity()
    }

    val needsClockPolling = settings.headerFooterMode != HeaderFooterMode.Hidden &&
        listOf(
            settings.headerLeft, settings.headerCenter, settings.headerRight,
            settings.footerLeft, settings.footerCenter, settings.footerRight,
        ).any { it == SlotContent.Time || it == SlotContent.Date || it == SlotContent.Battery }

    var hfMeta by remember(book.title) {
        mutableStateOf(
            HeaderFooterMeta(
                bookTitle = book.title,
                timeText = currentTimeStr(),
                dateText = currentDateStr(),
                batteryText = currentBatteryStr(context),
                showMenu = false,
            ),
        )
    }
    LaunchedEffect(book.title, needsClockPolling) {
        if (!needsClockPolling) return@LaunchedEffect
        while (true) {
            hfMeta = hfMeta.copy(
                timeText = currentTimeStr(),
                dateText = currentDateStr(),
                batteryText = currentBatteryStr(context),
            )
            delay(30_000)
        }
    }
    LaunchedEffect(toastMsg) {
        if (toastMsg != null) {
            delay(2_200)
            toastMsg = null
        }
    }

    LaunchedEffect(book.id) {
        val cf = repository.openBook(book)
        if (cf == null) {
            openFailed = true
            return@LaunchedEffect
        }
        chapterFile = cf
        readyChapterCount = cf.chapterCount
        totalChars = cf.totalChars
        chapterFileComplete = cf.isComplete
    }

    DisposableEffect(chapterFile) {
        val cf = chapterFile ?: return@DisposableEffect onDispose {}
        val listener: (Int) -> Unit = { count ->
            readyChapterCount = count
            totalChars = cf.totalChars
            chapterFileComplete = cf.isComplete
        }
        cf.onProgress = listener
        readyChapterCount = cf.chapterCount
        totalChars = cf.totalChars
        chapterFileComplete = cf.isComplete
        onDispose { if (cf.onProgress === listener) cf.onProgress = null }
    }

    val needBookPages = settings.progressDisplayMode == ProgressDisplayMode.BookPagesAndPercent ||
        settings.headerLeft == SlotContent.BookPage ||
        settings.headerCenter == SlotContent.BookPage ||
        settings.headerRight == SlotContent.BookPage ||
        settings.footerLeft == SlotContent.BookPage ||
        settings.footerCenter == SlotContent.BookPage ||
        settings.footerRight == SlotContent.BookPage

    /**
     * 单章正文变更后的增量页数刷新：
     * 只重排/计数被编辑的这一章，复制页数数组并更新前缀和，再写回缓存；
     * 不再清空 `bookPageCounts` 触发 6000+ 章全书重算。
     */
    suspend fun refreshSingleChapterPageCount(chapterIndex: Int, updated: ChapterFile) {
        pageCountJob?.cancel()
        val req = pageCountReq ?: return
        val counts = bookPageCounts ?: return
        if (counts.paginationHash != req.hash || counts.chapterCount != updated.chapterCount) return
        if (chapterIndex !in 0 until updated.chapterCount) return
        val newPages = withContext(Dispatchers.Default) {
            val bodyPaint = readerPaint(req.bodySizePx, req.spec.baseTypeface(fontManager))
            val titleSizePx = req.bodySizePx * (req.spec.titleFontSizeSp / req.spec.fontSizeSp)
            val titlePaint = readerPaint(titleSizePx, req.spec.titleTypeface(fontManager))
            val layouters = Layouters(
                body = ParagraphLayouter(
                    req.spec.bodyLayoutConfig(req.bodySizePx, req.contentWidthPx),
                    AndroidFontMetrics(bodyPaint),
                ),
                title = ParagraphLayouter(
                    req.spec.titleLayoutConfig(titleSizePx, req.contentWidthPx),
                    AndroidFontMetrics(titlePaint),
                ),
            )
            val chars = updated.readChapter(chapterIndex)
            fastCountPages(chars, req.metrics, layouters, updated.hasHeading(chapterIndex))
                .coerceAtLeast(1)
        }
        val latest = bookPageCounts ?: return
        if (latest.paginationHash != req.hash || latest.chapterCount != updated.chapterCount) return
        val nextCounts = latest.toIntArray().also { it[chapterIndex] = newPages }
        val updatedCounts = BookPageCounts(req.hash, nextCounts)
        bookPageCounts = updatedCounts
        estimatedBookPages = updatedCounts.totalPages
        withContext(Dispatchers.IO) {
            runCatching { updatedCounts.saveTo(repository.pageCacheFile(book.id)) }
        }
    }

    LaunchedEffect(chapterFile, pageCountReq, needBookPages, reloadToken) {
        pageCountJob?.cancel()
        val cf = chapterFile ?: return@LaunchedEffect
        val req = pageCountReq ?: return@LaunchedEffect
        if (!needBookPages || !cf.isComplete) return@LaunchedEffect

        val cacheFile = repository.pageCacheFile(book.id)
        val cached = withContext(Dispatchers.IO) {
            BookPageCounts.loadFrom(cacheFile, req.hash, cf.chapterCount)
        }
        if (cached != null) {
            bookPageCounts = cached
            estimatedBookPages = cached.totalPages
            return@LaunchedEffect
        }

        pageCountJob = launch(Dispatchers.Default) {
            delay(500)
            val counts: IntArray
            val prevPriority = Process.getThreadPriority(Process.myTid())
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                val bodyPaint = readerPaint(req.bodySizePx, req.spec.baseTypeface(fontManager))
                val titleSizePx = req.bodySizePx * (req.spec.titleFontSizeSp / req.spec.fontSizeSp)
                val titlePaint = readerPaint(titleSizePx, req.spec.titleTypeface(fontManager))
                val layouters = Layouters(
                    body = ParagraphLayouter(req.spec.bodyLayoutConfig(req.bodySizePx, req.contentWidthPx), AndroidFontMetrics(bodyPaint)),
                    title = ParagraphLayouter(req.spec.titleLayoutConfig(titleSizePx, req.contentWidthPx), AndroidFontMetrics(titlePaint)),
                )

                estimatedBookPages = BookPageCounts.estimateBySampling(cf, req.metrics, layouters)
                ensureActive()

                counts = IntArray(cf.chapterCount)
                var readBuf: CharArray? = null
                for (i in 0 until cf.chapterCount) {
                    ensureActive()
                    val len = cf.chapterChars(i)
                    val buf = cf.readChapterInto(i, readBuf)
                    readBuf = buf
                    val hasHeading = cf.hasHeading(i)
                    counts[i] = fastCountPages(buf, req.metrics, layouters, hasHeading, len).coerceAtLeast(1)
                }
            } finally {
                // 在挂起切换到 IO 线程前立即还原线程优先级，防止污染共享 Dispatchers.Default 线程池
                Process.setThreadPriority(prevPriority)
            }
            val result = BookPageCounts(req.hash, counts)
            withContext(Dispatchers.IO) { result.saveTo(cacheFile) }
            bookPageCounts = result
            estimatedBookPages = result.totalPages
        }
    }

    KeepScreenOnEffect(settings.keepScreenOn)
    ReaderBrightnessEffect(settings.brightness)

    LaunchedEffect(book.id, chapterFile) {
        if (chapterFile == null) return@LaunchedEffect
        snapshotFlow {
            progressReady.value to ReadingAnchor(
                chapterIndex = progressChapter.intValue,
                charOffset = progressCharOffset.intValue,
                ratio = progressRatio.floatValue,
                endOffset = progressCharEnd.intValue,
            )
        }.collectLatest { (ready, anchor) ->
            if (!ready) return@collectLatest
            val cf = chapterFile ?: return@collectLatest
            if (anchor.chapterIndex in 0 until cf.chapterCount) {
                val chapterLength = runCatching { cf.chapterChars(anchor.chapterIndex) }.getOrNull() ?: 0
                val startLocal = anchor.charOffset.coerceIn(0, chapterLength)
                val endLocal = anchor.endOffset.coerceIn(startLocal, chapterLength)
                if (endLocal > startLocal) {
                    val base = cf.chapterCharOffset(anchor.chapterIndex)
                    readingLedger.onVisibleRange(
                        SourceRange(base + startLocal, base + endLocal),
                    )
                }
            }
            val snapshot = progressSession.onVisible(anchor) ?: return@collectLatest
            delay(600)
            val latest = progressSession.pendingSnapshot ?: return@collectLatest
            repository.updateProgress(
                book.id,
                latest.anchor.chapterIndex,
                latest.anchor.charOffset,
                latest.anchor.ratio,
                latest.sequence,
            )
            progressSession.onSaved(latest)
        }
    }

    DisposableEffect(book.id) {
        onDispose {
            pageCountJob?.cancel()
            repository.flushPendingSync(book.id)
            flushVisibleProgress()
        }
    }

    BackHandler {
        when {
            showFullEditor -> showFullEditor = false
            showQuickEdit -> showQuickEdit = false
            showSettings -> showSettings = false
            showToc -> showToc = false
            showMenu -> showMenu = false
            else -> onBack()
        }
    }

    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    val applySettingsChange: (ReaderSettings) -> Unit = { next ->
        val layoutChanged = next.pageMode != settings.pageMode ||
            next.toTypographySpec() != settings.toTypographySpec()
        if (layoutChanged && next != settings) {
            val anchor = relayoutFocusSession.currentFocus
                ?: RelayoutAnchor(progressChapter.intValue, progressCharOffset.intValue)
            relayoutFocusSession.begin(anchor)
            relayoutFocus = relayoutFocusSession.currentFocus
            relayoutNonce += 1
        }
        if (isBookScoped) {
            preferences.updateForBook(book.id) { next }
        } else {
            preferences.update { next }
        }
    }

    val autoReadEffectivelyActive = isAutoReading &&
        !autoReadPaused &&
        !isAppPaused &&
        !showMenu &&
        !showToc &&
        !showSettings &&
        !showQuickEdit &&
        !showFullEditor &&
        !showCleanupSheet &&
        !showTocRuleSheet &&
        activeSelection == null &&
        !ttsState.active

    // 翻页模式定时自动翻页 + 顶部细进度条
    LaunchedEffect(
        autoReadEffectivelyActive,
        settings.pageMode,
        settings.autoPageIntervalSec,
        progressChapter.intValue,
        currentChapterPageIndex.intValue,
    ) {
        if (!autoReadEffectivelyActive || settings.pageMode == PageMode.ScrollVertical) {
            autoPageProgress = 0f
            return@LaunchedEffect
        }
        val durationMs = settings.autoPageIntervalSec.coerceIn(5, 60) * 1000f
        var elapsedMs = 0f
        var lastFrameNs = 0L
        autoPageProgress = 0f
        while (elapsedMs < durationMs) {
            val frameNs = withFrameNanos { it }
            if (lastFrameNs == 0L) {
                lastFrameNs = frameNs
                continue
            }
            elapsedMs += ((frameNs - lastFrameNs).coerceIn(0L, 100_000_000L)) / 1_000_000f
            lastFrameNs = frameNs
            autoPageProgress = (elapsedMs / durationMs).coerceIn(0f, 1f)
        }
        autoPageProgress = 0f
        val atEndOfBook = progressChapter.intValue >= (readyChapterCount - 1) &&
            currentChapterPageIndex.intValue >= (currentChapterPageCount.intValue - 1)
        if (atEndOfBook && chapterFile?.isComplete == true) {
            isAutoReading = false
            toastMsg = "已读至全书末尾"
        } else {
            navigator.forward()
        }
    }

    LaunchedEffect(showBrightnessHud, brightnessHudValue) {
        if (showBrightnessHud) {
            delay(900)
            showBrightnessHud = false
        }
    }

    // Activity 级音量键翻页拦截（避免弹窗/目录关闭后丢焦点失效，并彻底屏蔽系统音量条）
    val latestVolumeKeys by rememberUpdatedState(settings.volumeKeys)
    val latestVolumeInvert by rememberUpdatedState(settings.volumeKeysInvert)
    val latestModalOpen by rememberUpdatedState(
        showMenu || showToc || showSettings || showQuickEdit || showFullEditor || showCleanupSheet || showTocRuleSheet,
    )
    DisposableEffect(context) {
        val activity = context as? MainActivity
        val handler: (Int) -> Boolean = { keyCode ->
            if (!latestVolumeKeys || latestModalOpen) {
                false
            } else {
                val goForward = if (latestVolumeInvert) {
                    keyCode == KeyEvent.KEYCODE_VOLUME_UP
                } else {
                    keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                }
                if (goForward) navigator.forward() else navigator.backward()
                true
            }
        }
        activity?.volumeKeyInterceptor = handler
        onDispose {
            if (activity?.volumeKeyInterceptor === handler) {
                activity.volumeKeyInterceptor = null
            }
        }
    }

    if (showFullEditor) {
        val cf = chapterFile
        val chIdx = progressChapter.intValue
        val chTitle = if (cf != null && chIdx in 0 until cf.chapterCount) {
            runCatching { cf.title(chIdx) }.getOrDefault("第 ${chIdx + 1} 章")
        } else "正文"
        val chHasHeading = if (cf != null && chIdx in 0 until cf.chapterCount) {
            runCatching { cf.hasHeading(chIdx) }.getOrDefault(false)
        } else false
        val hasSnap = remember(book.id, chIdx, bookRevisions.size) {
            repository.hasOriginalSnapshot(book.id, chIdx)
        }
        FullChapterEditorScreen(
            chapterIndex = chIdx,
            chapterTitle = chTitle,
            hasHeading = chHasHeading,
            initialText = editChapterFullText,
            initialCursorOffset = editChapterCursor,
            palette = palette,
            fontSizeSp = settings.fontSizeSp,
            chapterFile = cf,
            chapterCount = readyChapterCount,
            bookRevisions = bookRevisions,
            hasOriginalSnapshot = hasSnap,
            hasLinkedSource = book.linkedSourceUri != null,
            syncToSource = book.syncToSource,
            onSave = { newText, cursorOff, syncNow ->
                scope.launch {
                    repository.editChapter(book.id, chIdx, newText, source = "chapter").onSuccess { updated ->
                        refreshSingleChapterPageCount(chIdx, updated)
                        chapterFile = updated
                        totalChars = updated.totalChars
                        progressCharOffset.intValue = cursorOff.coerceIn(0, newText.length)
                        reloadToken += 1
                        showFullEditor = false
                        if (syncNow) {
                            repository.syncToLinkedSource(book)
                                .onSuccess { msg -> toastMsg = "已保存并同步：$msg" }
                                .onFailure { err -> toastMsg = "已保存在书里（同步失败：${err.message}）" }
                        } else {
                            toastMsg = "已保存并记录修订历史"
                        }
                    }.onFailure { err ->
                        toastMsg = err.message ?: "保存失败"
                    }
                }
            },
            onRevertOriginal = {
                scope.launch {
                    repository.revertChapterToOriginal(book.id, chIdx).onSuccess { updated ->
                        refreshSingleChapterPageCount(chIdx, updated)
                        chapterFile = updated
                        totalChars = updated.totalChars
                        reloadToken += 1
                        showFullEditor = false
                        toastMsg = "已还原本章原文"
                    }.onFailure { err ->
                        toastMsg = err.message ?: "还原失败"
                    }
                }
            },
            onSelectChapter = { targetIdx ->
                val handle = chapterFile ?: return@FullChapterEditorScreen
                scope.launch(Dispatchers.IO) {
                    if (targetIdx in 0 until handle.chapterCount) {
                        val full = String(handle.readChapter(targetIdx))
                        withContext(Dispatchers.Main) {
                            progressChapter.intValue = targetIdx
                            progressCharOffset.intValue = 0
                            navigator.jumpToChapter(targetIdx)
                            editChapterFullText = full
                            editChapterCursor = 0
                        }
                    }
                }
            },
            onCancel = { showFullEditor = false },
        )
        return
    }

    val loadedFile = chapterFile

    val jumpHistory = remember(book.id) { ReaderJumpHistory() }
    val jumpPreviewSession = remember(book.id) { JumpPreviewSession(jumpHistory) }
    var seekPreview by remember(book.id) { mutableStateOf<ReaderJumpPreview?>(null) }
    var jumpHistoryCount by remember(book.id) { mutableIntStateOf(0) }

    fun jumpChapterTitle(cf: ChapterFile, chapter: Int): String =
        runCatching { cf.title(chapter) }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: "第 ${chapter + 1} 章"

    fun jumpContextSnippet(cf: ChapterFile, chapter: Int, offset: Int): String {
        val from = (offset - 24).coerceAtLeast(0)
        return runCatching { String(cf.readWindow(chapter, from, 96)) }.getOrNull()
            ?.replace('\n', ' ')
            ?.replace('\u3000', ' ')
            ?.trim()
            .orEmpty()
    }

    fun makeJumpTarget(cf: ChapterFile, chapter: Int, offset: Int): ReaderJumpTarget {
        val safeChapter = chapter.coerceIn(0, (cf.chapterCount - 1).coerceAtLeast(0))
        val length = runCatching { cf.chapterChars(safeChapter) }.getOrNull() ?: 0
        val safeOffset = offset.coerceIn(0, (length - 1).coerceAtLeast(0))
        return ReaderJumpTarget(
            chapterIndex = safeChapter,
            charOffset = safeOffset,
            globalOffset = cf.chapterCharOffset(safeChapter) + safeOffset,
            pageInChapter = null,
            chapterTitle = jumpChapterTitle(cf, safeChapter),
            context = jumpContextSnippet(cf, safeChapter, safeOffset),
        )
    }

    fun currentJumpTarget(cf: ChapterFile): ReaderJumpTarget {
        val chapter = progressChapter.intValue.coerceIn(0, (cf.chapterCount - 1).coerceAtLeast(0))
        val offset = progressCharOffset.intValue.coerceAtLeast(0)
        val length = runCatching { cf.chapterChars(chapter) }.getOrNull() ?: 0
        val safeOffset = offset.coerceIn(0, (length - 1).coerceAtLeast(0))
        return ReaderJumpTarget(
            chapterIndex = chapter,
            charOffset = safeOffset,
            globalOffset = cf.chapterCharOffset(chapter) + safeOffset,
            pageInChapter = currentChapterPageIndex.intValue,
            chapterTitle = jumpChapterTitle(cf, chapter),
            context = jumpContextSnippet(cf, chapter, safeOffset),
        )
    }

    /** Re-resolve a stored source offset against the current chapter structure. */
    fun resolveJumpTarget(cf: ChapterFile, old: ReaderJumpTarget): ReaderJumpTarget? {
        val offsets = LongArray(cf.chapterCount) { cf.chapterCharOffset(it) }
        val (chapter, local) = locateJumpOffset(offsets, old.globalOffset) ?: return null
        val length = runCatching { cf.chapterChars(chapter) }.getOrNull() ?: return null
        if (length <= 0) return null
        val safeOffset = local.coerceIn(0, length - 1)
        return ReaderJumpTarget(
            chapterIndex = chapter,
            charOffset = safeOffset,
            globalOffset = cf.chapterCharOffset(chapter) + safeOffset,
            pageInChapter = null,
            chapterTitle = jumpChapterTitle(cf, chapter),
            context = jumpContextSnippet(cf, chapter, safeOffset),
        )
    }

    fun recordJump(cf: ChapterFile, target: ReaderJumpTarget): Boolean {
        readingLedger.onJumpStarted()
        val changed = jumpHistory.record(
            from = currentJumpTarget(cf),
            to = target,
            mode = JumpRatioMode.CharacterRatio,
        )
        jumpHistoryCount = jumpHistory.size
        return changed
    }

    fun applyJumpTarget(target: ReaderJumpTarget) {
        readingLedger.onJumpStarted()
        val chapter = target.chapterIndex.coerceIn(0, (readyChapterCount - 1).coerceAtLeast(0))
        if (target.pageInChapter != null) {
            navigator.jumpToChapterPage(chapter, target.pageInChapter)
        } else {
            navigator.jumpToChapterOffset(chapter, target.charOffset)
        }
    }

    fun goBackJump() {
        val cf = loadedFile ?: return
        val target = jumpHistory.backTarget { old -> resolveJumpTarget(cf, old) }
        jumpHistoryCount = jumpHistory.size
        if (target != null) {
            showMenu = false
            applyJumpTarget(target)
        } else {
            toastMsg = "没有可返回的原位置"
        }
    }

    fun buildSeekResolver(cf: ChapterFile): Pair<JumpRatioMode, (Double) -> ReaderJumpTarget?> {
        val chapterCountAtStart = readyChapterCount.coerceIn(1, cf.chapterCount.coerceAtLeast(1))
        val offsetsAtStart = LongArray(chapterCountAtStart) { cf.chapterCharOffset(it) }
        val exact = bookPageCounts
        if (settings.progressDisplayMode == ProgressDisplayMode.BookPagesAndPercent &&
            exact != null && exact.totalPages > 0
        ) {
            // Snapshot page counts so chapters resolved during the drag cannot shift the target.
            val snapshot = BookPageCounts(
                exact.paginationHash,
                IntArray(exact.chapterCount) { exact.chapterPages(it) },
            )
            val totalPages = snapshot.totalPages
            val resolver: (Double) -> ReaderJumpTarget? = { ratio ->
                val page = jumpPageForRatio(ratio, totalPages)
                val (chapter, pageInChapter) = snapshot.locateGlobalPage(page)
                val safeChapter = chapter.coerceIn(0, chapterCountAtStart - 1)
                ReaderJumpTarget(
                    chapterIndex = safeChapter,
                    charOffset = 0,
                    globalOffset = offsetsAtStart[safeChapter],
                    pageInChapter = pageInChapter,
                    chapterTitle = jumpChapterTitle(cf, safeChapter),
                    context = "本章第 ${pageInChapter + 1} 页",
                )
            }
            return JumpRatioMode.ExactBookPages to resolver
        }
        val totalCharsAtStart = totalChars
        val resolver: (Double) -> ReaderJumpTarget? = { ratio ->
            val global = jumpGlobalOffsetForRatio(ratio, totalCharsAtStart)
            locateJumpOffset(offsetsAtStart, global)?.let { (chapter, local) ->
                val length = runCatching { cf.chapterChars(chapter) }.getOrNull() ?: 0
                val safeOffset = local.coerceIn(0, (length - 1).coerceAtLeast(0))
                ReaderJumpTarget(
                    chapterIndex = chapter,
                    charOffset = safeOffset,
                    globalOffset = global,
                    pageInChapter = null,
                    chapterTitle = jumpChapterTitle(cf, chapter),
                    context = jumpContextSnippet(cf, chapter, safeOffset),
                )
            }
        }
        return JumpRatioMode.CharacterRatio to resolver
    }

    Scaffold(containerColor = palette.background) { _ ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.background),
        ) {
            if (settings.pageMode == PageMode.ScrollVertical &&
                (settings.paperTexture != com.shuli.reader.data.PaperTexture.None || settings.warmthTintAlpha > 0.005f)
            ) {
                PaperBackgroundOverlay(
                    texture = settings.paperTexture,
                    imagePath = settings.paperImagePath,
                    dimAlpha = settings.paperImageDimAlpha,
                    warmthAlpha = settings.warmthTintAlpha,
                    isDark = palette.isDark,
                )
            }
            val latestShowMenu by rememberUpdatedState(showMenu)
            val latestShowToc by rememberUpdatedState(showToc)
            val latestShowSettings by rememberUpdatedState(showSettings)
            val latestSelection by rememberUpdatedState(activeSelection)
            val latestTapToPage by rememberUpdatedState(settings.tapToPage)
            val latestTapZoneMode by rememberUpdatedState(settings.tapZoneMode)
            val latestCustomTapZones by rememberUpdatedState(settings.customTapZones)
            BackHandler(enabled = activeSelection != null && !showMenu && !showToc && !showSettings && !showQuickEdit) {
                activeSelection = null
            }
            val contentModifier = Modifier
                .fillMaxSize()
                .focusRequester(focusRequester)
                .focusable()
                .onPreviewKeyEvent { event ->
                    if (!settings.volumeKeys || event.type != KeyEventType.KeyDown) false
                    else when (event.key) {
                        Key.VolumeDown -> {
                            if (settings.volumeKeysInvert) navigator.backward() else navigator.forward()
                            true
                        }
                        Key.VolumeUp -> {
                            if (settings.volumeKeysInvert) navigator.forward() else navigator.backward()
                            true
                        }
                        else -> false
                    }
                }
                .pointerInput(settings.pageMode) {
                    detectTapGestures { offset ->
                        if (latestSelection != null) {
                            activeSelection = null
                            return@detectTapGestures
                        }
                        if (latestShowMenu && !latestShowToc && !latestShowSettings) {
                            showMenu = false
                            return@detectTapGestures
                        }
                        val xf = if (size.width > 0) (offset.x / size.width).coerceIn(0f, 1f) else 0.5f
                        val yf = if (size.height > 0) (offset.y / size.height).coerceIn(0f, 1f) else 0.5f
                        if (!latestTapToPage) {
                            showMenu = !latestShowMenu
                            return@detectTapGestures
                        }
                        navigator.nextTurnTouchY = yf.coerceIn(0.08f, 0.92f)
                        when (ReaderSettings.resolveTapZoneAction(latestTapZoneMode, latestCustomTapZones, xf, yf)) {
                            TapZoneAction.Prev -> navigator.backward()
                            TapZoneAction.Next -> navigator.forward()
                            TapZoneAction.Menu -> showMenu = !latestShowMenu
                            TapZoneAction.None -> Unit
                        }
                    }
                }

            val bodyPadding = PaddingValues(top = 0.dp, bottom = 0.dp)
            when {
                openFailed -> MessageState(bodyPadding, palette, "无法打开书籍缓存，请删除后重新导入。")
                loadedFile == null || readyChapterCount == 0 -> MessageState(bodyPadding, palette, "正在打开…")
                showToc -> Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(palette.background)
                        .statusBarsPadding()
                        .padding(top = if (settings.immersive) 78.dp else 64.dp),
                ) {
                    ChapterList(
                        chapterFile = loadedFile,
                        chapterCount = readyChapterCount,
                        currentChapter = progressChapter.intValue,
                        bookRevisions = bookRevisions,
                        bookmarks = bookBookmarks,
                        palette = palette,
                        initialTab = tocInitialTab,
                        initialSearchQuery = tocInitialSearch,
                        onSelect = { index ->
                            val target = index.coerceIn(0, (readyChapterCount - 1).coerceAtLeast(0))
                            loadedFile?.let { cf -> recordJump(cf, makeJumpTarget(cf, target, 0)) }
                            progressChapter.intValue = target
                            progressCharOffset.intValue = 0
                            progressRatio.floatValue = ProgressMath.bookRatio(
                                target, 0, 0, loadedFile.chapterCharOffset(target), totalChars, false,
                            )
                            progressReady.value = true
                            showToc = false
                            showMenu = false
                        },
                        onSelectOffset = { chIdx, off ->
                            val target = chIdx.coerceIn(0, (readyChapterCount - 1).coerceAtLeast(0))
                            loadedFile?.let { cf -> recordJump(cf, makeJumpTarget(cf, target, off.coerceAtLeast(0))) }
                            progressChapter.intValue = target
                            progressCharOffset.intValue = off.coerceAtLeast(0)
                            progressReady.value = true
                            showToc = false
                            showMenu = false
                        },
                        onDeleteBookmark = { bmId -> bookmarkStore.delete(bmId) },
                        onOpenTocRules = { showTocRuleSheet = true },
                        onRenameChapters = { titleMap ->
                            scope.launch {
                                repository.renameChapters(book.id, titleMap).onSuccess { updated ->
                                    chapterFile = updated
                                    totalChars = updated.totalChars
                                    readyChapterCount = updated.chapterCount
                                    bookPageCounts = null
                                    reloadToken += 1
                                    toastMsg = "已更新 ${titleMap.size} 章标题"
                                }.onFailure { err ->
                                    toastMsg = err.message ?: "更新标题失败"
                                }
                            }
                        },
                    )
                }

                settings.pageMode == PageMode.ScrollVertical -> VerticalReader(
                    book = book,
                    chapterFile = loadedFile,
                    readyChapterCount = readyChapterCount,
                    totalChars = totalChars,
                    reloadToken = reloadToken,
                    settings = settings,
                    fontManager = fontManager,
                    palette = palette,
                    initialChapter = progressChapter.intValue,
                    initialCharOffset = progressCharOffset.intValue,
                    progressChapter = progressChapter,
                    progressCharOffset = progressCharOffset,
                    progressCharEnd = progressCharEnd,
                    progressRatio = progressRatio,
                    progressReady = progressReady,
                    navigator = navigator,
                    focusAnchor = relayoutFocus,
                    autoReadActive = autoReadEffectivelyActive,
                    onAutoReadEndOfBook = {
                        isAutoReading = false
                        toastMsg = "已读至全书末尾"
                        readingLedger.onEndOfBookAttempt()
                        if (!book.isFinished) {
                            scope.launch { repository.setFinished(book.id, true) }
                        }
                    },
                    modifier = contentModifier
                        .statusBarsPadding()
                        .navigationBarsPadding(),
                )

                else -> PagedReader(
                    book = book,
                    chapterFile = loadedFile,
                    readyChapterCount = readyChapterCount,
                    totalChars = totalChars,
                    reloadToken = reloadToken,
                    settings = settings,
                    fontManager = fontManager,
                    palette = palette,
                    hfMeta = hfMeta.copy(showMenu = showMenu),
                    bookPageCounts = bookPageCounts,
                    estimatedBookPages = estimatedBookPages,
                    initialChapter = progressChapter.intValue,
                    initialCharOffset = progressCharOffset.intValue,
                    contentPadding = PaddingValues(0.dp),
                    progressChapter = progressChapter,
                    progressCharOffset = progressCharOffset,
                    progressCharEnd = progressCharEnd,
                    progressRatio = progressRatio,
                    progressReady = progressReady,
                    currentChapterPageIndex = currentChapterPageIndex,
                    currentChapterPageCount = currentChapterPageCount,
                    navigator = navigator,
                    onBookFinished = {
                        readingLedger.onEndOfBookAttempt()
                        if (!book.isFinished) {
                            scope.launch { repository.setFinished(book.id, true) }
                        }
                    },
                    chapterComplete = chapterFileComplete,
                    focusAnchor = relayoutFocus,
                    appPaused = isAppPaused,
                    onPaginationSpecChanged = { hash, metrics, spec, bodySizePx, contentWidthPx ->
                        pageCountReq = PageCountRequest(hash, metrics, spec, bodySizePx, contentWidthPx)
                    },
                    onChapterPageCountResolved = { chIdx, actualPages ->
                        val existing = bookPageCounts
                        if (existing != null && existing.updateChapter(chIdx, actualPages)) {
                            scope.launch(Dispatchers.IO) {
                                existing.saveTo(repository.pageCacheFile(book.id))
                            }
                        }
                    },
                    onLongPressChar = { chIdx, charOff ->
                        activeSelection = ReaderTextSelection(chIdx, charOff, charOff + 1)
                        showMenu = false
                    },
                    activeSelection = activeSelection,
                    onSelectionChange = { nextSel ->
                        activeSelection = nextSel
                        if (nextSel != null) showMenu = false
                    },
                    onSelectionReplace = { sel ->
                        val cf = loadedFile
                        activeSelection = null
                        scope.launch(Dispatchers.IO) {
                            if (sel.chapterIndex in 0 until cf.chapterCount) {
                                val chars = cf.readChapter(sel.chapterIndex)
                                val pos = ChapterText.locate(sel.chapterIndex, chars, sel.start)
                                val starts = ChapterText.paragraphStarts(chars)
                                val s = starts.getOrElse(pos.paragraph) { 0 }
                                val e = if (pos.paragraph + 1 < starts.size) starts[pos.paragraph + 1] - 1 else chars.size
                                val paraText = String(chars, s, (e - s).coerceAtLeast(0))
                                val cursor = (sel.start - s).coerceIn(0, paraText.length)
                                withContext(Dispatchers.Main) {
                                    progressChapter.intValue = sel.chapterIndex
                                    editParaIndex = pos.paragraph
                                    editParaText = paraText
                                    editParaCursor = cursor
                                    quickEditReplaceAll = false
                                    quickEditFindText = ""
                                    showMenu = false
                                    showQuickEdit = true
                                }
                            }
                        }
                    },
                    onSelectionDelete = { sel ->
                        val cf = loadedFile
                        activeSelection = null
                        scope.launch {
                            val chars = withContext(Dispatchers.IO) { cf.readChapter(sel.chapterIndex) }
                            val s = sel.start.coerceIn(0, chars.size)
                            val e = sel.end.coerceIn(s, chars.size)
                            if (e <= s) return@launch
                            val updatedText = buildString(chars.size - (e - s)) {
                                append(chars, 0, s)
                                append(chars, e, chars.size - e)
                            }
                            repository.editChapter(book.id, sel.chapterIndex, updatedText, source = "quick")
                                .onSuccess { updated ->
                                    refreshSingleChapterPageCount(sel.chapterIndex, updated)
                                    chapterFile = updated
                                    totalChars = updated.totalChars
                                    reloadToken += 1
                                    toastMsg = "已删除 ${e - s} 字并记录 Diff"
                                }
                                .onFailure { err ->
                                    toastMsg = err.message ?: "删除失败"
                                }
                        }
                    },
                    onSelectionFindSame = { sel ->
                        val cf = loadedFile
                        activeSelection = null
                        scope.launch(Dispatchers.IO) {
                            if (sel.chapterIndex in 0 until cf.chapterCount) {
                                val chars = cf.readChapter(sel.chapterIndex)
                                val s = sel.start.coerceIn(0, chars.size)
                                val e = sel.end.coerceIn(s, chars.size)
                                val word = if (e > s) String(chars, s, e - s).trim() else ""
                                withContext(Dispatchers.Main) {
                                    tocInitialTab = 2
                                    tocInitialSearch = word
                                    showToc = true
                                }
                            }
                        }
                    },
                    onSelectionCopy = { sel ->
                        val cf = loadedFile
                        activeSelection = null
                        scope.launch(Dispatchers.IO) {
                            if (sel.chapterIndex in 0 until cf.chapterCount) {
                                val chars = cf.readChapter(sel.chapterIndex)
                                val s = sel.start.coerceIn(0, chars.size)
                                val e = sel.end.coerceIn(s, chars.size)
                                val word = if (e > s) String(chars, s, e - s) else ""
                                withContext(Dispatchers.Main) {
                                    if (word.isNotEmpty()) {
                                        clipboard.setPrimaryClip(ClipData.newPlainText("shuli", word))
                                        toastMsg = "已复制「${if (word.length > 10) word.take(10) + "…" else word}」"
                                    }
                                }
                            }
                        }
                    },
                    modifier = contentModifier,
                )
            }

            val chromeBarColor = if (palette.isDark) {
                lerp(palette.background, Color.White, 0.045f)
            } else {
                lerp(palette.background, Color.White, 0.45f)
            }
            val barDividerColor = palette.line
            val barChipTint = palette.control

            val chIdxNow = progressChapter.intValue
            val offNow = progressCharOffset.intValue
            val topSubtitle = if (showToc) {
                "共 $readyChapterCount 章"
            } else {
                val chTitle = if (loadedFile != null && chIdxNow in 0 until readyChapterCount) {
                    runCatching { loadedFile.title(chIdxNow) }.getOrDefault("")
                } else ""
                if (chTitle.isNotEmpty()) chTitle else "第 ${chIdxNow + 1}/$readyChapterCount 章"
            }
            val isMarked = remember(bookBookmarks, chIdxNow, offNow) {
                bookmarkStore.isBookmarked(book.id, chIdxNow, offNow, offNow + 40)
            }

            ReaderTopBar(
                visible = showMenu || showToc,
                showToc = showToc,
                immersive = settings.immersive,
                bookTitle = book.title,
                subtitle = topSubtitle,
                hasLoadedFile = loadedFile != null,
                isBookmarked = isMarked,
                palette = palette,
                chromeBarColor = chromeBarColor,
                barDividerColor = barDividerColor,
                onBackClick = { if (showToc) showToc = false else onBack() },
                onToggleBookmark = {
                    val cf = loadedFile ?: return@ReaderTopBar
                    scope.launch(Dispatchers.IO) {
                        if (chIdxNow in 0 until cf.chapterCount) {
                            val chars = cf.readChapter(chIdxNow)
                            val s = offNow.coerceIn(0, (chars.size - 1).coerceAtLeast(0))
                            val e = (s + 48).coerceAtMost(chars.size)
                            val snippet = if (e > s) String(chars, s, e - s) else ""
                            val chTitle = runCatching { cf.title(chIdxNow) }.getOrDefault("第 ${chIdxNow + 1} 章")
                            val added = bookmarkStore.toggle(book.id, chIdxNow, offNow, offNow + 40, chTitle, snippet)
                            withContext(Dispatchers.Main) {
                                toastMsg = if (added) "已添加书签" else "已移除书签"
                            }
                        }
                    }
                },
                onOpenFullEditor = {
                    val cf = loadedFile ?: return@ReaderTopBar
                    scope.launch(Dispatchers.IO) {
                        if (chIdxNow in 0 until cf.chapterCount) {
                            val full = String(cf.readChapter(chIdxNow))
                            withContext(Dispatchers.Main) {
                                editChapterFullText = full
                                editChapterCursor = progressCharOffset.intValue
                                showMenu = false
                                showFullEditor = true
                            }
                        }
                    }
                },
                onToggleToc = {
                    tocInitialTab = 0
                    tocInitialSearch = ""
                    showToc = !showToc
                },
                onOpenSettings = { showSettings = true },
            )

            AnimatedVisibility(
                visible = showMenu && !showToc && loadedFile != null,
                enter = fadeIn(tween(180)) + slideInVertically { it },
                exit = fadeOut(tween(150)) + slideOutVertically { it },
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                ReaderOverlayBottomBar(
                    palette = palette,
                    chromeBarColor = chromeBarColor,
                    barDividerColor = barDividerColor,
                    barChipTint = barChipTint,
                    settings = settings,
                    chapterIndex = progressChapter.intValue,
                    chapterCount = readyChapterCount,
                    chapterPageIndex = currentChapterPageIndex.intValue,
                    chapterPageCount = currentChapterPageCount.intValue,
                    bookPageCounts = bookPageCounts,
                    estimatedBookPages = estimatedBookPages,
                    progressRatio = progressRatio.floatValue,
                    seekPreview = seekPreview,
                    canJumpBack = jumpHistoryCount > 0,
                    onJumpBack = { goBackJump() },
                    onSeekStart = { ratio ->
                        val cf = loadedFile ?: return@ReaderOverlayBottomBar
                        val (mode, resolver) = buildSeekResolver(cf)
                        jumpPreviewSession.begin(mode, currentJumpTarget(cf), resolver)
                        seekPreview = jumpPreviewSession.update(ratio.toDouble())
                    },
                    onSeekPreview = { ratio ->
                        seekPreview = jumpPreviewSession.update(ratio.toDouble())
                    },
                    onSeekCancel = {
                        jumpPreviewSession.cancel()
                        seekPreview = null
                    },
                    onSeekRatio = { ratio ->
                        val preview = jumpPreviewSession.commit(ratio.toDouble())
                        seekPreview = null
                        if (preview != null) {
                            jumpHistoryCount = jumpHistory.size
                            applyJumpTarget(preview.target)
                        }
                    },
                    onPrevChapter = {
                        val targetIdx = (progressChapter.intValue - 1).coerceAtLeast(0)
                        loadedFile?.let { cf -> recordJump(cf, makeJumpTarget(cf, targetIdx, 0)) }
                        navigator.jumpToChapter(targetIdx)
                    },
                    onNextChapter = {
                        val targetIdx = (progressChapter.intValue + 1)
                            .coerceAtMost((readyChapterCount - 1).coerceAtLeast(0))
                        loadedFile?.let { cf -> recordJump(cf, makeJumpTarget(cf, targetIdx, 0)) }
                        navigator.jumpToChapter(targetIdx)
                    },
                    onOpenToc = { showToc = true },
                    onToggleNight = {
                        val next = if (palette.isDark) {
                            settings.copy(
                                themeMode = ThemeMode.Light,
                                background = if (settings.background.isDark) {
                                    ReaderBackground.Default
                                } else {
                                    settings.background
                                },
                                customBackgroundArgb = null,
                            )
                        } else {
                            settings.copy(
                                themeMode = ThemeMode.Dark,
                                background = ReaderBackground.Night,
                                customBackgroundArgb = null,
                            )
                        }
                        applySettingsChange(next)
                    },
                    onFullEdit = {
                        val cf = loadedFile ?: return@ReaderOverlayBottomBar
                        scope.launch(Dispatchers.IO) {
                            val chIdx = progressChapter.intValue
                            if (chIdx in 0 until cf.chapterCount) {
                                val full = String(cf.readChapter(chIdx))
                                withContext(Dispatchers.Main) {
                                    editChapterFullText = full
                                    editChapterCursor = progressCharOffset.intValue
                                    showMenu = false
                                    showFullEditor = true
                                }
                            }
                        }
                    },
                    onQuickEdit = {
                        val cf = loadedFile ?: return@ReaderOverlayBottomBar
                        scope.launch(Dispatchers.IO) {
                            val chIdx = progressChapter.intValue
                            if (chIdx in 0 until cf.chapterCount) {
                                val chars = cf.readChapter(chIdx)
                                val pos = ChapterText.locate(chIdx, chars, progressCharOffset.intValue)
                                val starts = ChapterText.paragraphStarts(chars)
                                val s = starts.getOrElse(pos.paragraph) { 0 }
                                val e = if (pos.paragraph + 1 < starts.size) starts[pos.paragraph + 1] - 1 else chars.size
                                val paraText = String(chars, s, (e - s).coerceAtLeast(0))
                                withContext(Dispatchers.Main) {
                                    editParaIndex = pos.paragraph
                                    editParaText = paraText
                                    editParaCursor = 0
                                    quickEditReplaceAll = false
                                    quickEditFindText = ""
                                    showQuickEdit = true
                                }
                            }
                        }
                    },
                    onStartTts = {
                        val cf = loadedFile ?: return@ReaderOverlayBottomBar
                        showMenu = false
                        scope.launch(Dispatchers.IO) {
                            val chIdx = progressChapter.intValue
                            if (chIdx in 0 until cf.chapterCount) {
                                val chars = cf.readChapter(chIdx)
                                withContext(Dispatchers.Main) {
                                    ttsController.start(chIdx, chars, progressCharOffset.intValue, cf.chapterCount)
                                }
                            }
                        }
                    },
                    onOpenCleanup = {
                        val cf = loadedFile ?: return@ReaderOverlayBottomBar
                        showMenu = false
                        scope.launch(Dispatchers.IO) {
                            val chIdx = progressChapter.intValue
                            val text = if (chIdx in 0 until cf.chapterCount) String(cf.readChapter(chIdx)) else null
                            withContext(Dispatchers.Main) {
                                cleanupPreviewText = text
                                showCleanupSheet = true
                            }
                        }
                    },
                    onOpenSettings = { showSettings = true },
                    onFontSizeStep = { delta ->
                        applySettingsChange(settings.copy(fontSizeSp = settings.fontSizeSp + delta))
                    },
                    autoReadRunning = isAutoReading,
                    onToggleAutoRead = {
                        if (isAutoReading) {
                            isAutoReading = false
                            autoReadPaused = false
                        } else {
                            if (settings.pageMode == PageMode.ScrollVertical && settings.autoScroll == AutoScrollSpeed.Off) {
                                applySettingsChange(settings.copy(autoScroll = AutoScrollSpeed.Normal))
                            }
                            autoReadPaused = false
                            isAutoReading = true
                            showMenu = false
                        }
                    },
                )
            }

            // 翻页模式自动阅读顶部细进度条
            if (isAutoReading && settings.pageMode != PageMode.ScrollVertical && !showMenu && !showToc && !showSettings) {
                AutoReadProgressHairline(
                    progress = autoPageProgress,
                    color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding(),
                )
            }

            // 左侧边缘上下滑动调节独立亮度（避开最外侧 10dp 系统返回手势区）
            if (settings.edgeBrightnessGesture &&
                loadedFile != null &&
                !showMenu &&
                !showToc &&
                !showSettings &&
                !showQuickEdit &&
                activeSelection == null
            ) {
                val latestBrightness by rememberUpdatedState(settings.brightness)
                val latestSettingsForBright by rememberUpdatedState(settings)
                val latestApplyForBright by rememberUpdatedState(applySettingsChange)
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 10.dp)
                        .width(42.dp)
                        .fillMaxHeight(0.68f)
                        .pointerInput(Unit) {
                            var localBright = 0.5f
                            detectVerticalDragGestures(
                                onDragStart = {
                                    localBright = if (latestBrightness >= 0f) latestBrightness.coerceIn(0.02f, 1f) else 0.5f
                                    brightnessHudValue = localBright
                                    showBrightnessHud = true
                                },
                                onVerticalDrag = { change, dragAmount ->
                                    change.consume()
                                    val trackPx = (size.height.coerceAtLeast(180)).toFloat()
                                    localBright = (localBright - dragAmount / trackPx).coerceIn(0.02f, 1f)
                                    brightnessHudValue = localBright
                                    showBrightnessHud = true
                                    latestApplyForBright(latestSettingsForBright.copy(brightness = localBright))
                                },
                            )
                        },
                )
            }

            AnimatedVisibility(
                visible = showBrightnessHud,
                enter = fadeIn(tween(120)),
                exit = fadeOut(tween(180)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 56.dp),
            ) {
                BrightnessHudPill(
                    brightness = brightnessHudValue,
                    isDark = palette.isDark,
                )
            }

            AnimatedVisibility(
                visible = isAutoReading && !ttsState.active && !showMenu && !showToc && !showSettings,
                enter = fadeIn(tween(150)) + slideInVertically { it },
                exit = fadeOut(tween(120)) + slideOutVertically { it },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding(),
            ) {
                val isScroll = settings.pageMode == PageMode.ScrollVertical
                AutoReadMiniBar(
                    isPaused = autoReadPaused,
                    paceLabel = if (isScroll) {
                        val sp = if (settings.autoScroll == AutoScrollSpeed.Off) AutoScrollSpeed.Normal else settings.autoScroll
                        "${sp.label}速"
                    } else {
                        "${settings.autoPageIntervalSec} 秒"
                    },
                    palette = palette,
                    onTogglePause = { autoReadPaused = !autoReadPaused },
                    onSlower = {
                        if (isScroll) {
                            val opts = listOf(AutoScrollSpeed.Slow, AutoScrollSpeed.Normal, AutoScrollSpeed.Fast)
                            val cur = opts.indexOf(settings.autoScroll).coerceAtLeast(0)
                            applySettingsChange(settings.copy(autoScroll = opts[(cur - 1).coerceAtLeast(0)]))
                        } else {
                            applySettingsChange(settings.copy(autoPageIntervalSec = (settings.autoPageIntervalSec + 2).coerceAtMost(60)))
                        }
                    },
                    onFaster = {
                        if (isScroll) {
                            val opts = listOf(AutoScrollSpeed.Slow, AutoScrollSpeed.Normal, AutoScrollSpeed.Fast)
                            val cur = opts.indexOf(settings.autoScroll).coerceAtLeast(0)
                            applySettingsChange(settings.copy(autoScroll = opts[(cur + 1).coerceAtMost(opts.lastIndex)]))
                        } else {
                            applySettingsChange(settings.copy(autoPageIntervalSec = (settings.autoPageIntervalSec - 2).coerceAtLeast(5)))
                        }
                    },
                    onStop = {
                        isAutoReading = false
                        autoReadPaused = false
                    },
                )
            }

            AnimatedVisibility(
                visible = toastMsg != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 120.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xDD1F1F1F))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = toastMsg.orEmpty(),
                        style = MiuixTheme.textStyles.footnote1,
                        color = Color.White,
                    )
                }
            }

            val slotSamples = remember(
                hfMeta,
                chIdxNow,
                readyChapterCount,
                loadedFile,
                currentChapterPageIndex.intValue,
                currentChapterPageCount.intValue,
                progressRatio.floatValue,
                estimatedBookPages,
            ) {
                val chTitle = if (loadedFile != null && chIdxNow in 0 until readyChapterCount) {
                    runCatching { loadedFile.title(chIdxNow) }.getOrDefault("第 ${chIdxNow + 1} 章")
                } else "第 ${chIdxNow + 1} 章"
                val cp = currentChapterPageIndex.intValue + 1
                val ct = currentChapterPageCount.intValue.coerceAtLeast(1)
                val chPct = ((cp.toFloat() / ct) * 100f).toInt().coerceIn(0, 100)
                val bookPct = String.format(java.util.Locale.ROOT, "%.1f%%", (progressRatio.floatValue * 100f).coerceIn(0f, 100f))
                mapOf(
                    com.shuli.reader.data.SlotContent.ChapterTitle to chTitle,
                    com.shuli.reader.data.SlotContent.BookTitle to hfMeta.bookTitle,
                    com.shuli.reader.data.SlotContent.Time to hfMeta.timeText,
                    com.shuli.reader.data.SlotContent.Battery to hfMeta.batteryText,
                    com.shuli.reader.data.SlotContent.Date to hfMeta.dateText,
                    com.shuli.reader.data.SlotContent.ChapterPage to "$cp / $ct",
                    com.shuli.reader.data.SlotContent.ChapterPercent to "$chPct%",
                    com.shuli.reader.data.SlotContent.BookPage to "约 ${if (estimatedBookPages > 0) estimatedBookPages else ct} 页",
                    com.shuli.reader.data.SlotContent.BookPercent to bookPct,
                )
            }

            ReaderSettingsSheet(
                show = showSettings,
                settings = settings,
                fontManager = fontManager,
                presetStore = presetStore,
                palette = palette,
                slotSamples = slotSamples,
                onDeleteCustomFont = { customId ->
                    preferences.clearDeletedFont(CustomFontManager.customFontId(customId))
                    fontManager.deleteFont(customId)
                },
                isBookScoped = isBookScoped,
                hasBookOverride = hasBookOverride,
                onScopeChange = { scoped -> isBookScoped = scoped },
                onResetBookOverride = {
                    preferences.clearBookOverride(book.id)
                    isBookScoped = false
                },
                onChange = applySettingsChange,
                onDismissRequest = { showSettings = false },
            )

            CleanupRulesSheet(
                show = showCleanupSheet,
                ruleStore = cleanupRuleStore,
                rules = cleanupRules,
                previewChapterText = cleanupPreviewText,
                onApplyRules = { rules ->
                    showCleanupSheet = false
                    scope.launch {
                        repository.applyCleanupRules(book.id, rules).onSuccess { (updated, hits) ->
                            chapterFile = updated
                            totalChars = updated.totalChars
                            if (hits > 0) {
                                bookPageCounts = null
                                reloadToken += 1
                            }
                            toastMsg = if (hits > 0) "已净化 $hits 处（可在 Diff 记录回滚）" else "未命中任何需要净化的内容"
                        }.onFailure { err ->
                            toastMsg = err.message ?: "净化失败"
                        }
                    }
                },
                onDismissRequest = { showCleanupSheet = false },
            )

            AnimatedVisibility(
                visible = ttsState.active && !showMenu && !showToc && !showSettings,
                enter = fadeIn(tween(150)) + slideInVertically { it },
                exit = fadeOut(tween(120)) + slideOutVertically { it },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding(),
            ) {
                TtsMiniBar(
                    state = ttsState,
                    palette = palette,
                    onPrev = { ttsController.prevSentence() },
                    onTogglePlay = { ttsController.togglePlayPause() },
                    onNext = { ttsController.nextSentence() },
                    onCycleRate = {
                        val rates = listOf(0.8f, 1.0f, 1.2f, 1.5f, 1.8f)
                        val cur = rates.indexOfFirst { kotlin.math.abs(it - ttsState.speechRate) < 0.05f }
                        ttsController.setSpeechRate(rates[(cur + 1) % rates.size])
                    },
                    onCycleSleep = {
                        val opts = listOf(0, 15, 30, 60)
                        val cur = opts.indexOf(ttsState.sleepMinutesRemaining).coerceAtLeast(0)
                        ttsController.setSleepMinutes(opts[(cur + 1) % opts.size])
                    },
                    onStop = { ttsController.stop() },
                )
            }

            if (showTocRuleSheet) {
                BookTocRuleSheet(
                    book = book,
                    repository = repository,
                    tocRuleStore = tocRuleStore,
                    onApplied = { updated ->
                        showTocRuleSheet = false
                        scope.launch {
                            val reopened = withContext(Dispatchers.IO) { repository.openBook(updated) }
                            if (reopened != null) {
                                chapterFile = reopened
                                readyChapterCount = reopened.chapterCount
                                totalChars = reopened.totalChars
                                bookPageCounts = null
                                reloadToken += 1
                                toastMsg = "已重分章为 ${updated.chapterCount} 章"
                            }
                        }
                    },
                    onDismissRequest = { showTocRuleSheet = false },
                )
            }

            QuickParagraphEditSheet(
                show = showQuickEdit,
                initialParagraph = editParaText,
                initialCursorOffset = editParaCursor,
                palette = palette,
                hasLinkedSource = book.linkedSourceUri != null,
                syncToSource = book.syncToSource,
                initialReplaceAllMode = quickEditReplaceAll,
                initialFindText = quickEditFindText,
                onSaveParagraph = { updatedPara, syncNow ->
                    val cf = loadedFile ?: return@QuickParagraphEditSheet
                    scope.launch {
                        val chIdx = progressChapter.intValue
                        val chars = withContext(Dispatchers.IO) { cf.readChapter(chIdx) }
                        val starts = ChapterText.paragraphStarts(chars)
                        val s = starts.getOrElse(editParaIndex) { 0 }
                        val e = if (editParaIndex + 1 < starts.size) starts[editParaIndex + 1] - 1 else chars.size
                        val newChapter = buildString {
                            append(chars, 0, s)
                            append(updatedPara)
                            append(chars, e, chars.size - e)
                        }
                        repository.editChapter(book.id, chIdx, newChapter, source = "quick").onSuccess { updated ->
                            refreshSingleChapterPageCount(chIdx, updated)
                            chapterFile = updated
                            totalChars = updated.totalChars
                            reloadToken += 1
                            showQuickEdit = false
                            if (syncNow) {
                                repository.syncToLinkedSource(book)
                                    .onSuccess { msg -> toastMsg = "已保存并同步：$msg" }
                                    .onFailure { err -> toastMsg = "已保存在书里（同步失败：${err.message}）" }
                            } else {
                                toastMsg = "已保存并记录 Diff"
                            }
                        }.onFailure { err ->
                            toastMsg = err.message ?: "保存失败"
                        }
                    }
                },
                onReplaceAll = { target, replacement ->
                    scope.launch {
                        repository.replaceAllInBook(book.id, target, replacement).onSuccess { (updated, hits) ->
                            chapterFile = updated
                            totalChars = updated.totalChars
                            if (hits > 0) {
                                bookPageCounts = null
                                reloadToken += 1
                            }
                            showQuickEdit = false
                            toastMsg = if (hits > 0) "全书已替换 $hits 处" else "未找到「$target」"
                        }.onFailure { err ->
                            toastMsg = err.message ?: "替换失败"
                        }
                    }
                },
                onDismissRequest = { showQuickEdit = false },
            )
        }
    }
}
