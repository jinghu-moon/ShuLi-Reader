package com.shuli.reader.ui.pages

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.iconkit.tabler.outline.FileText
import com.iconkit.tabler.outline.Folder
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.iconkit.tabler.outline.Typography
import com.iconkit.tabler.outline.X
import com.shuli.reader.data.BatchImportSummary
import com.shuli.reader.data.BookRepository
import com.shuli.reader.data.CustomFontInfo
import com.shuli.reader.data.CustomFontManager
import com.shuli.reader.data.ImportCandidate
import com.shuli.reader.data.TxtImportRules
import com.shuli.reader.data.TxtImportScanner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val importMimeTypes = arrayOf("text/plain", "application/octet-stream")
private val fontMimeTypes = arrayOf(
    "font/*",
    "application/x-font-ttf",
    "application/x-font-otf",
    "application/font-sfnt",
    "application/octet-stream",
)

/**
 * 书籍导入抽屉：复用 [BatchImportDrawer] 完成 TXT 多选 / 文件夹递归扫描与批量导入。
 */
@Composable
fun ImportDrawer(
    show: Boolean,
    repository: BookRepository,
    mergeHardWraps: Boolean,
    existingTitles: Set<String>,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val scanner = remember(context) {
        TxtImportScanner(
            resolver = context.contentResolver,
            fileMatcher = TxtImportRules::isTxtFileName,
            defaultFallbackName = "未命名.txt",
        )
    }
    BatchImportDrawer(
        show = show,
        drawerTitle = "添加书籍",
        fileCardTitle = "TXT 文件",
        fileCardSummary = "多选本地 .txt",
        fileCardIcon = TablerOutlineIcons.FileText,
        fileTypeLabel = "TXT",
        mimeTypes = importMimeTypes,
        duplicateBadgeText = "已在书架",
        existingNames = existingTitles,
        scanner = scanner,
        onImportBatch = { chosen, onProgress ->
            val result = repository.importBatch(
                uris = chosen.map { it.uri },
                mergeHardWraps = mergeHardWraps,
                onProgress = onProgress,
            )
            BatchImportSummary(
                importedCount = result.imported.size,
                failed = result.failed,
                unitLabel = "本",
                successHint = "已加入书架",
            )
        },
        onDismissRequest = onDismissRequest,
    )
}

/**
 * 字体批量导入抽屉：直接复用 [BatchImportDrawer] 与 [TxtImportScanner]，
 * 支持多选 `.ttf / .otf / .ttc` 与递归扫描整个字体文件夹。
 */
@Composable
fun FontImportDrawer(
    show: Boolean,
    fontManager: CustomFontManager,
    existingNames: Set<String>,
    onImported: (List<CustomFontInfo>) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val scanner = remember(context) {
        TxtImportScanner(
            resolver = context.contentResolver,
            fileMatcher = TxtImportRules::isFontFileName,
            defaultFallbackName = "未命名.ttf",
        )
    }
    BatchImportDrawer(
        show = show,
        drawerTitle = "导入字体",
        fileCardTitle = "字体文件",
        fileCardSummary = "多选 .ttf/.otf/.ttc",
        fileCardIcon = TablerOutlineIcons.Typography,
        fileTypeLabel = "字体",
        mimeTypes = fontMimeTypes,
        duplicateBadgeText = "已导入",
        existingNames = existingNames,
        scanner = scanner,
        onImportBatch = { chosen, onProgress ->
            val (summary, imported) = fontManager.importBatch(
                candidates = chosen,
                onProgress = onProgress,
            )
            if (imported.isNotEmpty()) {
                onImported(imported)
            }
            summary
        },
        onDismissRequest = onDismissRequest,
    )
}

/**
 * 通用「一体化底部抽屉」：一层抽屉内完成多选文件 / 递归扫描文件夹 → 队列复核 → 批量导入。
 * UI 组件已拆分至 `ImportDrawerComponents.kt`。
 */
@Composable
private fun BatchImportDrawer(
    show: Boolean,
    drawerTitle: String,
    fileCardTitle: String,
    fileCardSummary: String,
    fileCardIcon: ImageVector,
    fileTypeLabel: String,
    mimeTypes: Array<String>,
    duplicateBadgeText: String,
    existingNames: Set<String>,
    scanner: TxtImportScanner,
    onImportBatch: suspend (
        chosen: List<ImportCandidate>,
        onProgress: suspend (done: Int, total: Int) -> Unit,
    ) -> BatchImportSummary,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var files by remember { mutableStateOf<List<ImportCandidate>>(emptyList()) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var scanMessage by remember { mutableStateOf<String?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var importProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var outcome by remember { mutableStateOf<BatchImportSummary?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }

    val duplicateKeys = remember(files, existingNames) {
        files.mapNotNullTo(HashSet()) { if (it.isDuplicate(existingNames)) it.uri.toString() else null }
    }
    val allSelected = files.isNotEmpty() && selected.size == files.size

    fun resetForScan() {
        files = emptyList()
        selected = emptySet()
        scanMessage = null
        errorText = null
    }

    LaunchedEffect(show) {
        if (show) {
            resetForScan()
            importing = false
            importProgress = null
            outcome = null
        }
    }

    fun loadFiles(uris: List<Uri>) {
        if (uris.isEmpty() || scanning || importing) return
        scanning = true
        resetForScan()
        scope.launch {
            try {
                val found = withContext(Dispatchers.IO) {
                    scanner.describeFiles(uris)
                }
                files = found
                selected = found
                    .filterNot { it.isDuplicate(existingNames) }
                    .map { it.uri.toString() }
                    .toSet()
                scanMessage = when {
                    found.isEmpty() -> "所选文件中没有 $fileTypeLabel 文件"
                    found.size < uris.size -> "已忽略 ${uris.size - found.size} 个非 $fileTypeLabel 文件，共 ${found.size} 个 $fileTypeLabel"
                    else -> "共 ${found.size} 个 $fileTypeLabel 文件，请勾选后导入"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                resetForScan()
                scanMessage = "读取文件失败：${e.message ?: "未知错误"}"
            } finally {
                scanning = false
            }
        }
    }

    fun scanFolder(treeUri: Uri) {
        if (scanning || importing) return
        scanning = true
        resetForScan()
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.takePersistableUriPermission(
                            treeUri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    } catch (_: Exception) {
                        // 某些 Provider 不支持持久化读权限，本次会话内的授权仍可用于扫描与导入
                    }
                    scanner.scanFolder(treeUri)
                }
                files = result.files
                selected = result.files
                    .filterNot { it.isDuplicate(existingNames) }
                    .map { it.uri.toString() }
                    .toSet()
                scanMessage = buildString {
                    if (result.files.isEmpty()) {
                        append("该文件夹中没有 $fileTypeLabel 文件")
                    } else {
                        append("共发现 ${result.files.size} 个 $fileTypeLabel 文件，请勾选后导入")
                    }
                    if (result.skippedFolders > 0) {
                        append("；有 ${result.skippedFolders} 个文件夹无法读取")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                resetForScan()
                scanMessage = "扫描文件夹失败：${e.message ?: "未知错误"}"
            } finally {
                scanning = false
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        loadFiles(uris)
    }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri != null) scanFolder(treeUri)
    }

    fun startImport() {
        if (importing || scanning) return
        val chosen = files.filter { it.uri.toString() in selected }
        if (chosen.isEmpty()) return
        importing = true
        errorText = null
        importProgress = 0 to chosen.size
        scope.launch {
            try {
                var lastEmitMs = 0L
                val result = onImportBatch(chosen) { done, total ->
                    val now = SystemClock.uptimeMillis()
                    if (total <= 10 || done >= total || now - lastEmitMs >= 50L) {
                        lastEmitMs = now
                        withContext(Dispatchers.Main) {
                            importProgress = done to total
                        }
                    }
                }
                val failedUris = result.failed.map { it.uri }.toSet()
                val succeeded = chosen.map { it.uri.toString() }.toSet() - failedUris
                if (succeeded.isNotEmpty()) {
                    files = files.filterNot { it.uri.toString() in succeeded }
                    selected = selected.filterNot { it in succeeded }.toSet()
                }
                outcome = result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorText = e.message ?: "导入过程中出现错误"
            } finally {
                importing = false
                importProgress = null
            }
        }
    }

    val currentOutcome = outcome
    OverlayBottomSheet(
        show = show,
        onDismissRequest = { if (!importing) onDismissRequest() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 20.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (currentOutcome != null) "导入结果" else drawerTitle,
                    style = MiuixTheme.textStyles.title3,
                    fontWeight = FontWeight.Bold,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                        .clickable(enabled = !importing) { onDismissRequest() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = TablerOutlineIcons.X,
                        contentDescription = "关闭导入",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            if (currentOutcome != null) {
                ImportResultView(
                    outcome = currentOutcome,
                    onContinue = { outcome = null },
                    onFinish = onDismissRequest,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ImportSourceCard(
                        title = fileCardTitle,
                        summary = fileCardSummary,
                        icon = fileCardIcon,
                        enabled = !scanning && !importing,
                        onClick = { filePicker.launch(mimeTypes) },
                        modifier = Modifier.weight(1f),
                    )
                    ImportSourceCard(
                        title = "扫描文件夹",
                        summary = "递归子目录",
                        icon = TablerOutlineIcons.Folder,
                        enabled = !scanning && !importing,
                        onClick = { folderPicker.launch(null) },
                        modifier = Modifier.weight(1f),
                    )
                }

                if (scanning) {
                    Spacer(modifier = Modifier.height(10.dp))
                    ScanBanner(text = "正在扫描文件…")
                }

                if (errorText != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    StatusBanner(text = errorText.orEmpty(), isError = true)
                }

                if (files.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "已选 ${selected.size} / ${files.size} 项",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.weight(1f),
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Text(
                                text = if (allSelected) "取消勾选" else "全选",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.clickable(enabled = !importing && !scanning) {
                                    selected = if (allSelected) {
                                        emptySet()
                                    } else {
                                        files.map { it.uri.toString() }.toSet()
                                    }
                                },
                            )
                            Text(
                                text = "清空",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.clickable(enabled = !importing && !scanning) {
                                    files = emptyList()
                                    selected = emptySet()
                                    scanMessage = null
                                },
                            )
                        }
                    }

                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = 1.dp,
                                color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.55f),
                                shape = RoundedCornerShape(16.dp),
                            )
                            .heightIn(max = 280.dp),
                        cornerRadius = 16.dp,
                        insideMargin = PaddingValues(0.dp),
                    ) {
                        LazyColumn(modifier = Modifier.fillMaxWidth()) {
                            itemsIndexed(
                                items = files,
                                key = { _, file -> file.uri.toString() },
                            ) { index, file ->
                                val key = file.uri.toString()
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    ImportQueueRow(
                                        file = file,
                                        checked = key in selected,
                                        enabled = !importing && !scanning,
                                        isDuplicate = key in duplicateKeys,
                                        duplicateBadgeText = duplicateBadgeText,
                                        onToggle = {
                                            selected = if (key in selected) selected - key else selected + key
                                        },
                                        onRemove = {
                                            files = files.filterNot { it.uri.toString() == key }
                                            selected = selected - key
                                        },
                                    )
                                    if (index < files.lastIndex) {
                                        HorizontalDivider(
                                            thickness = 0.5.dp,
                                            color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.55f),
                                            modifier = Modifier.padding(horizontal = 12.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = { startImport() },
                        enabled = selected.isNotEmpty() && !scanning && !importing,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .clip(CircleShape),
                    ) {
                        val label = if (importing) {
                            val done = importProgress?.first ?: 0
                            val total = importProgress?.second ?: selected.size
                            "正在导入 ${minOf(done + 1, total)} / $total…"
                        } else {
                            "导入所选 (${selected.size})"
                        }
                        Text(
                            text = label,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                } else if (!scanning) {
                    scanMessage?.let { message ->
                        Spacer(modifier = Modifier.height(10.dp))
                        StatusBanner(text = message)
                    }
                }
            }
        }
    }
}
