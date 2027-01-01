package com.shuli.reader.ui.pages

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iconkit.tabler.outline.Check
import com.iconkit.tabler.outline.ChevronRight
import com.iconkit.tabler.outline.Photo
import com.iconkit.tabler.outline.Plus
import com.iconkit.tabler.outline.Sparkles
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.iconkit.tabler.outline.Wand
import com.iconkit.tabler.outline.X
import com.shuli.reader.data.BookRepository
import com.shuli.reader.data.ExportOptions
import com.shuli.reader.data.LocalBook
import com.shuli.reader.data.SHELF_FILTER_CATALOG
import com.shuli.reader.data.ShelfCategoryMatcher
import com.shuli.reader.data.ShelfCustomCategory
import com.shuli.reader.ui.components.SegmentedControl
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val exportCharsetLabels = listOf("原编码", "UTF-8", "GB18030", "UTF-16LE")
private val exportCharsetValues = listOf<String?>(null, "UTF-8", "GB18030", "UTF-16LE")
private val exportLineLabels = listOf("跟随原书", "LF (\\n)", "CRLF (\\r\\n)")
private val exportLineValues = listOf<Boolean?>(null, false, true)

/** 精校 TXT 导出选项弹窗（编码 + 换行符）。 */
@Composable
fun BookExportSheet(
    book: LocalBook?,
    onConfirm: (LocalBook, ExportOptions) -> Unit,
    onDismissRequest: () -> Unit,
) {
    var charsetIdx by remember(book?.id) { mutableIntStateOf(0) }
    var lineIdx by remember(book?.id) { mutableIntStateOf(0) }

    OverlayBottomSheet(
        show = book != null,
        title = "导出精校 TXT",
        onDismissRequest = onDismissRequest,
    ) {
        if (book != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "导出应用内权威正文与全部修订记录（原书编码：${book.charset}）",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("文本编码", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    SegmentedControl(
                        options = exportCharsetLabels,
                        selectedIndex = charsetIdx,
                        onSelect = { charsetIdx = it },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("换行风格", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    SegmentedControl(
                        options = exportLineLabels,
                        selectedIndex = lineIdx,
                        onSelect = { lineIdx = it },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TextButton(text = "取消", onClick = onDismissRequest, modifier = Modifier.weight(1f))
                    TextButton(
                        text = "选择保存位置",
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = {
                            onConfirm(
                                book,
                                ExportOptions(
                                    charsetName = exportCharsetValues[charsetIdx],
                                    useCrlf = exportLineValues[lineIdx],
                                ),
                            )
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}
