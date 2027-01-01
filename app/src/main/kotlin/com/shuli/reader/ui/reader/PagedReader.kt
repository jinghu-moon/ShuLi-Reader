package com.shuli.reader.ui.reader

import android.os.Build
import android.os.Trace
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shuli.reader.data.ChineseConversion
import com.shuli.reader.data.CustomFontManager
import com.shuli.reader.data.HeaderFooterMode
import com.shuli.reader.data.LocalBook
import com.shuli.reader.data.PageMode
import com.shuli.reader.data.PageTurnSpeed
import com.shuli.reader.data.PunctStyle
import com.shuli.reader.data.ReaderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import reader.layout.AndroidFontMetrics
import reader.layout.BookPageCounts
import reader.layout.ChapterFile
import reader.layout.ChapterLayout
import reader.layout.ChineseConverter
import reader.layout.Layouters
import reader.layout.Page
import reader.layout.PageMetrics
import reader.layout.ParagraphLayouter
import reader.layout.ProgressMath
import reader.layout.TextLineRenderer
import reader.layout.hitTestGlyphRange
import reader.layout.readerPaint
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs

private data class LayouterCacheKey(
    val spec: TypographySpec,
    val contentWidthPx: Float,
    val bodySizePx: Float,
)

private fun Page.devicePreview(limit: Int = 64): String {
    val out = StringBuilder()
    outer@ for (pageLine in lines) {
        for (cp in pageLine.line.codePoints) {
            if (out.length >= limit) break@outer
            out.appendCodePoint(cp)
        }
        if (out.length < limit) out.append(' ')
    }
    return out.toString().trim()
}

/**
 * 整屏分页阅读（转场渲染已拆分至 `PagedTurnTransitions.kt`）：
 * - `Layouters` 缓存键排除 `reloadToken`，编辑章节后不重复做字体探针；
 * - 手势协程内通过 `rememberUpdatedState` 读取翻页速度、甩动阈值与上边距。
 */
@Composable
internal fun PagedReader(
    book: LocalBook,
    chapterFile: ChapterFile,
    readyChapterCount: Int,
    totalChars: Long,
    reloadToken: Int,
    settings: ReaderSettings,
    fontManager: CustomFontManager,
    palette: ReaderPalette,
    hfMeta: HeaderFooterMeta,
    bookPageCounts: BookPageCounts?,
    estimatedBookPages: Int,
    initialChapter: Int,
    initialCharOffset: Int,
    contentPadding: PaddingValues,
    progressChapter: MutableIntState,
    progressCharOffset: MutableIntState,
    progressCharEnd: MutableIntState,
    progressRatio: MutableFloatState,
    progressReady: MutableState<Boolean>,
    currentChapterPageIndex: MutableIntState,
    currentChapterPageCount: MutableIntState,
    navigator: ReaderNavigator,
    onPaginationSpecChanged: (hash: Int, metrics: PageMetrics, spec: TypographySpec, bodySizePx: Float, contentWidthPx: Float) -> Unit,
    onChapterPageCountResolved: (chapterIndex: Int, actualPages: Int) -> Unit,
    onLongPressChar: ((chapterIndex: Int, charOffset: Int) -> Unit)? = null,
    activeSelection: ReaderTextSelection? = null,
    onSelectionChange: (ReaderTextSelection?) -> Unit = {},
    onSelectionReplace: (ReaderTextSelection) -> Unit = {},
    onSelectionDelete: (ReaderTextSelection) -> Unit = {},
    onSelectionFindSame: (ReaderTextSelection) -> Unit = {},
    onSelectionCopy: (ReaderTextSelection) -> Unit = {},
    onBookFinished: () -> Unit = {},
    chapterComplete: Boolean = false,
    focusAnchor: RelayoutAnchor? = null,
    appPaused: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val spec = remember(settings) { settings.toTypographySpec() }
    val isVertical = settings.pageMode == PageMode.SlideVertical
    val lineRenderer = remember { TextLineRenderer() }
    val curlHolder = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) PaperCurlSupport.ShaderHolder() else null
    }
    var chapterBannerText by remember { mutableStateOf<String?>(null) }
    var chapterBannerSeq by remember { mutableIntStateOf(0) }
    var eInkFlashAlpha by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(chapterBannerSeq) {
        if (chapterBannerSeq == 0) return@LaunchedEffect
        delay(1200)
        chapterBannerText = null
    }

    var chapterIndex by remember(book.id) { mutableIntStateOf(initialChapter.coerceAtLeast(0)) }
    var anchorOffset by remember(book.id) { mutableIntStateOf(initialCharOffset.coerceAtLeast(0)) }
    var pendingPageInChapter by remember(book.id) { mutableIntStateOf(-1) }
    val navigationGate = remember(book.id) { ReaderNavigationGate() }
    var navigationRequestId by remember(book.id) { mutableLongStateOf(0L) }
    val turnSession = remember(book.id) { PageTurnSession() }
    val turnSnapshots = remember(book.id) { mutableMapOf<Long, TurnSnapshot>() }

    var currentSlot by remember(book.id) { mutableStateOf<PageSlot?>(null) }
    var prevSlot by remember(book.id) { mutableStateOf<PageSlot?>(null) }
    var nextSlot by remember(book.id) { mutableStateOf<PageSlot?>(null) }
    // 倒数第 2 页开始预读/预排下一章首页，但不提前换 nextSlot，避免跳过本章最后一页。
    var prefetchedNextSlot by remember(book.id) { mutableStateOf<PageSlot?>(null) }
    var atBookEnd by remember(book.id) { mutableStateOf(false) }

    val fraction = remember { Animatable(0f) }
    val dragFraction = remember { mutableFloatStateOf(0f) }
    val curlTouchY = remember { mutableFloatStateOf(0.72f) }
    val isDragging = remember { mutableStateOf(false) }
    val currentFrac: () -> Float = { if (isDragging.value) dragFraction.floatValue else fraction.value }
    var animJob by remember { mutableStateOf<Job?>(null) }
    // 按 LayouterCacheKey（不含 reloadToken）复用字体探针结果，编辑章节后不再重复探针
    val cachedLayouters = remember { arrayOfNulls<Pair<LayouterCacheKey, Layouters>>(1) }

    val drawBodyPaint = remember(spec.fontSizeSp, spec.bodyFontId, spec.bodyFontWeight, density.density, density.fontScale) {
        readerPaint(with(density) { spec.fontSizeSp.sp.toPx() }, spec.baseTypeface(fontManager))
    }
    val drawTitlePaint = remember(spec.titleFontSizeSp, spec.titleFontId, spec.titleFontWeight, density.density, density.fontScale) {
        readerPaint(with(density) { spec.titleFontSizeSp.sp.toPx() }, spec.titleTypeface(fontManager))
    }
    val drawHeaderPaint = remember(settings.headerFontSizeSp, settings.headerFontId, settings.headerFontWeight, settings.headerLetterSpacingEm, density.density, density.fontScale) {
        readerPaint(with(density) { settings.headerFontSizeSp.sp.toPx() }, fontManager.resolveTypeface(settings.headerFontId, settings.headerFontWeight)).also {
            it.letterSpacing = settings.headerLetterSpacingEm
        }
    }
    val drawFooterPaint = remember(settings.footerFontSizeSp, settings.footerFontId, settings.footerFontWeight, settings.footerLetterSpacingEm, density.density, density.fontScale) {
        readerPaint(with(density) { settings.footerFontSizeSp.sp.toPx() }, fontManager.resolveTypeface(settings.footerFontId, settings.footerFontWeight)).also {
            it.letterSpacing = settings.footerLetterSpacingEm
        }
    }
    val bodyTextColor = settings.customTextColorArgb ?: palette.content.toArgb()
    val titleTextColor = settings.titleTextColorArgb ?: palette.content.toArgb()
    val headerBaseColor = settings.headerTextColorArgb ?: palette.content.toArgb()
    val footerBaseColor = settings.footerTextColorArgb ?: palette.content.toArgb()
    val headerTextColor = Color(headerBaseColor).copy(alpha = settings.headerAlpha).toArgb()
    val footerTextColor = Color(footerBaseColor).copy(alpha = settings.footerAlpha).toArgb()
    val headerDividerColor = Color(headerBaseColor).copy(alpha = 0.14f).toArgb()
    val footerDividerColor = Color(footerBaseColor).copy(alpha = 0.14f).toArgb()

    suspend fun loadChapter(targetChapter: Int, key: LayoutKey): ActiveChapter? = withContext(Dispatchers.IO) {
        ReaderNavigationTestHooks.beforeChapterLoad?.invoke(targetChapter)
        val ready = if (chapterFile.chapterCount > targetChapter) true else chapterFile.awaitChapter(targetChapter, 15_000)
        if (!ready) return@withContext null

        // A06 trace markers: fixed labels only, never a book title or body text.
        Trace.beginSection("ShuliReader.Reader.ChapterRead")
        val rawChars = try {
            chapterFile.readChapter(targetChapter)
        } finally {
            Trace.endSection()
        }
        val chars = when (key.spec.chineseConversion) {
            ChineseConversion.Off -> rawChars
            ChineseConversion.ToSimplified -> ChineseConverter.convertChars(rawChars, toSimplified = true)
            ChineseConversion.ToTraditional -> ChineseConverter.convertChars(rawChars, toSimplified = false)
        }
        val hasHeading = chapterFile.hasHeading(targetChapter)
        val rawTitle = runCatching { chapterFile.title(targetChapter) }.getOrDefault("")
        val title = when (key.spec.chineseConversion) {
            ChineseConversion.Off -> rawTitle
            ChineseConversion.ToSimplified -> ChineseConverter.convert(rawTitle, toSimplified = true)
            ChineseConversion.ToTraditional -> ChineseConverter.convert(rawTitle, toSimplified = false)
        }
        val bodyLineHeightPx = key.bodySizePx * key.spec.lineHeight
        val paragraphGapPx = key.bodySizePx * key.spec.paragraphSpacing
        val titleSizePx = key.bodySizePx * (key.spec.titleFontSizeSp / key.spec.fontSizeSp)
        val titleLineHeightPx = titleSizePx * key.spec.titleLineHeight
        val titleSpacingAfterPx = titleSizePx * key.spec.titleSpacingAfterEm

        val metrics = PageMetrics(
            pageHeight = key.contentHeightPx,
            lineHeight = bodyLineHeightPx,
            paragraphSpacing = paragraphGapPx,
            titleLineHeight = titleLineHeightPx,
            titleSpacingAfter = titleSpacingAfterPx,
            widowOrphanControl = key.spec.widowOrphanControl,
        )
        val layouterKey = LayouterCacheKey(key.spec, key.contentWidthPx, key.bodySizePx)
        val layouters = cachedLayouters[0]?.takeIf { it.first == layouterKey }?.second ?: run {
            val bodyPaint = readerPaint(key.bodySizePx, key.spec.baseTypeface(fontManager))
            val titlePaint = readerPaint(titleSizePx, key.spec.titleTypeface(fontManager))
            val centeredPunct = key.spec.punctStyle == PunctStyle.TraditionalCenter
            val bodyMetrics = AndroidFontMetrics(bodyPaint, centeredPunct = centeredPunct)
            val titleMetrics = AndroidFontMetrics(titlePaint, centeredPunct = centeredPunct)
            Layouters(
                body = ParagraphLayouter(key.spec.bodyLayoutConfig(key.bodySizePx, key.contentWidthPx), bodyMetrics),
                title = ParagraphLayouter(key.spec.titleLayoutConfig(titleSizePx, key.contentWidthPx), titleMetrics),
            ).also { cachedLayouters[0] = layouterKey to it }
        }
        val layout = ChapterLayout(
            chapter = targetChapter,
            text = chars,
            metrics = metrics,
            layouters = layouters,
            hasTitle = hasHeading,
        )
        Trace.beginSection("ShuliReader.Reader.LayoutReady")
        Trace.endSection()
        ActiveChapter(
            chapterIndex = targetChapter,
            chapterTitle = title,
            layout = layout,
            key = key,
            bodyLineHeightPx = bodyLineHeightPx,
            titleLineHeightPx = titleLineHeightPx,
        )
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        val horizontalPadding = spec.horizontalPaddingDp.dp
        val headerReserve = spec.headerReserveDp.dp
        val footerReserve = spec.footerReserveDp.dp
        val bodyTopPad = spec.bodyPaddingTopDp.dp
        val bodyBottomPad = spec.bodyPaddingBottomDp.dp
        val contentWidthPx = with(density) { (maxWidth - horizontalPadding * 2).toPx() }
        val contentHeightPx = with(density) {
            (maxHeight - headerReserve - footerReserve - bodyTopPad - bodyBottomPad).toPx()
        }
        val bodySizePx = with(density) { spec.fontSizeSp.sp.toPx() }
        val flingThresholdPxPerSec = with(density) { 550.dp.toPx() }

        val layoutKey = remember(spec, contentWidthPx, contentHeightPx, bodySizePx, reloadToken) {
            LayoutKey(spec, contentWidthPx, contentHeightPx, bodySizePx, reloadToken)
        }
        val latestTurnSettings by rememberUpdatedState(settings)
        val latestTurnPalette by rememberUpdatedState(palette)
        val latestPageTurnSpeed by rememberUpdatedState(settings.pageTurnSpeed)

        fun pageTurnIdOf(slot: PageSlot?): PageTurnId? = slot?.let {
            PageTurnId(
                chapterIndex = it.chapter.chapterIndex,
                pageIndex = it.pageIndex,
                startOffset = it.page.startOffset,
                endOffset = it.page.endOffset,
            )
        }

        fun bindTurnSession() {
            turnSession.bind(pageTurnIdOf(currentSlot), pageTurnIdOf(prevSlot), pageTurnIdOf(nextSlot))
        }

        /** Absolute navigation/layout reload owns the viewport; relative turns are discarded. */
        fun abandonForAbsoluteJump() {
            val hadMovement = turnSession.activeToken != null || animJob?.isActive == true || fraction.value != 0f
            animJob?.cancel()
            animJob = null
            turnSnapshots.clear()
            turnSession.onAbsoluteJump()
            isDragging.value = false
            dragFraction.floatValue = 0f
            eInkFlashAlpha = 0f
            if (hadMovement) scope.launch { fraction.snapTo(0f) }
        }

        /** A new touch or backgrounding cancels mid-animation with zero page movement. */
        fun abandonForInterruption() {
            val hadActive = turnSession.activeToken != null || animJob?.isActive == true
            turnSnapshots.clear()
            turnSession.interruptForTouch()
            if (hadActive) {
                animJob?.cancel()
                animJob = null
                isDragging.value = false
                dragFraction.floatValue = 0f
                eInkFlashAlpha = 0f
                scope.launch { fraction.snapTo(0f) }
            }
        }

        /**
         * The only place a relative turn changes the committed page. The token must still be the
         * active one and the screen must still show the frozen "from" snapshot; anything late,
         * duplicated, cancelled or superseded by an absolute jump returns null from [PageTurnSession.finish].
         */
        suspend fun completeTurn(token: PageTurnToken) {
            val snapshot = turnSnapshots.remove(token.id) ?: return
            val oldCur = snapshot.current
            val target = when (token.direction) {
                PageTurnDirection.Next -> snapshot.next
                PageTurnDirection.Previous -> snapshot.previous
            }
            if (oldCur == null || target == null || currentSlot !== oldCur) {
                isDragging.value = false
                fraction.snapTo(0f)
                return
            }
            val commit = turnSession.finish(token) ?: return
            val crossedChapter = oldCur.chapter.chapterIndex != target.chapter.chapterIndex
            when (token.direction) {
                PageTurnDirection.Next -> {
                    prevSlot = oldCur
                    currentSlot = target
                    nextSlot = null
                }
                PageTurnDirection.Previous -> {
                    nextSlot = oldCur
                    currentSlot = target
                    prevSlot = null
                }
            }
            chapterIndex = target.chapter.chapterIndex
            anchorOffset = target.page.startOffset
            isDragging.value = false
            fraction.snapTo(0f)
            val turnSettings = latestTurnSettings
            if (crossedChapter) {
                prefetchedNextSlot = null
                val title = target.chapter.chapterTitle.ifBlank { "第 ${target.chapter.chapterIndex + 1} 章" }
                chapterBannerText = "进入 $title"
                chapterBannerSeq += 1
            }
            if (turnSettings.pageMode == PageMode.Instant && turnSettings.eInkFlash) {
                eInkFlashAlpha = if (latestTurnPalette.isDark) 0.18f else 0.16f
                delay(45)
                eInkFlashAlpha = 0f
            }
            check(commit.target == token.target)
        }

        fun launchAnimatedTurn(
            start: PageTurnStart.Started,
            isFling: Boolean,
            initialVelocityFractionPerSec: Float,
        ) {
            val token = start.token
            val goal = token.direction.step.toFloat()
            val startVal = currentFrac()
            turnSnapshots[token.id] = TurnSnapshot(currentSlot, prevSlot, nextSlot)
            isDragging.value = false
            animJob?.cancel()
            if (latestTurnSettings.pageMode == PageMode.Instant) {
                animJob = scope.launch { completeTurn(token) }
                return
            }
            val speedNow = latestPageTurnSpeed
            animJob = scope.launch {
                fraction.snapTo(startVal)
                val useSpringVelocity = isFling && abs(initialVelocityFractionPerSec) > 0.25f
                if (useSpringVelocity) {
                    val stiffness = when (speedNow) {
                        PageTurnSpeed.Fast -> 420f
                        PageTurnSpeed.Medium -> 290f
                        PageTurnSpeed.Slow -> 200f
                    }
                    fraction.animateTo(
                        targetValue = goal,
                        animationSpec = spring(dampingRatio = 0.96f, stiffness = stiffness),
                        initialVelocity = initialVelocityFractionPerSec,
                    )
                } else {
                    val easing = if (isFling || abs(startVal) > 0.02f) PageTurnDragEasing else PageTurnEasing
                    fraction.animateTo(
                        targetValue = goal,
                        animationSpec = tween(
                            durationMillis = settleDurationMs(
                                remainingFraction = abs(goal - startVal),
                                isFling = isFling,
                                speed = speedNow,
                            ),
                            easing = easing,
                        ),
                    )
                }
                completeTurn(token)
            }
        }

        fun resumePendingTurn() {
            when (val start = turnSession.resumePending()) {
                is PageTurnStart.Started ->
                    launchAnimatedTurn(start, isFling = false, initialVelocityFractionPerSec = 0f)
                else -> Unit
            }
        }

        fun requestTurn(direction: PageTurnDirection) {
            if (direction == PageTurnDirection.Next && atBookEnd) {
                onBookFinished()
            }
            bindTurnSession()
            when (val start = turnSession.request(direction)) {
                is PageTurnStart.Started ->
                    launchAnimatedTurn(start, isFling = false, initialVelocityFractionPerSec = 0f)
                else -> Unit
            }
        }

        val pageHash = remember(layoutKey) { layoutKey.paginationHash() }
        LaunchedEffect(pageHash, contentWidthPx, contentHeightPx, reloadToken) {
            if (contentWidthPx <= 0f || contentHeightPx <= 0f) return@LaunchedEffect
            val titleSizePx = bodySizePx * (spec.titleFontSizeSp / spec.fontSizeSp)
            val metrics = PageMetrics(
                pageHeight = contentHeightPx,
                lineHeight = bodySizePx * spec.lineHeight,
                paragraphSpacing = bodySizePx * spec.paragraphSpacing,
                titleLineHeight = titleSizePx * spec.titleLineHeight,
                titleSpacingAfter = titleSizePx * spec.titleSpacingAfterEm,
                widowOrphanControl = spec.widowOrphanControl,
            )
            onPaginationSpecChanged(pageHash, metrics, spec, bodySizePx, contentWidthPx)
        }

        LaunchedEffect(book.id, chapterIndex, layoutKey, navigationRequestId, focusAnchor) {
            val requestId = navigationRequestId
            if (contentWidthPx <= 0f || contentHeightPx <= 0f) return@LaunchedEffect
            val existing = currentSlot
            if (existing != null &&
                existing.chapter.chapterIndex == chapterIndex &&
                existing.chapter.key == layoutKey &&
                pendingPageInChapter < 0
            ) {
                return@LaunchedEffect
            }

            val maxKnown = (chapterFile.chapterCount - 1).coerceAtLeast(0)
            val safeChapter = if (chapterFile.isComplete) chapterIndex.coerceIn(0, maxKnown) else chapterIndex.coerceAtLeast(0)
            if (safeChapter != chapterIndex) {
                chapterIndex = safeChapter
                return@LaunchedEffect
            }

            // Only initial/absolute/layout loads reach this point: a relative turn already
            // committed keeps existing.chapter matching and returns above. Drop any old turn.
            abandonForAbsoluteJump()
            val effectiveAnchor = focusAnchor
                ?.takeIf { it.chapterIndex == safeChapter }
                ?.charOffset
                ?: anchorOffset
            val ch = loadChapter(safeChapter, layoutKey) ?: return@LaunchedEffect
            if (!navigationGate.isCurrent(requestId)) return@LaunchedEffect
            val targetPage = withContext(Dispatchers.Default) {
                when {
                    pendingPageInChapter >= 0 -> pendingPageInChapter.coerceIn(0, (ch.layout.pageCount - 1).coerceAtLeast(0))
                    effectiveAnchor == Int.MAX_VALUE -> (ch.layout.pageCount - 1).coerceAtLeast(0)
                    else -> ch.layout.pageOf(effectiveAnchor)
                }
            }
            pendingPageInChapter = -1
            val pageObj = withContext(Dispatchers.Default) { ch.layout.page(targetPage) } ?: return@LaunchedEffect
            if (!navigationGate.isCurrent(requestId)) return@LaunchedEffect
            if (anchorOffset == Int.MAX_VALUE) anchorOffset = pageObj.startOffset

            fraction.snapTo(0f)
            currentSlot = PageSlot(ch, targetPage, pageObj)
            prevSlot = null
            nextSlot = null
            atBookEnd = false

            launch(Dispatchers.Default) {
                ch.layout.complete()
                if (navigationGate.isCurrent(requestId) && currentSlot?.chapter === ch) {
                    onChapterPageCountResolved(ch.chapterIndex, ch.layout.pageCount)
                    currentChapterPageCount.intValue = ch.layout.pageCount
                }
            }
        }

        LaunchedEffect(currentSlot, layoutKey, readyChapterCount, totalChars, chapterComplete) {
            val requestId = navigationRequestId
            val cur = currentSlot ?: return@LaunchedEffect
            val ch = cur.chapter

            val (nxtInChapter, nxtAfterNext) = withContext(Dispatchers.Default) {
                val next = ch.layout.page(cur.pageIndex + 1)
                val afterNext = if (next != null) ch.layout.page(cur.pageIndex + 2) else null
                next to afterNext
            }
            if (!navigationGate.isCurrent(requestId)) return@LaunchedEffect
            val nearChapterEnd = shouldPrefetchNextChapter(
                hasNextPageInChapter = nxtInChapter != null,
                hasPageAfterNext = nxtAfterNext != null,
            )
            val isLastPageOfBook = ch.chapterIndex >= (readyChapterCount - 1) &&
                chapterComplete &&
                nxtInChapter == null
            atBookEnd = isLastPageOfBook

            progressChapter.intValue = ch.chapterIndex
            progressCharOffset.intValue = cur.page.startOffset
            progressCharEnd.intValue = cur.page.endOffset
            progressRatio.floatValue = ProgressMath.bookRatio(
                chapterIndex = ch.chapterIndex,
                pageIndex = cur.pageIndex,
                endOffset = cur.page.endOffset,
                chapterCharOffset = chapterFile.chapterCharOffset(ch.chapterIndex),
                totalChars = totalChars,
                isLastPageOfBook = isLastPageOfBook,
            )
            currentChapterPageIndex.intValue = cur.pageIndex
            currentChapterPageCount.intValue = if (ch.layout.isComplete) {
                ch.layout.pageCount
            } else {
                maxOf(ch.layout.computedPages, cur.pageIndex + 1)
            }
            progressReady.value = true

            if (nextSlot == null || nextSlot?.chapter?.key != layoutKey) {
                nextSlot = if (nxtInChapter != null) {
                    PageSlot(ch, cur.pageIndex + 1, nxtInChapter)
                } else if (ch.chapterIndex < readyChapterCount - 1) {
                    val nextChIndex = ch.chapterIndex + 1
                    val prefetched = prefetchedNextSlot?.takeIf {
                        it.chapter.chapterIndex == nextChIndex &&
                            it.chapter.key == layoutKey &&
                            it.pageIndex == 0
                    }
                    if (prefetched != null) {
                        prefetched
                    } else {
                        val nextCh = loadChapter(nextChIndex, layoutKey)
                        val firstPage = nextCh?.let { withContext(Dispatchers.Default) { it.layout.page(0) } }
                        if (nextCh != null && firstPage != null) {
                            launch(Dispatchers.Default) {
                                nextCh.layout.complete()
                                if (navigationGate.isCurrent(requestId) && currentSlot?.chapter === nextCh) {
                                    onChapterPageCountResolved(nextCh.chapterIndex, nextCh.layout.pageCount)
                                }
                            }
                            PageSlot(nextCh, 0, firstPage)
                        } else null
                    }
                } else {
                    null
                }
            }

            // 倒数第 2 页起静默预读并预排下一章第 0 页；本章最后一页仍正常显示，不会跳页。
            val nextChapterAlreadyReady = nextSlot?.chapter?.chapterIndex == ch.chapterIndex + 1 &&
                nextSlot?.chapter?.key == layoutKey
            if (nearChapterEnd && ch.chapterIndex < readyChapterCount - 1 && !nextChapterAlreadyReady) {
                val nextChIndex = ch.chapterIndex + 1
                val cached = prefetchedNextSlot
                val cacheReady = cached != null &&
                    cached.chapter.chapterIndex == nextChIndex &&
                    cached.chapter.key == layoutKey &&
                    cached.pageIndex == 0
                if (!cacheReady) {
                    val nextCh = loadChapter(nextChIndex, layoutKey)
                    val firstPage = nextCh?.let { withContext(Dispatchers.Default) { it.layout.page(0) } }
                    if (nextCh != null && firstPage != null) {
                        prefetchedNextSlot = PageSlot(nextCh, 0, firstPage)
                        launch(Dispatchers.Default) {
                            nextCh.layout.complete()
                            if (navigationGate.isCurrent(requestId) && currentSlot?.chapter === nextCh) {
                                onChapterPageCountResolved(nextCh.chapterIndex, nextCh.layout.pageCount)
                            }
                        }
                    }
                }
            }

            if (prevSlot == null || prevSlot?.chapter?.key != layoutKey) {
                prevSlot = if (cur.pageIndex > 0) {
                    val prv = withContext(Dispatchers.Default) { ch.layout.page(cur.pageIndex - 1) }
                    prv?.let { PageSlot(ch, cur.pageIndex - 1, it) }
                } else if (ch.chapterIndex > 0) {
                    val prevCh = loadChapter(ch.chapterIndex - 1, layoutKey)
                    val lastIdx = prevCh?.let {
                        withContext(Dispatchers.Default) { (it.layout.pageCount - 1).coerceAtLeast(0) }
                    }
                    val lastPage = if (prevCh != null && lastIdx != null) {
                        withContext(Dispatchers.Default) { prevCh.layout.page(lastIdx) }
                    } else null
                    if (prevCh != null && lastIdx != null && lastPage != null) {
                        if (navigationGate.isCurrent(requestId)) {
                            onChapterPageCountResolved(prevCh.chapterIndex, lastIdx + 1)
                        }
                        PageSlot(prevCh, lastIdx, lastPage)
                    } else null
                } else {
                    null
                }
            }
        }

        // Whenever the committed page or its frozen neighbors change, refresh the session and
        // start the single remembered follow-up direction if its target is available now.
        LaunchedEffect(currentSlot, prevSlot, nextSlot, layoutKey) {
            bindTurnSession()
            resumePendingTurn()
        }

        LaunchedEffect(appPaused) {
            if (appPaused) abandonForInterruption()
        }

        val latestFlingThreshold by rememberUpdatedState(flingThresholdPxPerSec)
        val latestOnLongPressChar by rememberUpdatedState(onLongPressChar)
        val latestActiveSelection by rememberUpdatedState(activeSelection)
        val latestOnSelectionChange by rememberUpdatedState(onSelectionChange)
        val latestHorizontalPadding by rememberUpdatedState(horizontalPadding)
        val latestHeaderReserve by rememberUpdatedState(headerReserve)
        val latestBodyTopPad by rememberUpdatedState(bodyTopPad)

        SideEffect {
            navigator.forward = {
                curlTouchY.floatValue = navigator.nextTurnTouchY.coerceIn(0.08f, 0.92f)
                requestTurn(PageTurnDirection.Next)
            }
            navigator.backward = {
                curlTouchY.floatValue = navigator.nextTurnTouchY.coerceIn(0.08f, 0.92f)
                requestTurn(PageTurnDirection.Previous)
            }
            navigator.jumpToChapter = { index ->
                abandonForAbsoluteJump()
                navigationRequestId = navigationGate.begin()
                val target = index.coerceIn(0, (readyChapterCount - 1).coerceAtLeast(0))
                currentSlot = null
                prevSlot = null
                nextSlot = null
                prefetchedNextSlot = null
                pendingPageInChapter = -1
                anchorOffset = 0
                chapterIndex = target
                scope.launch { fraction.snapTo(0f) }
            }
            navigator.jumpToChapterOffset = { index, charOffset ->
                abandonForAbsoluteJump()
                navigationRequestId = navigationGate.begin()
                val target = index.coerceIn(0, (readyChapterCount - 1).coerceAtLeast(0))
                currentSlot = null
                prevSlot = null
                nextSlot = null
                prefetchedNextSlot = null
                pendingPageInChapter = -1
                anchorOffset = charOffset.coerceAtLeast(0)
                chapterIndex = target
                scope.launch { fraction.snapTo(0f) }
            }
            navigator.jumpToChapterPage = { index, pageIdx ->
                abandonForAbsoluteJump()
                navigationRequestId = navigationGate.begin()
                val target = index.coerceIn(0, (readyChapterCount - 1).coerceAtLeast(0))
                currentSlot = null
                prevSlot = null
                nextSlot = null
                prefetchedNextSlot = null
                pendingPageInChapter = pageIdx.coerceAtLeast(0)
                chapterIndex = target
                scope.launch { fraction.snapTo(0f) }
            }
        }

        val dragModifier = Modifier.pointerInput(settings.pageMode, isVertical) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                abandonForInterruption()

                val velocityTracker = VelocityTracker()
                velocityTracker.addPosition(down.uptimeMillis, down.position)
                if (size.height > 0) {
                    curlTouchY.floatValue = (down.position.y / size.height).coerceIn(0.08f, 0.92f)
                }
                var totalPrimary = 0f
                var totalCross = 0f
                var dragging = false
                var axisRejected = false
                var lifted = false
                var edgeHapticFired = false
                val touchSlop = viewConfiguration.touchSlop
                val edgeGuardPx = with(density) { 18.dp.toPx() }
                val inSystemEdge = !isVertical && (down.position.x < edgeGuardPx || down.position.x > size.width - edgeGuardPx)

                val longPressHandler = latestOnLongPressChar
                if (longPressHandler != null) {
                    val eventBeforeDrag = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull null
                            if (!change.pressed) {
                                lifted = true
                                return@withTimeoutOrNull change
                            }
                            val pc = change.positionChange()
                            val dPrimary = if (isVertical) pc.y else pc.x
                            val dCross = if (isVertical) pc.x else pc.y
                            totalPrimary += dPrimary
                            totalCross += dCross
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            val primaryAbs = abs(totalPrimary)
                            val crossAbs = abs(totalCross)
                            if (primaryAbs > touchSlop || crossAbs > touchSlop) {
                                if (!inSystemEdge && isPrimaryAxisDrag(primaryAbs, crossAbs)) {
                                    dragging = true
                                    change.consume()
                                } else {
                                    axisRejected = true
                                }
                                return@withTimeoutOrNull change
                            }
                        }
                    }
                    if (lifted) return@awaitEachGesture
                    if (eventBeforeDrag == null && !dragging) {
                        val slot = currentSlot
                        if (slot != null) {
                            val localX = down.position.x - latestHorizontalPadding.toPx()
                            val localY = down.position.y - (latestHeaderReserve.toPx() + latestBodyTopPad.toPx())
                            val glyphRange = slot.page.hitTestGlyphRange(
                                x = localX,
                                y = localY,
                                bodyLineHeightPx = slot.chapter.bodyLineHeightPx,
                                titleLineHeightPx = slot.chapter.titleLineHeightPx,
                            )
                            if (glyphRange != null) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                latestOnSelectionChange(
                                    ReaderTextSelection(
                                        chapterIndex = slot.chapter.chapterIndex,
                                        startOffset = glyphRange.first,
                                        endOffset = glyphRange.second,
                                    ),
                                )
                            } else {
                                val charOff = slot.page.hitTestCharOffset(
                                    x = localX,
                                    y = localY,
                                    bodyLineHeightPx = slot.chapter.bodyLineHeightPx,
                                    titleLineHeightPx = slot.chapter.titleLineHeightPx,
                                )
                                longPressHandler(slot.chapter.chapterIndex, charOff)
                            }
                        }
                        do {
                            val ev = awaitPointerEvent()
                            ev.changes.forEach { it.consume() }
                        } while (ev.changes.any { it.pressed })
                        return@awaitEachGesture
                    }
                }
                if (axisRejected || inSystemEdge || latestActiveSelection != null) return@awaitEachGesture

                val finished = drag(down.id) { change ->
                    val pc = change.positionChange()
                    val dPrimary = if (isVertical) pc.y else pc.x
                    val dCross = if (isVertical) pc.x else pc.y
                    totalPrimary += dPrimary
                    totalCross += dCross
                    if (!dragging) {
                        val primaryAbs = abs(totalPrimary)
                        val crossAbs = abs(totalCross)
                        if (crossAbs > touchSlop && !isPrimaryAxisDrag(primaryAbs, crossAbs)) {
                            axisRejected = true
                            return@drag
                        }
                        if (primaryAbs > touchSlop) {
                            dragging = true
                            turnSession.beginDrag()
                        }
                    }
                    if (dragging) {
                        change.consume()
                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                        if (size.height > 0) {
                            curlTouchY.floatValue = (change.position.y / size.height).coerceIn(0.08f, 0.92f)
                        }
                        val span = (if (isVertical) size.height else size.width).toFloat().coerceAtLeast(1f)
                        val raw = totalPrimary / span
                        val hasTarget = if (raw < 0f) nextSlot != null else prevSlot != null
                        if (!hasTarget && !edgeHapticFired && abs(raw) > 0.08f) {
                            edgeHapticFired = true
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        val nextFrac = if (hasTarget) raw.coerceIn(-1f, 1f) else rubberBandFraction(raw)
                        if (!isDragging.value) isDragging.value = true
                        dragFraction.floatValue = nextFrac
                        turnSession.dragTo(nextFrac)
                    }
                }

                if (!dragging || axisRejected) return@awaitEachGesture

                val velocity = velocityTracker.calculateVelocity()
                val axisVelocity = if (isVertical) velocity.y else velocity.x
                val span = (if (isVertical) size.height else size.width).toFloat().coerceAtLeast(1f)
                val velFracPerSec = axisVelocity / span
                val curFrac = if (isDragging.value) dragFraction.floatValue else fraction.value
                val flingThreshold = latestFlingThreshold
                val start = if (finished) {
                    turnSession.endDrag(axisVelocity, flingThreshold)
                } else {
                    turnSession.cancelDrag()
                    null
                }

                if (start is PageTurnStart.Started) {
                    val isFling = (start.token.direction == PageTurnDirection.Next &&
                        axisVelocity < -flingThreshold) ||
                        (start.token.direction == PageTurnDirection.Previous &&
                            axisVelocity > flingThreshold)
                    launchAnimatedTurn(start, isFling = isFling, initialVelocityFractionPerSec = velFracPerSec)
                } else {
                    animJob?.cancel()
                    animJob = scope.launch {
                        isDragging.value = false
                        fraction.snapTo(curFrac)
                        fraction.animateTo(
                            targetValue = 0f,
                            animationSpec = tween(
                                durationMillis = settleDurationMs(abs(curFrac), isFling = false, speed = latestPageTurnSpeed),
                                easing = PageTurnDragEasing,
                            ),
                        )
                    }
                }
            }
        }

        val semanticSlot = currentSlot
        val tracedPage = remember { arrayOfNulls<Page>(1) }
        if (semanticSlot != null) {
            SideEffect {
                // Emitted once per committed page object, after composition is applied.
                if (tracedPage[0] !== semanticSlot.page) {
                    tracedPage[0] = semanticSlot.page
                    Trace.beginSection("ShuliReader.Reader.PageCommit")
                    Trace.endSection()
                }
            }
        }
        val pageSemantics = if (semanticSlot == null) {
            Modifier
        } else {
            Modifier
                .testTag("reader-page")
                .semantics {
                    contentDescription =
                        "chapter=${semanticSlot.chapter.chapterIndex} " +
                        "source=[${semanticSlot.page.startOffset},${semanticSlot.page.endOffset}) " +
                        "text=${semanticSlot.page.devicePreview()}"
                }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .then(pageSemantics)
                .then(dragModifier),
        ) {
            val cur = semanticSlot
            if (cur == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "正在加载…",
                        style = MiuixTheme.textStyles.footnote1,
                        color = palette.secondary,
                    )
                }
                return@Box
            }

            val showHf = when (settings.headerFooterMode) {
                HeaderFooterMode.Always -> true
                HeaderFooterMode.MenuOnly -> hfMeta.showMenu
                HeaderFooterMode.Hidden -> false
            }

            val showNext by remember { derivedStateOf { currentFrac() < -0.0005f } }
            val showPrev by remember { derivedStateOf { currentFrac() > 0.0005f } }
            val effectiveMode = if (settings.pageMode == PageMode.PaperCurl &&
                (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || curlHolder == null)
            ) {
                PageMode.CoverHorizontal
            } else {
                settings.pageMode
            }

            PagedTurnContent(
                effectiveMode = effectiveMode,
                cur = cur,
                prevSlot = prevSlot,
                nextSlot = nextSlot,
                showNext = showNext,
                showPrev = showPrev,
                currentFrac = currentFrac,
                curlTouchY = { curlTouchY.floatValue },
                curlHolder = curlHolder,
                paperBackground = palette.background,
                isDark = palette.isDark,
                eInkFlashAlpha = eInkFlashAlpha,
                drawSlot = { slot ->
                    PageSlotView(
                        slot = slot,
                        chapterFile = chapterFile,
                        totalChars = totalChars,
                        readyChapterCount = readyChapterCount,
                        bookPageCounts = bookPageCounts,
                        estimatedBookPages = estimatedBookPages,
                        settings = settings,
                        hfMeta = hfMeta,
                        showHeaderFooter = showHf,
                        bodyPaint = drawBodyPaint,
                        titlePaint = drawTitlePaint,
                        headerPaint = drawHeaderPaint,
                        footerPaint = drawFooterPaint,
                        bodyTextColor = bodyTextColor,
                        titleTextColor = titleTextColor,
                        headerTextColor = headerTextColor,
                        footerTextColor = footerTextColor,
                        headerDividerColor = headerDividerColor,
                        footerDividerColor = footerDividerColor,
                        lineRenderer = lineRenderer,
                        horizontalPadding = horizontalPadding,
                        headerReserve = headerReserve,
                        footerReserve = footerReserve,
                        background = palette.background,
                    )
                },
            )

            ChapterTransitionBanner(
                text = chapterBannerText,
                isDark = palette.isDark,
            )

            val sel = activeSelection
            if (sel != null) {
                val hpPx = with(density) { horizontalPadding.toPx() }
                val bodyTopPx = with(density) { (headerReserve + bodyTopPad).toPx() }
                ReaderSelectionOverlay(
                    selection = sel,
                    slot = cur,
                    horizontalPaddingPx = hpPx,
                    bodyTopPx = bodyTopPx,
                    bodyGlyphHeightPx = drawBodyPaint.textSize * 1.15f,
                    titleGlyphHeightPx = drawTitlePaint.textSize * 1.15f,
                    palette = palette,
                    onSelectionChange = onSelectionChange,
                    onDismiss = { onSelectionChange(null) },
                    onReplace = { onSelectionReplace(sel) },
                    onDelete = { onSelectionDelete(sel) },
                    onFindSame = { onSelectionFindSame(sel) },
                    onCopy = { onSelectionCopy(sel) },
                )
            }
        }
    }
}

/** N03 frozen screens for one in-flight relative turn; never mutated while animating. */
private data class TurnSnapshot(
    val current: PageSlot?,
    val previous: PageSlot?,
    val next: PageSlot?,
)
