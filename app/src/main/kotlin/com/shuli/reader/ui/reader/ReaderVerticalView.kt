package com.shuli.reader.ui.reader

import android.util.LruCache
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shuli.reader.data.AutoScrollSpeed
import com.shuli.reader.data.ChineseConversion
import com.shuli.reader.data.CustomFontManager
import com.shuli.reader.data.LocalBook
import com.shuli.reader.data.PageMode
import com.shuli.reader.data.PageTurnSpeed
import com.shuli.reader.data.PunctStyle
import com.shuli.reader.data.ReaderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import reader.layout.AndroidFontMetrics
import reader.layout.ChapterFile
import reader.layout.ChapterText
import reader.layout.ChineseConverter
import reader.layout.Page
import reader.layout.PageLine
import reader.layout.ParagraphLayouter
import reader.layout.ProgressMath
import reader.layout.TextLine
import reader.layout.TextLineRenderer
import reader.layout.lineBaseline
import reader.layout.readerPaint
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.floor

/**
 * 连续纵向滚动阅读视图；目录/书签/搜索抽屉已拆分至 `ReaderChapterList.kt`。
 */
@Composable
internal fun VerticalReader(
    book: LocalBook,
    chapterFile: ChapterFile,
    readyChapterCount: Int,
    totalChars: Long,
    reloadToken: Int,
    settings: ReaderSettings,
    fontManager: CustomFontManager,
    palette: ReaderPalette,
    initialChapter: Int,
    initialCharOffset: Int,
    progressChapter: MutableIntState,
    progressCharOffset: MutableIntState,
    progressCharEnd: MutableIntState,
    progressRatio: MutableFloatState,
    progressReady: MutableState<Boolean>,
    navigator: ReaderNavigator,
    focusAnchor: RelayoutAnchor? = null,
    autoReadActive: Boolean = false,
    onAutoReadEndOfBook: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val spec = remember(settings) { settings.toTypographySpec() }
    val lineRenderer = remember { TextLineRenderer() }

    var chapterIndex by remember(book.id) { mutableIntStateOf(initialChapter.coerceAtLeast(0)) }
    var targetOffset by remember(book.id) { mutableIntStateOf(initialCharOffset.coerceAtLeast(0)) }
    var chapterText by remember(book.id) { mutableStateOf<CharArray?>(null) }
    var paraStarts by remember(book.id) { mutableStateOf(intArrayOf(0)) }
    var hasHeading by remember(book.id) { mutableStateOf(false) }
    var restored by remember(book.id) { mutableStateOf(false) }
    val navigationGate = remember(book.id) { ReaderNavigationGate() }
    var navigationRequestId by remember(book.id) { mutableLongStateOf(0L) }
    val listState = remember(book.id, chapterIndex) { LazyListState() }

    val drawBodyPaint = remember(spec.fontSizeSp, spec.bodyFontId, spec.bodyFontWeight, density.density, density.fontScale) {
        readerPaint(with(density) { spec.fontSizeSp.sp.toPx() }, spec.baseTypeface(fontManager))
    }
    val drawTitlePaint = remember(spec.titleFontSizeSp, spec.titleFontId, spec.titleFontWeight, density.density, density.fontScale) {
        readerPaint(with(density) { spec.titleFontSizeSp.sp.toPx() }, spec.titleTypeface(fontManager))
    }
    val bodyTextColor = settings.customTextColorArgb ?: palette.content.toArgb()
    val titleTextColor = settings.titleTextColorArgb ?: palette.content.toArgb()

    LaunchedEffect(book.id, chapterIndex, reloadToken, navigationRequestId) {
        val requestId = navigationRequestId
        val maxKnown = (chapterFile.chapterCount - 1).coerceAtLeast(0)
        val safeChapter = if (chapterFile.isComplete) chapterIndex.coerceIn(0, maxKnown) else chapterIndex.coerceAtLeast(0)
        if (safeChapter != chapterIndex) {
            chapterIndex = safeChapter
            return@LaunchedEffect
        }
        restored = false
        val loaded = withContext(Dispatchers.IO) {
            ReaderNavigationTestHooks.beforeChapterLoad?.invoke(safeChapter)
            if (chapterFile.chapterCount <= safeChapter) chapterFile.awaitChapter(safeChapter, 15_000)
            if (chapterFile.chapterCount <= safeChapter) return@withContext null
            val raw = chapterFile.readChapter(safeChapter)
            val chars = when (spec.chineseConversion) {
                ChineseConversion.Off -> raw
                ChineseConversion.ToSimplified -> ChineseConverter.convertChars(raw, toSimplified = true)
                ChineseConversion.ToTraditional -> ChineseConverter.convertChars(raw, toSimplified = false)
            }
            Triple(chars, ChapterText.paragraphStarts(chars), chapterFile.hasHeading(safeChapter))
        } ?: return@LaunchedEffect

        val (chars, starts, heading) = loaded
        if (!navigationGate.isCurrent(requestId)) return@LaunchedEffect
        chapterText = chars
        paraStarts = starts
        hasHeading = heading
        val pos = ChapterText.locate(safeChapter, chars, targetOffset)
        if (pos.paragraph > 0) {
            // Let the new paragraph list be composed and measured before asking LazyListState
            // to jump; scrolling in the same frame as the state swap can re-enter measure.
            withFrameNanos { }
            listState.scrollToItem(pos.paragraph)
        }
        restored = true
    }

    LaunchedEffect(restored, chapterIndex, paraStarts, totalChars) {
        val requestId = navigationRequestId
        if (!restored) return@LaunchedEffect
        snapshotFlow {
            Triple(listState.firstVisibleItemIndex, listState.canScrollForward, listState.layoutInfo.totalItemsCount)
        }.collect { (firstPara, canScrollForward, laidOutCount) ->
            if (!restored || !navigationGate.isCurrent(requestId)) return@collect
            if (laidOutCount == 0) return@collect
            val lastVisiblePara = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: firstPara
            val endOff = if (lastVisiblePara + 1 < paraStarts.size) paraStarts[lastVisiblePara + 1] else (chapterText?.size ?: 0)
            val startOff = paraStarts.getOrElse(firstPara) { 0 }
            progressChapter.intValue = chapterIndex
            progressCharOffset.intValue = startOff
            progressCharEnd.intValue = endOff
            val isBottomOfBook = !canScrollForward && chapterIndex >= (readyChapterCount - 1) && chapterFile.isComplete
            progressRatio.floatValue = ProgressMath.bookRatio(
                chapterIndex = chapterIndex,
                pageIndex = firstPara,
                endOffset = endOff,
                chapterCharOffset = chapterFile.chapterCharOffset(chapterIndex),
                totalChars = totalChars,
                isLastPageOfBook = isBottomOfBook,
            )
            progressReady.value = true
        }
    }

    // N07: keep the original focus visible through a typography preview burst.
    LaunchedEffect(focusAnchor, chapterIndex, restored, paraStarts, spec) {
        val focus = focusAnchor ?: return@LaunchedEffect
        if (!restored || focus.chapterIndex != chapterIndex || paraStarts.isEmpty()) return@LaunchedEffect
        val chars = chapterText ?: return@LaunchedEffect
        if (focus.charOffset !in chars.indices) return@LaunchedEffect
        val pos = ChapterText.locate(chapterIndex, chars, focus.charOffset)
        if (pos.paragraph > 0) listState.scrollToItem(pos.paragraph)
    }

    SideEffect {
        val scrollMs = when (settings.pageTurnSpeed) {
            PageTurnSpeed.Fast -> 280
            PageTurnSpeed.Medium -> 380
            PageTurnSpeed.Slow -> 490
        }
        val bodyLineH = with(density) { spec.fontSizeSp.sp.toPx() } * spec.lineHeight
        fun alignedStep(): Float {
            val vh = listState.layoutInfo.viewportSize.height.toFloat()
            if (vh <= 0f || bodyLineH <= 0f) return vh * 0.85f
            val usable = (vh - bodyLineH).coerceAtLeast(bodyLineH)
            val lines = floor((usable / bodyLineH).toDouble()).toFloat().coerceAtLeast(1f)
            return lines * bodyLineH
        }
        navigator.forward = {
            scope.launch {
                val step = alignedStep()
                if (step > 0f) listState.animateScrollBy(step, tween(scrollMs, easing = PageTurnEasing))
            }
        }
        navigator.backward = {
            scope.launch {
                val step = alignedStep()
                if (step > 0f) listState.animateScrollBy(-step, tween(scrollMs, easing = PageTurnEasing))
            }
        }
        navigator.jumpToChapter = { index ->
            navigationRequestId = navigationGate.begin()
            restored = false
            targetOffset = 0
            chapterIndex = index.coerceIn(0, (readyChapterCount - 1).coerceAtLeast(0))
        }
        navigator.jumpToChapterOffset = { index, charOffset ->
            navigationRequestId = navigationGate.begin()
            restored = false
            targetOffset = charOffset.coerceAtLeast(0)
            chapterIndex = index.coerceIn(0, (readyChapterCount - 1).coerceAtLeast(0))
        }
        navigator.jumpToChapterPage = { index, _ ->
            navigationRequestId = navigationGate.begin()
            restored = false
            targetOffset = 0
            chapterIndex = index.coerceIn(0, (readyChapterCount - 1).coerceAtLeast(0))
        }
    }

    // 120Hz 帧同步丝滑自动滚屏：按真实帧间隔 dp/s 连续滚动，手指触碰拖动时自动暂停
    LaunchedEffect(autoReadActive, settings.autoScroll, settings.pageMode, chapterIndex, restored) {
        val speed = settings.autoScroll
        if (!restored || !autoReadActive || settings.pageMode != PageMode.ScrollVertical || speed == AutoScrollSpeed.Off) {
            return@LaunchedEffect
        }
        val pxPerSec = speed.dpPerSec * density.density
        var lastFrameNs = 0L
        while (true) {
            val frameNs = withFrameNanos { it }
            if (lastFrameNs == 0L) {
                lastFrameNs = frameNs
                continue
            }
            val dtSec = ((frameNs - lastFrameNs).coerceIn(0L, 100_000_000L)) / 1_000_000_000f
            lastFrameNs = frameNs
            if (listState.isScrollInProgress) continue
            if (listState.canScrollForward) {
                listState.scrollBy(pxPerSec * dtSec)
            } else if (chapterIndex < readyChapterCount - 1) {
                targetOffset = 0
                chapterIndex += 1
                break
            } else {
                onAutoReadEndOfBook()
                break
            }
        }
    }

    val chars = chapterText ?: run {
        MessageState(PaddingValues(), palette, "正在加载…")
        return
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val horizontalPadding = spec.horizontalPaddingDp.dp
        val contentWidthPx = with(density) { (maxWidth - horizontalPadding * 2).toPx() }
        val bodySizePx = with(density) { spec.fontSizeSp.sp.toPx() }
        val bodyLineHeightPx = bodySizePx * spec.lineHeight
        val titleSizePx = with(density) { spec.titleFontSizeSp.sp.toPx() }
        val titleLineHeightPx = titleSizePx * spec.titleLineHeight
        val paragraphGapDp = (spec.fontSizeSp * spec.paragraphSpacing).dp
        val titleGapDp = (spec.titleFontSizeSp * spec.titleSpacingAfterEm).dp

        val centeredPunct = spec.punctStyle == PunctStyle.TraditionalCenter
        // 排除 headerReserveDp / footerReserveDp 等非段内排版字段，避免调眉脚边距时重建字体探针与清缓存
        val bodyConfig = remember(
            contentWidthPx,
            bodySizePx,
            spec.firstLineIndentEm,
            spec.autoSpace,
            spec.letterSpacingEm,
            spec.bodyAlign,
            spec.compactPunct,
            spec.elasticSqueeze,
            spec.effectiveHangPunct,
            spec.autoSpaceNumberUnits,
            spec.minLastLineGlyphs,
            spec.strictBreakDashEllipsis,
            spec.allowShortAsciiBreak,
        ) {
            spec.bodyLayoutConfig(bodySizePx, contentWidthPx)
        }
        val titleConfig = remember(
            contentWidthPx,
            titleSizePx,
            spec.titleLetterSpacingEm,
            spec.titleAlign,
            spec.autoSpace,
            spec.compactPunct,
            spec.elasticSqueeze,
            spec.autoSpaceNumberUnits,
            spec.strictBreakDashEllipsis,
            spec.allowShortAsciiBreak,
        ) {
            spec.titleLayoutConfig(titleSizePx, contentWidthPx)
        }
        val bodyLayouter = remember(bodyConfig, drawBodyPaint, centeredPunct) {
            ParagraphLayouter(bodyConfig, AndroidFontMetrics(drawBodyPaint, centeredPunct = centeredPunct))
        }
        val titleLayouter = remember(titleConfig, drawTitlePaint, centeredPunct) {
            ParagraphLayouter(titleConfig, AndroidFontMetrics(drawTitlePaint, centeredPunct = centeredPunct))
        }

        val paraLineCache = remember(chapterIndex, reloadToken, bodyLayouter, titleLayouter) {
            LruCache<Int, List<TextLine>>(96)
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().testTag("reader-vertical"),
            contentPadding = PaddingValues(
                start = horizontalPadding,
                end = horizontalPadding,
                top = spec.bodyPaddingTopDp.dp,
                bottom = spec.bodyPaddingBottomDp.dp,
            ),
        ) {
            items(count = paraStarts.size, key = { it }) { paraIdx ->
                val isTitle = hasHeading && paraIdx == 0
                val start = paraStarts[paraIdx]
                val end = if (paraIdx + 1 < paraStarts.size) paraStarts[paraIdx + 1] - 1 else chars.size
                if (end > start) {
                    val layouter = if (isTitle) titleLayouter else bodyLayouter
                    val paint = if (isTitle) drawTitlePaint else drawBodyPaint
                    val lhPx = if (isTitle) titleLineHeightPx else bodyLineHeightPx
                    val lines = remember(paraLineCache, paraIdx, start, end) {
                        paraLineCache.get(paraIdx) ?: layouter
                            .layout(chars, start, end, baseOffset = start)
                            .also { paraLineCache.put(paraIdx, it) }
                    }
                    val xrayPage = remember(settings.xrayDebug, lines, paraIdx, lhPx, isTitle) {
                        if (!settings.xrayDebug) null
                        else Page(0, lines.mapIndexed { idx, line -> PageLine(paraIdx, line, idx * lhPx, isTitle = isTitle) })
                    }
                    val heightDp = with(density) { (lines.size * lhPx).toDp() }
                    val gapAfter = if (isTitle) titleGapDp else paragraphGapDp

                    Column(modifier = Modifier.fillMaxWidth()) {
                        Canvas(modifier = Modifier.fillMaxWidth().height(heightDp)) {
                            paint.color = if (isTitle) titleTextColor else bodyTextColor
                            val fm = paint.fontMetrics
                            drawIntoCanvas { canvas ->
                                val native = canvas.nativeCanvas
                                if (xrayPage != null) {
                                    lineRenderer.drawPageXRay(
                                        canvas = native,
                                        page = xrayPage,
                                        contentWidthPx = size.width,
                                        heightPx = lines.size * lhPx,
                                        bodyLineHeightPx = lhPx,
                                        titleLineHeightPx = lhPx,
                                    )
                                }
                                for (idx in lines.indices) {
                                    lineRenderer.draw(native, lines[idx], 0f, lineBaseline(idx * lhPx, lhPx, fm), paint)
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(gapAfter))
                    }
                }
            }
            item(key = "nav-$chapterIndex") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(
                        text = "上一章",
                        enabled = chapterIndex > 0,
                        onClick = { targetOffset = 0; chapterIndex = (chapterIndex - 1).coerceAtLeast(0) },
                    )
                    TextButton(
                        text = "下一章",
                        enabled = chapterIndex < readyChapterCount - 1,
                        onClick = { targetOffset = 0; chapterIndex = (chapterIndex + 1).coerceAtMost((readyChapterCount - 1).coerceAtLeast(0)) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun MessageState(
    contentPadding: PaddingValues,
    palette: ReaderPalette,
    message: String,
) {
    Box(
        modifier = Modifier.fillMaxSize().padding(contentPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = message, style = MiuixTheme.textStyles.footnote1, color = palette.secondary)
    }
}
