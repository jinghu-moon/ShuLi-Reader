package com.shuli.reader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.iconkit.tabler.outline.ChevronLeft
import com.iconkit.tabler.outline.ChevronRight
import com.iconkit.tabler.outline.PlayerPause
import com.iconkit.tabler.outline.PlayerPlay
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.iconkit.tabler.outline.Trash
import com.iconkit.tabler.outline.X
import com.shuli.reader.data.CleanupRule
import com.shuli.reader.data.CleanupRuleStore
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale

/** 正文净化规则面板：可启停正则/文本规则，新增规则，一键批量净化并记录可回滚 Diff。 */
@Composable
internal fun CleanupRulesSheet(
    show: Boolean,
    ruleStore: CleanupRuleStore,
    rules: List<CleanupRule>,
    previewChapterText: String?,
    onApplyRules: (List<CleanupRule>) -> Unit,
    onDismissRequest: () -> Unit,
) {
    var showAddDialog by remember { mutableStateOf(false) }
    val hitCounts by produceState<Map<String, Int>>(initialValue = emptyMap(), show, previewChapterText, rules) {
        value = if (!show || previewChapterText == null) {
            emptyMap()
        } else {
            withContext(Dispatchers.Default) {
                buildMap(rules.size) {
                    for (rule in rules) {
                        val compiled = CleanupRuleStore.compileRule(rule)
                        if (compiled != null) {
                            put(rule.id, compiled.countMatches(previewChapterText))
                        }
                    }
                }
            }
        }
    }

    OverlayBottomSheet(
        show = show,
        title = "净化规则",
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 300.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rules.forEach { rule ->
                    val chHits = hitCounts[rule.id] ?: 0
                    CompactCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = rule.name,
                                        style = MiuixTheme.textStyles.body2,
                                        fontWeight = FontWeight.Medium,
                                        color = MiuixTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (rule.isRegex) {
                                        Text(
                                            text = "正则",
                                            style = MiuixTheme.textStyles.footnote2,
                                            color = MiuixTheme.colorScheme.primary,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(MiuixTheme.colorScheme.tertiaryContainer)
                                                .padding(horizontal = 4.dp, vertical = 1.dp),
                                        )
                                    }
                                    if (chHits > 0) {
                                        Text(
                                            text = "本章 $chHits",
                                            style = MiuixTheme.textStyles.footnote2,
                                            color = MiuixTheme.colorScheme.primary,
                                        )
                                    }
                                }
                                Text(
                                    text = "${rule.pattern} → ${rule.replacement.ifEmpty { "(删除)" }}",
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (!rule.id.startsWith("builtin_")) {
                                Icon(
                                    imageVector = TablerOutlineIcons.Trash,
                                    contentDescription = "删除规则",
                                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clickable { ruleStore.delete(rule.id) },
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            Switch(
                                checked = rule.enabled,
                                onCheckedChange = { ruleStore.toggleEnabled(rule.id) },
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    text = "+ 新增规则",
                    onClick = { showAddDialog = true },
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = { onApplyRules(rules) },
                    enabled = rules.any { it.enabled },
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1.4f),
                ) {
                    Text(text = "一键净化全书", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    AddCleanupRuleDialog(
        show = showAddDialog,
        onSave = { name, pattern, replacement, isRegex ->
            ruleStore.createNew(name, pattern, replacement, isRegex)
            showAddDialog = false
        },
        onDismissRequest = { showAddDialog = false },
    )
}

@Composable
private fun AddCleanupRuleDialog(
    show: Boolean,
    onSave: (name: String, pattern: String, replacement: String, isRegex: Boolean) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val nameState = rememberTextFieldState("")
    val patternState = rememberTextFieldState("")
    val replacementState = rememberTextFieldState("")
    var isRegex by remember { mutableStateOf(false) }
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f

    OverlayDialog(
        show = show,
        title = "新增净化规则",
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            RuleInputBox(nameState, "规则名称（可选）", isDark)
            RuleInputBox(patternState, "查找内容或正则表达式", isDark)
            RuleInputBox(replacementState, "替换为（留空即删除）", isDark)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "使用正则表达式",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = isRegex, onCheckedChange = { isRegex = it })
            }
            val p = patternState.text.toString()
            val valid = remember(p, isRegex) {
                p.isNotEmpty() && (!isRegex || runCatching { Regex(p) }.isSuccess)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(text = "取消", onClick = onDismissRequest, modifier = Modifier.weight(1f))
                TextButton(
                    text = "保存",
                    enabled = valid,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = { onSave(nameState.text.toString(), p, replacementState.text.toString(), isRegex) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun RuleInputBox(
    state: androidx.compose.foundation.text.input.TextFieldState,
    placeholder: String,
    isDark: Boolean,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFFF2F2F4))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        BasicTextField(
            state = state,
            lineLimits = TextFieldLineLimits.SingleLine,
            textStyle = MiuixTheme.textStyles.body2.copy(color = MiuixTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
            modifier = Modifier.fillMaxWidth(),
            decorator = { inner ->
                if (state.text.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                inner()
            },
        )
    }
}

/** 底部悬浮 TTS 听书迷你控制条。 */
@Composable
internal fun TtsMiniBar(
    state: TtsUiState,
    palette: ReaderPalette,
    onPrev: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onCycleRate: () -> Unit,
    onCycleSleep: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (palette.isDark) Color(0xEE23252A) else Color(0xF5FFFFFF)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .shadow(10.dp, RoundedCornerShape(18.dp))
            .clip(RoundedCornerShape(18.dp))
            .background(bg)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = TablerOutlineIcons.ChevronLeft,
            contentDescription = "上一句",
            tint = palette.content,
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .clickable(onClick = onPrev)
                .padding(6.dp),
        )
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(MiuixTheme.colorScheme.primary)
                .clickable(onClick = onTogglePlay),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (state.playing) TablerOutlineIcons.PlayerPause else TablerOutlineIcons.PlayerPlay,
                contentDescription = if (state.playing) "暂停" else "继续",
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
        }
        Icon(
            imageVector = TablerOutlineIcons.ChevronRight,
            contentDescription = "下一句",
            tint = palette.content,
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .clickable(onClick = onNext)
                .padding(6.dp),
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = String.format(Locale.ROOT, "%.1f×", state.speechRate),
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.Medium,
            color = palette.content,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(palette.secondary.copy(alpha = 0.14f))
                .clickable(onClick = onCycleRate)
                .padding(horizontal = 8.dp, vertical = 5.dp),
        )
        Text(
            text = if (state.sleepMinutesRemaining > 0) "${state.sleepMinutesRemaining}分" else "定时",
            style = MiuixTheme.textStyles.footnote1,
            color = if (state.sleepMinutesRemaining > 0) MiuixTheme.colorScheme.primary else palette.secondary,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(palette.secondary.copy(alpha = 0.14f))
                .clickable(onClick = onCycleSleep)
                .padding(horizontal = 8.dp, vertical = 5.dp),
        )
        Icon(
            imageVector = TablerOutlineIcons.X,
            contentDescription = "退出听书",
            tint = palette.secondary,
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .clickable(onClick = onStop)
                .padding(5.dp),
        )
    }
}
