package com.shuli.reader.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shuli.reader.data.FileTxtExportSinkFactory
import com.shuli.reader.data.TxtExportNewline
import com.shuli.reader.data.TxtExportOptions
import com.shuli.reader.data.TxtExportResult
import com.shuli.reader.data.TxtExportStructure
import com.shuli.reader.data.TxtExportVersion
import com.shuli.reader.data.TxtExporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import reader.layout.TextContentFiles
import java.io.File

/** O01 device host state: runs real streaming exports over a real content file into real files. */
class TxtExportHostState(
    val contentFile: File,
    val revisionId: String,
    val structure: TxtExportStructure,
    val outDir: File,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var status by mutableStateOf("O01 idle")
        private set
    var renderTick by mutableStateOf(0L)
        private set
    var lastResult by mutableStateOf<TxtExportResult?>(null)
        private set
    var lastFile by mutableStateOf<File?>(null)
        private set

    fun export(
        version: TxtExportVersion,
        charset: String,
        newline: TxtExportNewline,
        fileName: String,
    ) {
        scope.launch {
            runCatching {
                val out = File(outDir, fileName)
                val result = TxtExporter.export(
                    snapshotFactory = { TextContentFiles.open(contentFile, revisionId) },
                    expectedRevisionId = revisionId,
                    structure = structure,
                    options = TxtExportOptions(
                        version = version,
                        charsetName = charset,
                        newline = newline,
                        windowChars = 23,
                    ),
                    sinkFactory = FileTxtExportSinkFactory(out),
                )
                lastResult = result
                lastFile = out
                "O01 $version ${newline.name} charset=${result.charsetUsed} fallback=${result.fallbackToUtf8} " +
                    "bytes=${result.bytesWritten} reads=${result.readCalls} file=${out.length()} " +
                    "virtual=${result.virtualHeadingsSkipped}"
            }.onSuccess {
                status = it
            }.onFailure {
                status = "O01 FAILED: ${it.message}"
            }
            renderTick++
        }
    }

    fun dispose() {
        scope.cancel()
    }
}

@Composable
fun TxtExportHost(state: TxtExportHostState, modifier: Modifier = Modifier) {
    state.renderTick
    val ink = Color(0xFF1F1F1F)
    Column(modifier.fillMaxSize().padding(12.dp)) {
        BasicText(
            text = state.status,
            style = TextStyle(fontSize = 10.sp, color = ink),
            modifier = Modifier.testTag("o01-status"),
        )
        Row(Modifier.fillMaxWidth()) {
            ExportAction("阅读版 LF", "o01-reading") {
                state.export(TxtExportVersion.READING, "UTF-8", TxtExportNewline.LF, "reading.txt")
            }
            ExportAction("原文 LF", "o01-original") {
                state.export(TxtExportVersion.ORIGINAL, "UTF-8", TxtExportNewline.LF, "original.txt")
            }
            ExportAction("原文 CRLF", "o01-original-crlf") {
                state.export(TxtExportVersion.ORIGINAL, "UTF-8", TxtExportNewline.CRLF, "original-crlf.txt")
            }
        }
        Row(Modifier.fillMaxWidth()) {
            ExportAction("阅读版 UTF-16LE", "o01-utf16") {
                state.export(TxtExportVersion.READING, "UTF-16LE", TxtExportNewline.LF, "reading-utf16.txt")
            }
            ExportAction("原文 ASCII", "o01-ascii") {
                state.export(TxtExportVersion.ORIGINAL, "US-ASCII", TxtExportNewline.LF, "original-ascii.txt")
            }
        }
    }
}

@Composable
private fun ExportAction(label: String, tag: String, onClick: () -> Unit) {
    BasicText(
        text = label,
        style = TextStyle(fontSize = 12.sp),
        modifier = Modifier
            .testTag(tag)
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(onClick = onClick)
            .padding(6.dp),
    )
}
