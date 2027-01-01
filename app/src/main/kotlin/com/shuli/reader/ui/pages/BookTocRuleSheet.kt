package com.shuli.reader.ui.pages

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.iconkit.tabler.outline.Check
import com.iconkit.tabler.outline.Plus
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.iconkit.tabler.outline.Trash
import com.shuli.reader.data.BookRepository
import com.shuli.reader.data.LocalBook
import com.shuli.reader.data.TocPreviewResult
import com.shuli.reader.data.TocRuleStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import reader.layout.TocRule
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 单书目录规则选择、实时命中预览、自定义正则与 Legado `txtTocRule.json` 导入弹窗。
 */
@Composable
fun BookTocRuleSheet(
    book: LocalBook?,
    repository: BookRepository,
    tocRuleStore: TocRuleStore,
    onApplied: (LocalBook) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val userRules by tocRuleStore.userRules.collectAsState()
    val allRules = remember(userRules) { TocRuleStore.BUILTIN_RULES + userRules }

    var selectedRuleId by remember(book?.id) {
        mutableStateOf(book?.tocRuleId ?: TocRuleStore.BUILTIN_RULES.first().id)
    }
    var preview by remember(book?.id) { mutableStateOf<TocPreviewResult?>(null) }
    var previewLoading by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var requireSingleLine by remember(book?.id) { mutableStateOf(true) }
    var maxTitleLength by remember(book?.id) { mutableIntStateOf(36) }

    val selectedRule = remember(allRules, selectedRuleId) {
        allRules.firstOrNull { it.id == selectedRuleId }
    }

    val importJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val json = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: error("无法读取规则文件")
                    tocRuleStore.importLegadoJson(json).getOrThrow()
                }
            }
            statusMsg = result.fold(
                onSuccess = { count -> if (count > 0) "已导入 $count 条规则" else "规则已存在，无需重复导入" },
                onFailure = { err -> err.message ?: "规则 JSON 解析失败" },
            )
        }
    }

    LaunchedEffect(book?.id, selectedRule?.rule, requireSingleLine, maxTitleLength) {
        val targetBook = book ?: return@LaunchedEffect
        val rule = selectedRule ?: return@LaunchedEffect
        previewLoading = true
        preview = withContext(Dispatchers.IO) {
            val cf = repository.openBook(targetBook) ?: return@withContext null
            TocRuleStore.previewOnChapterFile(
                chapterFile = cf,
                regex = rule.rule,
                requireSingleLine = requireSingleLine,
                maxTitleLength = maxTitleLength,
            )
        }
        previewLoading = false
    }

    OverlayBottomSheet(
        show = book != null,
        title = "目录规则与重分章",
        onDismissRequest = { if (!applying) onDismissRequest() },
    ) {
        if (book != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 顶部预览摘要卡
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 16.dp,
                    insideMargin = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = when {
                                previewLoading -> "正在扫描样章预览…"
                                preview == null -> "暂无法读取章节缓存"
                                preview!!.invalidRegex -> "正则表达式无效"
                                else -> "预计命中 ${preview!!.matchCount} 章（扫描前 ${preview!!.scannedLines} 行）"
                            },
                            style = MiuixTheme.textStyles.body2,
                            fontWeight = FontWeight.SemiBold,
                            color = if (preview?.invalidRegex == true) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.primary,
                        )
                        val hits = preview?.sampleHits.orEmpty()
                        if (hits.isNotEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                hits.take(4).forEach { hit ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = "行 ${hit.lineNumber}",
                                            style = MiuixTheme.textStyles.footnote2,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        )
                                        Text(
                                            text = hit.title,
                                            style = MiuixTheme.textStyles.footnote2,
                                            color = MiuixTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        }
                        if (statusMsg != null) {
                            Text(
                                text = statusMsg!!,
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                // 过滤条件：标题独占一行 + 最长字数
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 16.dp,
                    insideMargin = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { requireSingleLine = !requireSingleLine },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "标题独占一行",
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = requireSingleLine,
                                onCheckedChange = { requireSingleLine = it },
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "标题最长",
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            listOf(24, 36, 48, 60).forEach { limit ->
                                val active = maxTitleLength == limit
                                Text(
                                    text = "${limit}字",
                                    style = MiuixTheme.textStyles.footnote2,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (active) MiuixTheme.colorScheme.tertiaryContainer else MiuixTheme.colorScheme.surfaceContainerHigh)
                                        .clickable { maxTitleLength = limit }
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }

                // 规则列表
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp),
                    cornerRadius = 16.dp,
                    insideMargin = PaddingValues(0.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        allRules.forEachIndexed { idx, rule ->
                            val isSelected = rule.id == selectedRuleId
                            val isCustom = rule.id !in TocRuleStore.BUILTIN_RULES.map { it.id }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedRuleId = rule.id }
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = rule.name,
                                        style = MiuixTheme.textStyles.body2,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isSelected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val sub = rule.example.ifBlank { rule.rule.ifBlank { "按字数自动分章" } }
                                    Text(
                                        text = sub,
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (isCustom) {
                                    IconButton(
                                        onClick = {
                                            tocRuleStore.deleteUserRule(rule.id)
                                            if (selectedRuleId == rule.id) {
                                                selectedRuleId = TocRuleStore.BUILTIN_RULES.first().id
                                            }
                                        },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            imageVector = TablerOutlineIcons.Trash,
                                            contentDescription = "删除规则",
                                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                                if (isSelected) {
                                    Spacer(Modifier.width(4.dp))
                                    Icon(
                                        imageVector = TablerOutlineIcons.Check,
                                        contentDescription = "已选中",
                                        tint = MiuixTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            if (idx != allRules.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 14.dp),
                                    color = MiuixTheme.colorScheme.dividerLine,
                                )
                            }
                        }
                    }
                }

                // 操作区：导入 JSON + 新建自定义正则
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(
                        text = "导入规则 JSON",
                        onClick = { importJsonLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        text = "新建正则",
                        onClick = { showAddDialog = true },
                        modifier = Modifier.weight(1f),
                    )
                }

                // 主操作：应用并重分章
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TextButton(
                        text = "取消",
                        onClick = onDismissRequest,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        text = if (applying) "重分章中…" else "应用并重分章",
                        enabled = !applying && selectedRule != null && preview?.invalidRegex != true,
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = {
                            val rule = selectedRule ?: return@TextButton
                            applying = true
                            statusMsg = null
                            scope.launch {
                                repository.resegmentBook(book.id, rule)
                                    .onSuccess { updated ->
                                        applying = false
                                        onApplied(updated)
                                    }
                                    .onFailure { err ->
                                        applying = false
                                        statusMsg = err.message ?: "重分章失败"
                                    }
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        AddCustomTocRuleDialog(
            onSave = { name, regex ->
                tocRuleStore.addCustomRule(name, regex)
                    .onSuccess { created ->
                        selectedRuleId = created.id
                        statusMsg = "已新增规则「${created.name}」"
                        showAddDialog = false
                    }
                    .onFailure { err ->
                        statusMsg = err.message ?: "规则无效"
                    }
            },
            onDismissRequest = { showAddDialog = false },
        )
    }
}

@Composable
private fun AddCustomTocRuleDialog(
    onSave: (name: String, regex: String) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val nameState = rememberTextFieldState()
    val regexState = rememberTextFieldState("""^[　\s]*第[0-9零一二三四五六七八九十百千万]+章.*$""")
    val regexStr = regexState.text.toString()
    val canSave = remember(regexStr) {
        regexStr.isNotBlank() && TocRuleStore.isValidRegex(regexStr)
    }

    OverlayDialog(
        show = true,
        title = "新增目录正则",
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CompactFieldBox(label = "规则名称") {
                BasicTextField(
                    state = nameState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle = MiuixTheme.textStyles.body2.copy(color = MiuixTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            CompactFieldBox(label = "正则表达式（MULTILINE）") {
                BasicTextField(
                    state = regexState,
                    lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2, maxHeightInLines = 4),
                    textStyle = MiuixTheme.textStyles.footnote1.copy(color = MiuixTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (!canSave) {
                Text(
                    text = "请输入合法的正则表达式",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(text = "取消", onClick = onDismissRequest, modifier = Modifier.weight(1f))
                TextButton(
                    text = "保存",
                    enabled = canSave,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = { onSave(nameState.text.toString(), regexState.text.toString()) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
internal fun CompactFieldBox(
    label: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer)
                .border(0.75.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            content()
        }
    }
}
