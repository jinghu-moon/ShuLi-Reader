package com.shuli.reader.ui

import android.Manifest
import android.app.Activity
import android.net.Uri
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.iconkit.tabler.outline.ArrowLeft
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.shuli.reader.data.BookRepository
import com.shuli.reader.data.BookmarkStore
import com.shuli.reader.data.CleanupRuleStore
import com.shuli.reader.data.CustomFontManager
import com.shuli.reader.data.ExportOptions
import com.shuli.reader.data.LocalBook
import com.shuli.reader.data.PrivacyLockStore
import com.shuli.reader.data.ReaderBackground
import com.shuli.reader.data.ReaderPresetStore
import com.shuli.reader.data.ReadingPreferences
import com.shuli.reader.data.ReadingStatsStore
import com.shuli.reader.data.TocRuleStore
import com.shuli.reader.data.WifiTransferKind
import com.shuli.reader.data.WifiTransferNotification
import com.shuli.reader.ui.components.UnlockRevealSpec
import com.shuli.reader.data.WifiTransferServer
import com.shuli.reader.data.WifiTransferStatus
import com.shuli.reader.ui.pages.AppLockScreen
import com.shuli.reader.ui.pages.BookExportSheet
import com.shuli.reader.ui.pages.BookMetadataSheet
import com.shuli.reader.ui.pages.BookTocRuleSheet
import com.shuli.reader.ui.pages.GlobalSearchSheet
import com.shuli.reader.ui.pages.ImportDrawer
import com.shuli.reader.ui.pages.ProfilePage
import com.shuli.reader.ui.pages.ReadingStatsSheet
import com.shuli.reader.ui.pages.ShelfDisplayConfig
import com.shuli.reader.ui.pages.ShelfPage
import com.shuli.reader.ui.pages.WifiTransferDialog
import com.shuli.reader.ui.reader.ReaderScreen
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun ShuLiReaderApp(
    incomingUris: List<Uri> = emptyList(),
    onConsumeIncomingUris: () -> Unit = {},
    backgroundTimestampMs: Long = 0L,
    onClearBackgroundTimestamp: () -> Unit = {},
) {
    val context = LocalContext.current
    val repository = remember { BookRepository(context.applicationContext) }
    val preferences = remember { ReadingPreferences(context.applicationContext) }
    val fontManager = remember { CustomFontManager(context.applicationContext) }
    val presetStore = remember { ReaderPresetStore(context.applicationContext) }
    val bookmarkStore = remember { BookmarkStore(context.applicationContext) }
    val cleanupRuleStore = remember { CleanupRuleStore(context.applicationContext) }
    val statsStore = remember { ReadingStatsStore(context.applicationContext) }
    val tocRuleStore = remember { TocRuleStore(context.applicationContext) }
    val privacyStore = remember { PrivacyLockStore(context.applicationContext) }
    // 应用级生命周期持有，关闭弹窗/返回书架/进入阅读页查看新书新字体时绝不中断传书服务
    val wifiServer = remember(repository, fontManager) {
        WifiTransferServer(
            context = context.applicationContext,
            repository = repository,
            fontManager = fontManager,
            mergeHardWraps = { preferences.settings.value.mergeHardWraps },
        )
    }

    val books by repository.books.collectAsState()
    val groups by repository.groups.collectAsState()
    val revisions by repository.revisions.collectAsState()
    val bookmarks by bookmarkStore.bookmarks.collectAsState()
    val settings by preferences.settings.collectAsState()
    val overrideVersion by preferences.bookOverrideVersion.collectAsState()
    val privacyState by privacyStore.state.collectAsState()
    val userPresets by presetStore.userPresets.collectAsState()
    val customFonts by fontManager.fonts.collectAsState()
    val statsSnapshot by statsStore.snapshot.collectAsState()
    val wifiUrl by wifiServer.url.collectAsState()
    val wifiEvents by wifiServer.events.collectAsState()
    val scope = rememberCoroutineScope()

    var showSettingsPage by rememberSaveable { mutableStateOf(false) }
    var openBookId by rememberSaveable { mutableStateOf<String?>(null) }
    var showImportScreen by rememberSaveable { mutableStateOf(false) }
    var showWifiDialog by remember { mutableStateOf(false) }
    var showStatsSheet by remember { mutableStateOf(false) }
    var wifiError by remember { mutableStateOf<String?>(null) }
    var openChapter by rememberSaveable { mutableIntStateOf(0) }
    var openCharOffset by rememberSaveable { mutableIntStateOf(0) }
    var noticeDialog by remember { mutableStateOf<Pair<String, String>?>(null) }

    var pendingExportBook by remember { mutableStateOf<LocalBook?>(null) }
    var pendingExportOptions by remember { mutableStateOf(ExportOptions()) }
    var exportSheetBook by remember { mutableStateOf<LocalBook?>(null) }
    var metadataSheetBook by remember { mutableStateOf<LocalBook?>(null) }
    var shelfDisplayRequest by remember { mutableStateOf<String?>(null) }
    var tocRuleSheetBook by remember { mutableStateOf<LocalBook?>(null) }
    var showGlobalSearch by remember { mutableStateOf(false) }
    var globalSearchInitQuery by remember { mutableStateOf("") }

    var isAppLocked by remember { mutableStateOf(privacyStore.isAppLockConfigured) }
    var showingHiddenGroups by rememberSaveable { mutableStateOf(false) }
    var unlockingHiddenGroups by remember { mutableStateOf(false) }

    LaunchedEffect(repository) { repository.load() }

    // 清理已删除分组在隐私列表里的残留 ID
    LaunchedEffect(groups) {
        if (groups.isNotEmpty()) {
            privacyStore.removeDeletedGroupIds(groups.mapTo(HashSet()) { it.id })
        }
    }

    // 切后台超过 3 秒再回来时重新上锁（避免文件选择器/系统授权瞬间反复锁屏）
    LaunchedEffect(backgroundTimestampMs, privacyState.appLockEnabled, privacyState.hasPin, privacyState.useDeviceAuth) {
        if (backgroundTimestampMs > 0L) {
            val elapsed = System.currentTimeMillis() - backgroundTimestampMs
            if (elapsed > 3_000L && privacyStore.isAppLockConfigured) {
                isAppLocked = true
                showingHiddenGroups = false
            }
            onClearBackgroundTimestamp()
        }
    }

    // 动态应用最近任务缩略图防截屏保护（FLAG_SECURE）
    DisposableEffect(context, privacyState.hideRecentsPreview) {
        val window = (context as? Activity)?.window
        if (privacyState.hideRecentsPreview) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose { }
    }

    // 外部「打开方式 / 分享」直接导入 TXT
    LaunchedEffect(incomingUris) {
        if (incomingUris.isEmpty()) return@LaunchedEffect
        val uris = incomingUris.toList()
        try {
            if (uris.size == 1) {
                repository.import(uris.first(), mergeHardWraps = settings.mergeHardWraps)
                    .onSuccess { imported ->
                        openChapter = imported.lastChapter
                        openCharOffset = imported.lastCharOffset
                        openBookId = imported.id
                    }
                    .onFailure { err ->
                        noticeDialog = "导入失败" to (err.message ?: "无法读取外部文件")
                    }
            } else {
                val outcome = repository.importBatch(uris, mergeHardWraps = settings.mergeHardWraps)
                val msg = buildString {
                    append("成功导入 ${outcome.imported.size} 本")
                    if (outcome.failed.isNotEmpty()) append("，失败 ${outcome.failed.size} 本")
                }
                noticeDialog = "外部导入完成" to msg
            }
        } finally {
            // Consuming changes LaunchedEffect's key and cancels this coroutine. Do it
            // only after the import result has updated openBookId and the UI state.
            onConsumeIncomingUris()
        }
    }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) wifiServer.refreshNotification()
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri: Uri? ->
        val book = pendingExportBook
        val opts = pendingExportOptions
        pendingExportBook = null
        if (uri != null && book != null) {
            scope.launch {
                repository.exportToUri(book, uri, opts).onSuccess { msg ->
                    noticeDialog = "导出完成" to msg
                }.onFailure { error ->
                    noticeDialog = "导出失败" to (error.message ?: "无法写入目标文件")
                }
            }
        }
    }

    val isSystemDark = isSystemInDarkTheme()
    val allPresets = remember(userPresets) { presetStore.builtinPresets + userPresets }
    val resolvedGlobalSettings = remember(settings, isSystemDark, allPresets) {
        ReaderPresetStore.resolveForSystemDark(settings, isSystemDark, allPresets)
    }

    val openBook = remember(books, openBookId) {
        if (openBookId == null) null else books.firstOrNull { it.id == openBookId }
    }
    val activeBookSettings = remember(openBook?.id, resolvedGlobalSettings, overrideVersion) {
        if (openBook != null) {
            if (preferences.hasBookOverride(openBook.id)) preferences.effectiveSettings(openBook.id)
            else resolvedGlobalSettings
        } else {
            resolvedGlobalSettings
        }
    }

    ShuLiReaderTheme(mode = activeBookSettings.themeMode) {
        val themeIsDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
        val customBackground = openBook != null && (activeBookSettings.customBackgroundArgb != null || activeBookSettings.background != ReaderBackground.Default)
        val systemBarsDark = if (customBackground) {
            activeBookSettings.customBackgroundArgb?.let { Color(it).luminance() < 0.5f }
                ?: activeBookSettings.background.isDark
        } else {
            themeIsDark
        }
        val anyLockActive = isAppLocked || unlockingHiddenGroups
        SystemBarsEffect(
            isDark = if (anyLockActive) themeIsDark else systemBarsDark,
            hideStatusBar = openBook != null && activeBookSettings.immersive && !anyLockActive,
        )

        // 直接采用 Redmi K40 MIUI 14 (UserPresentAnimationCompatV12Phone) 真实解锁物理参数：
        // 单一线性时钟驱动 3D 景深弹簧 (damping=0.78, response=0.35s) + 极速透明弹簧 (0.75, 0.10s)
        val density = LocalDensity.current
        // 「1 + 2 轻度叠加」解锁过渡：书架磨砂渐清 + 0.98→1.0 静帧轻稳沉降；阅读页保持正文静止清晰
        val unlockProgress = remember { Animatable(if (anyLockActive) 0f else 1f) }
        val lockExitSlidePx = with(density) { UnlockRevealSpec.LOCK_EXIT_SLIDE_DP.dp.toPx().toInt() }
        LaunchedEffect(anyLockActive) {
            if (anyLockActive) {
                unlockProgress.snapTo(0f)
            } else if (unlockProgress.value < 1f) {
                unlockProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = UnlockRevealSpec.REVEAL_DURATION_MS,
                        easing = UnlockRevealSpec.SETTLE_EASING,
                    ),
                )
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            // 底层预挂载真实阅读器/书架；书架执行磨砂渐清 + 0.94→1.0 沉降，阅读页仅轻柔对焦不缩放文字
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = unlockProgress.value
                        if (openBook != null) {
                            val blurPx = UnlockRevealSpec.readerBlurDp(p) * density.density
                            scaleX = 1f
                            scaleY = 1f
                            renderEffect = UnlockRevealSpec.createBlurEffect(blurPx)
                        } else {
                            val s = UnlockRevealSpec.shelfScale(p)
                            val blurPx = UnlockRevealSpec.shelfBlurDp(p) * density.density
                            scaleX = s
                            scaleY = s
                            renderEffect = UnlockRevealSpec.createBlurEffect(blurPx)
                        }
                    },
            ) {
                if (openBook != null) {
                    ReaderScreen(
                        book = openBook,
                        repository = repository,
                        preferences = preferences,
                        fontManager = fontManager,
                        presetStore = presetStore,
                        bookmarkStore = bookmarkStore,
                        cleanupRuleStore = cleanupRuleStore,
                        tocRuleStore = tocRuleStore,
                        statsStore = statsStore,
                        initialChapter = openChapter,
                        initialCharOffset = openCharOffset,
                        onBack = { openBookId = null },
                    )
                } else {
                    BackHandler(enabled = showSettingsPage && !anyLockActive) {
                        showSettingsPage = false
                    }
                    val scrollBehavior = MiuixScrollBehavior()

                    Scaffold(
                        topBar = {
                            if (showSettingsPage) {
                                TopAppBar(
                                    title = "设置",
                                    scrollBehavior = scrollBehavior,
                                    navigationIcon = {
                                        IconButton(onClick = { showSettingsPage = false }) {
                                            Icon(
                                                imageVector = TablerOutlineIcons.ArrowLeft,
                                                contentDescription = "返回书架",
                                            )
                                        }
                                    },
                                )
                            }
                        },
                    ) { innerPadding ->
                        Box(modifier = Modifier.fillMaxSize()) {
                    val contentModifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (!showSettingsPage) Modifier else Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
                        )

                    val wifiSummary = remember(wifiUrl, wifiEvents) {
                        val sb = wifiEvents.count { it.kind == WifiTransferKind.Book && it.status == WifiTransferStatus.Success }
                        val sf = wifiEvents.count { it.kind == WifiTransferKind.Font && it.status == WifiTransferStatus.Success }
                        when {
                            wifiUrl != null && (sb > 0 || sf > 0) -> "本次收到 $sb 小说 / $sf 字体"
                            wifiUrl != null -> wifiUrl
                            else -> null
                        }
                    }

                    if (!showSettingsPage) {
                        val shelfDisplay = remember(
                            settings.shelfSort,
                            settings.shelfSortAscending,
                            settings.shelfPinFirst,
                            settings.shelfGridColumns,
                            settings.shelfListDensity,
                            settings.shelfGroupDisplay,
                            settings.shelfShowContinueCard,
                            settings.shelfShowFilterTabs,
                            settings.shelfShowProgress,
                            settings.shelfShowRevisionBadge,
                            settings.shelfPureCover,
                            settings.shelfShowCover,
                            settings.shelfCompactHeader,
                            settings.shelfGroupSource,
                            settings.shelfHideZeroFilters,
                            settings.shelfEnabledFilters,
                            settings.shelfListMeta,
                            settings.shelfListBadges,
                            settings.shelfGridBadges,
                            settings.shelfGridSubField,
                            settings.shelfCustomCategories,
                        ) {
                            ShelfDisplayConfig(
                                sortMode = settings.shelfSort,
                                sortAscending = settings.shelfSortAscending,
                                pinFirst = settings.shelfPinFirst,
                                gridColumns = settings.shelfGridColumns,
                                listDensity = settings.shelfListDensity,
                                groupDisplay = settings.shelfGroupDisplay,
                                showContinueCard = settings.shelfShowContinueCard,
                                showFilterTabs = settings.shelfShowFilterTabs,
                                showProgress = settings.shelfShowProgress,
                                showRevisionBadge = settings.shelfShowRevisionBadge,
                                pureCover = settings.shelfPureCover,
                                showCover = settings.shelfShowCover,
                                compactHeader = settings.shelfCompactHeader,
                                groupSource = settings.shelfGroupSource,
                                hideZeroFilters = settings.shelfHideZeroFilters,
                                enabledFilters = settings.shelfEnabledFilters,
                                listMeta = settings.shelfListMeta,
                                listBadges = settings.shelfListBadges,
                                gridBadges = settings.shelfGridBadges,
                                gridSubField = settings.shelfGridSubField,
                                customCategories = settings.shelfCustomCategories,
                            )
                        }
                        val bookmarkCounts = remember(bookmarks) {
                            bookmarks.groupBy { it.bookId }.mapValues { it.value.size }
                        }
                        ShelfPage(
                            books = books,
                            groups = groups,
                            revisions = revisions,
                            noteCounts = bookmarkCounts,
                            viewMode = settings.shelfViewMode,
                            display = shelfDisplay,
                            contentPadding = innerPadding,
                            modifier = contentModifier,
                            onOpenBook = { book ->
                                openChapter = book.lastChapter
                                openCharOffset = book.lastCharOffset
                                openBookId = book.id
                            },
                            onJumpToChapter = { book, chapterIndex ->
                                openChapter = chapterIndex
                                openCharOffset = 0
                                openBookId = book.id
                            },
                            onImportClick = { showImportScreen = true },
                            onTogglePin = { book ->
                                scope.launch { repository.togglePin(book.id) }
                            },
                            onEditBookMetadata = { book -> metadataSheetBook = book },
                            onEditTocRules = { book -> tocRuleSheetBook = book },
                            onOpenGlobalSearch = { initQ ->
                                globalSearchInitQuery = initQ
                                showGlobalSearch = true
                            },
                            hiddenGroupIds = privacyState.hiddenGroupIds,
                            showingHiddenGroups = showingHiddenGroups,
                            hiddenGroupAuthRequired = !showingHiddenGroups && (privacyState.hasPin || privacyState.useDeviceAuth),
                            onToggleShowHiddenGroups = {
                                if (showingHiddenGroups) {
                                    showingHiddenGroups = false
                                } else if (privacyState.hasPin || privacyState.useDeviceAuth) {
                                    unlockingHiddenGroups = true
                                } else {
                                    showingHiddenGroups = true
                                }
                            },
                            onToggleGroupHidden = { groupId, hidden ->
                                privacyStore.setGroupHidden(groupId, hidden)
                            },
                            onCreateGroupWithBooks = { name, bookIds, onCreated ->
                                scope.launch {
                                    val created = repository.createGroupWithBooks(name, bookIds)
                                    onCreated(created)
                                }
                            },
                            onMoveBooksToGroup = { bookIds, groupId ->
                                scope.launch { repository.moveBooksToGroup(bookIds, groupId) }
                            },
                            onRenameGroup = { groupId, newName ->
                                scope.launch { repository.renameGroup(groupId, newName) }
                            },
                            onToggleGroupPin = { groupId ->
                                scope.launch { repository.toggleGroupPin(groupId) }
                            },
                            onDissolveGroup = { groupId ->
                                scope.launch {
                                    repository.dissolveGroup(groupId)
                                    privacyStore.setGroupHidden(groupId, false)
                                }
                            },
                            onApplyManualOrder = { bookOrders, groupOrders ->
                                scope.launch { repository.applyManualOrder(bookOrders, groupOrders) }
                            },
                            onSortModeChange = { mode ->
                                preferences.update { it.copy(shelfSort = mode) }
                            },
                            onDisplayChange = { cfg ->
                                preferences.update {
                                    it.copy(
                                        shelfSort = cfg.sortMode,
                                        shelfSortAscending = cfg.sortAscending,
                                        shelfPinFirst = cfg.pinFirst,
                                        shelfGridColumns = cfg.gridColumns,
                                        shelfListDensity = cfg.listDensity,
                                        shelfGroupDisplay = cfg.groupDisplay,
                                        shelfShowContinueCard = cfg.showContinueCard,
                                        shelfShowFilterTabs = cfg.showFilterTabs,
                                        shelfShowProgress = cfg.showProgress,
                                        shelfShowRevisionBadge = cfg.showRevisionBadge,
                                        shelfPureCover = cfg.pureCover,
                                        shelfShowCover = cfg.showCover,
                                        shelfCompactHeader = cfg.compactHeader,
                                        shelfGroupSource = cfg.groupSource,
                                        shelfHideZeroFilters = cfg.hideZeroFilters,
                                        shelfEnabledFilters = cfg.enabledFilters,
                                        shelfListMeta = cfg.listMeta,
                                        shelfListBadges = cfg.listBadges,
                                        shelfGridBadges = cfg.gridBadges,
                                        shelfGridSubField = cfg.gridSubField,
                                        shelfCustomCategories = cfg.customCategories,
                                    )
                                }
                            },
                            onExportBook = { book -> exportSheetBook = book },
                            onSyncSource = { book ->
                                scope.launch {
                                    repository.syncToLinkedSource(book).onSuccess { msg ->
                                        noticeDialog = "同步完成" to msg
                                    }.onFailure { error ->
                                        noticeDialog = "同步已降级" to (error.message ?: "外部原文件不可写，已保留应用内副本")
                                    }
                                }
                            },
                            onToggleSyncToSource = { book, enabled ->
                                scope.launch {
                                    repository.setSyncToSource(book.id, enabled)
                                }
                            },
                            onDeleteBook = { book ->
                                scope.launch {
                                    repository.delete(book.id)
                                    preferences.clearBookOverride(book.id)
                                }
                            },
                            onViewModeChange = { mode ->
                                preferences.update { it.copy(shelfViewMode = mode) }
                            },
                            wifiRunning = wifiUrl != null,
                            wifiSummary = wifiSummary,
                            onOpenWifiTransfer = { showWifiDialog = true },
                            onOpenStats = { showStatsSheet = true },
                            onOpenSettings = { showSettingsPage = true },
                            openDisplayPage = shelfDisplayRequest,
                            onDisplayPageConsumed = { shelfDisplayRequest = null },
                        )
                    } else {
                        ProfilePage(
                            preferences = preferences,
                            fontManager = fontManager,
                            presetStore = presetStore,
                            privacyStore = privacyStore,
                            repository = repository,
                            bookmarks = bookmarks,
                            contentPadding = innerPadding,
                            modifier = contentModifier,
                        )
                    }

                    val allLibraryTags = remember(books) {
                        books.flatMapTo(HashSet()) { it.tags }
                    }
                    val metadataBook = remember(books, metadataSheetBook) {
                        metadataSheetBook?.let { target -> books.firstOrNull { it.id == target.id } ?: target }
                    }
                    val metadataNoteCount = remember(bookmarks, metadataSheetBook?.id) {
                        val bid = metadataSheetBook?.id ?: return@remember 0
                        bookmarks.count { it.bookId == bid }
                    }
                    val existingTitles = remember(books) { books.map { it.title }.toSet() }
                    ImportDrawer(
                        show = showImportScreen,
                        repository = repository,
                        mergeHardWraps = settings.mergeHardWraps,
                        existingTitles = existingTitles,
                        onDismissRequest = { showImportScreen = false },
                    )

                    BookMetadataSheet(
                        book = metadataBook,
                        repository = repository,
                        customCategories = settings.shelfCustomCategories,
                        allLibraryTags = allLibraryTags,
                        noteCount = metadataNoteCount,
                        pendingSync = metadataBook?.let { it.syncToSource && it.linkedSourceUri != null } ?: false,
                        onCategoriesChange = { list ->
                            preferences.update { it.copy(shelfCustomCategories = list) }
                        },
                        onManageCategories = {
                            metadataSheetBook = null
                            shelfDisplayRequest = "filters"
                        },
                        onSaved = { metadataSheetBook = null },
                        onDismissRequest = { metadataSheetBook = null },
                    )

                    BookTocRuleSheet(
                        book = tocRuleSheetBook,
                        repository = repository,
                        tocRuleStore = tocRuleStore,
                        onApplied = { updated ->
                            tocRuleSheetBook = null
                            noticeDialog = "重分章完成" to "已按所选规则切分为 ${updated.chapterCount} 章，并已保留阅读进度。"
                        },
                        onDismissRequest = { tocRuleSheetBook = null },
                    )

                    BookExportSheet(
                        book = exportSheetBook,
                        onConfirm = { book, opts ->
                            exportSheetBook = null
                            pendingExportBook = book
                            pendingExportOptions = opts
                            val safeName = book.sourceName.ifBlank { "${book.title}.txt" }
                            exportLauncher.launch(safeName)
                        },
                        onDismissRequest = { exportSheetBook = null },
                    )

                    GlobalSearchSheet(
                        show = showGlobalSearch,
                        initialQuery = globalSearchInitQuery,
                        repository = repository,
                        hiddenGroupIds = privacyState.hiddenGroupIds,
                        includeHidden = showingHiddenGroups,
                        onJumpToHit = { bookId, chIdx, off ->
                            showGlobalSearch = false
                            openChapter = chIdx
                            openCharOffset = off
                            openBookId = bookId
                        },
                        onDismissRequest = { showGlobalSearch = false },
                    )

                    WifiTransferDialog(
                        show = showWifiDialog,
                        url = wifiUrl,
                        events = wifiEvents,
                        totalBooks = books.size,
                        totalFonts = customFonts.size,
                        error = wifiError,
                        onStart = {
                            wifiError = null
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                !WifiTransferNotification.canPostNotifications(context)
                            ) {
                                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            wifiServer.start().onFailure { wifiError = it.message ?: "无法启动局域网服务" }
                        },
                        onStop = { wifiServer.stop() },
                        onDismissRequest = { showWifiDialog = false },
                    )

                    ReadingStatsSheet(
                        show = showStatsSheet,
                        stats = statsSnapshot,
                        books = books,
                        onDismissRequest = { showStatsSheet = false },
                    )

                    OverlayDialog(
                        show = noticeDialog != null,
                        title = noticeDialog?.first.orEmpty(),
                        summary = noticeDialog?.second.orEmpty(),
                        onDismissRequest = { noticeDialog = null },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Button(onClick = { noticeDialog = null }) {
                                Text(text = "知道了")
                            }
                        }
                    }
                }
            }
                }
            }

            // 顶层锁屏覆层：先在 140ms 内迅速柔淡出并轻揭，露出底层磨砂聚焦与稳沉过渡
            AnimatedVisibility(
                visible = isAppLocked,
                enter = fadeIn(tween(140)),
                exit = fadeOut(tween(UnlockRevealSpec.LOCK_FADE_MS, easing = FastOutSlowInEasing)) +
                    scaleOut(
                        tween(UnlockRevealSpec.LOCK_EXIT_MS, easing = UnlockRevealSpec.SETTLE_EASING),
                        targetScale = UnlockRevealSpec.LOCK_EXIT_SCALE,
                    ) +
                    slideOutVertically(
                        tween(UnlockRevealSpec.LOCK_EXIT_MS, easing = UnlockRevealSpec.SETTLE_EASING),
                    ) { -lockExitSlidePx },
            ) {
                BackHandler(enabled = isAppLocked) {}
                AppLockScreen(
                    privacyStore = privacyStore,
                    onUnlocked = { isAppLocked = false },
                )
            }

            AnimatedVisibility(
                visible = !isAppLocked && unlockingHiddenGroups,
                enter = fadeIn(tween(160)),
                exit = fadeOut(tween(UnlockRevealSpec.LOCK_FADE_MS, easing = FastOutSlowInEasing)) +
                    scaleOut(
                        tween(UnlockRevealSpec.LOCK_EXIT_MS, easing = UnlockRevealSpec.SETTLE_EASING),
                        targetScale = UnlockRevealSpec.LOCK_EXIT_SCALE,
                    ) +
                    slideOutVertically(
                        tween(UnlockRevealSpec.LOCK_EXIT_MS, easing = UnlockRevealSpec.SETTLE_EASING),
                    ) { -lockExitSlidePx },
            ) {
                BackHandler(enabled = unlockingHiddenGroups) {
                    unlockingHiddenGroups = false
                }
                AppLockScreen(
                    privacyStore = privacyStore,
                    title = "查看隐藏分组",
                    subtitle = "验证身份以显示私密书架",
                    onUnlocked = {
                        unlockingHiddenGroups = false
                        showingHiddenGroups = true
                    },
                    onCancel = { unlockingHiddenGroups = false },
                )
            }
        }
    }
}
