package com.shuli.reader.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.UUID

enum class WifiTransferKind(val apiValue: String, val label: String) {
    Book("book", "小说"),
    Font("font", "字体"),
}

enum class WifiTransferStatus(val apiValue: String, val label: String) {
    Uploading("uploading", "传输中"),
    Success("success", "已入库"),
    Failed("failed", "失败"),
}

data class WifiTransferEvent(
    val id: String,
    val kind: WifiTransferKind,
    val name: String,
    val detail: String,
    val status: WifiTransferStatus,
    val sizeBytes: Long = 0L,
    val timestampMs: Long = System.currentTimeMillis(),
)

/**
 * 零依赖局域网 Wi-Fi 传书/传字体 HTTP 服务：
 * - `GET /` 返回重构后的双通道拖拽上传控制台；
 * - `GET /api/status` 返回手机端实时书架、字体库与传输记录 JSON；
 * - `POST /upload?kind=book|font&name=xxx` 严格校验类型并返回结构化 JSON，同步驱动手机端实时反馈。
 */
class WifiTransferServer(
    private val context: Context,
    private val repository: BookRepository,
    private val fontManager: CustomFontManager,
    private val mergeHardWraps: () -> Boolean,
) {
    private var serverJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val uploadSemaphore = Semaphore(2)
    @Volatile private var serverSocket: ServerSocket? = null

    private val _url = MutableStateFlow<String?>(null)
    val url: StateFlow<String?> = _url.asStateFlow()

    private val _events = MutableStateFlow<List<WifiTransferEvent>>(emptyList())
    val events: StateFlow<List<WifiTransferEvent>> = _events.asStateFlow()

    val isRunning: Boolean get() = _url.value != null

    fun start(port: Int = 8899): Result<String> = runCatching {
        stop()
        val ip = findLocalIpv4() ?: error("未检测到局域网 Wi-Fi IP，请确认手机已连接 Wi-Fi")
        val ss = runCatching { ServerSocket(port) }.getOrElse { ServerSocket(0) }
        serverSocket = ss
        val address = "http://$ip:${ss.localPort}"
        _url.value = address
        _events.value = emptyList()
        WifiTransferNotification.attach(this)
        refreshNotification()
        serverJob = scope.launch {
            while (!ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                launch {
                    handleClient(client)
                }
            }
        }
        address
    }

    fun stop() {
        serverJob?.cancel()
        serverJob = null
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        _url.value = null
        WifiTransferNotification.detachIfSame(this)
        WifiTransferNotification.cancel(context)
    }

    fun refreshNotification() {
        val activeUrl = _url.value ?: return
        val evs = _events.value
        val books = evs.count { it.kind == WifiTransferKind.Book && it.status == WifiTransferStatus.Success }
        val fonts = evs.count { it.kind == WifiTransferKind.Font && it.status == WifiTransferStatus.Success }
        WifiTransferNotification.showOrUpdate(context, activeUrl, books, fonts)
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 60_000
            val input = BufferedInputStream(sock.getInputStream())
            val output = sock.getOutputStream()

            val headerLine = readLineAscii(input) ?: return
            val parts = headerLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0]
            val path = parts[1]

            val headers = HashMap<String, String>()
            while (true) {
                val line = readLineAscii(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
            }

            if (method == "GET" && (path == "/" || path.startsWith("/?"))) {
                writeResponse(output, "200 OK", "text/html; charset=utf-8", HTML_BYTES)
                return
            }

            if (method == "GET" && path == "/shuli-logo.svg") {
                val svg = runCatching {
                    context.assets.open("web/shuli-logo.svg").use { it.readBytes() }
                }.getOrNull()
                if (svg != null) {
                    writeResponse(output, "200 OK", "image/svg+xml; charset=utf-8", svg)
                } else {
                    writeResponse(output, "404 Not Found", "text/plain; charset=utf-8", "Not Found".toByteArray(Charsets.UTF_8))
                }
                return
            }

            if (method == "GET" && path.startsWith("/api/status")) {
                val json = buildStatusJson(
                    books = repository.books.value,
                    fonts = fontManager.fonts.value,
                    events = _events.value,
                )
                writeResponse(output, "200 OK", "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8))
                return
            }

            if (method == "POST" && path.startsWith("/upload")) {
                uploadSemaphore.withPermit {
                    handleUpload(path, headers, input, output)
                }
                return
            }

            writeResponse(output, "404 Not Found", "text/plain; charset=utf-8", "Not Found".toByteArray(Charsets.UTF_8))
        }
    }

    private suspend fun handleUpload(
        path: String,
        headers: Map<String, String>,
        input: BufferedInputStream,
        output: java.io.OutputStream,
    ) {
        val contentLength = headers["content-length"]?.toLongOrNull() ?: 0L
        val rawName = extractQueryParam(path, "name") ?: "upload.txt"
        val safeName = (runCatching { URLDecoder.decode(rawName, "UTF-8") }.getOrDefault(rawName))
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .ifBlank { "upload.txt" }
        val requestedKind = extractQueryParam(path, "kind")?.lowercase()
        val isTxt = TxtImportRules.isTxtFileName(safeName)
        val isFont = TxtImportRules.isFontFileName(safeName)

        if (!isTxt && !isFont) {
            writeUploadJson(output, "400 Bad Request", ok = false, kind = "book", name = safeName, detail = "不支持的文件类型（仅支持 .txt / .ttf / .otf / .ttc）")
            return
        }
        val kind = if (isTxt) WifiTransferKind.Book else WifiTransferKind.Font
        if (requestedKind != null && requestedKind != kind.apiValue) {
            val expectedLabel = if (requestedKind == "book") "小说 (.txt)" else "字体 (.ttf/.otf/.ttc)"
            val msg = "类型不匹配：当前入口仅接收 $expectedLabel"
            writeUploadJson(output, "400 Bad Request", ok = false, kind = kind.apiValue, name = safeName, detail = msg)
            return
        }

        val maxLimit = if (kind == WifiTransferKind.Book) MAX_BOOK_UPLOAD_BYTES else MAX_FONT_UPLOAD_BYTES
        if (contentLength <= 0L || contentLength > maxLimit) {
            val limitLabel = if (kind == WifiTransferKind.Book) "200 MB" else "64 MB"
            writeUploadJson(output, "400 Bad Request", ok = false, kind = kind.apiValue, name = safeName, detail = "文件为空或超过 $limitLabel 上限")
            return
        }

        val eventId = UUID.randomUUID().toString().take(8)
        upsertEvent(
            WifiTransferEvent(
                id = eventId,
                kind = kind,
                name = safeName,
                detail = if (kind == WifiTransferKind.Book) "正在接收小说文件…" else "正在接收字体文件…",
                status = WifiTransferStatus.Uploading,
                sizeBytes = contentLength,
            ),
        )

        val ext = safeName.substringAfterLast('.', "").lowercase().filter { it in 'a'..'z' || it in '0'..'9' }.take(8).ifEmpty { "bin" }
        val tmp = File(context.cacheDir, "wifi_${System.nanoTime()}.$ext")
        try {
            var remaining = contentLength
            tmp.outputStream().use { dst ->
                val buf = ByteArray(64 * 1024)
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = input.read(buf, 0, toRead)
                    if (n <= 0) break
                    dst.write(buf, 0, n)
                    remaining -= n
                }
            }
            if (remaining != 0L) {
                val msg = "上传中断：文件不完整（缺少 $remaining 字节）"
                upsertEvent(
                    WifiTransferEvent(
                        id = eventId,
                        kind = kind,
                        name = safeName,
                        detail = msg,
                        status = WifiTransferStatus.Failed,
                        sizeBytes = contentLength,
                    ),
                )
                writeUploadJson(output, "400 Bad Request", ok = false, kind = kind.apiValue, name = safeName, detail = msg)
                return
            }

            if (kind == WifiTransferKind.Book) {
                repository.import(
                    uri = Uri.fromFile(tmp),
                    mergeHardWraps = mergeHardWraps(),
                    knownName = safeName,
                    knownSize = contentLength,
                ).fold(
                    onSuccess = { book ->
                        val detail = "已导入书架：${book.title}（${book.chapterCount} 章）"
                        upsertEvent(
                            WifiTransferEvent(
                                id = eventId,
                                kind = WifiTransferKind.Book,
                                name = book.title,
                                detail = "${book.chapterCount} 章 · ${book.charset}",
                                status = WifiTransferStatus.Success,
                                sizeBytes = contentLength,
                            ),
                        )
                        writeUploadJson(output, "200 OK", ok = true, kind = kind.apiValue, name = book.title, detail = detail)
                    },
                    onFailure = { err ->
                        val detail = err.message ?: "书籍解析失败"
                        upsertEvent(
                            WifiTransferEvent(
                                id = eventId,
                                kind = WifiTransferKind.Book,
                                name = safeName,
                                detail = detail,
                                status = WifiTransferStatus.Failed,
                                sizeBytes = contentLength,
                            ),
                        )
                        writeUploadJson(output, "400 Bad Request", ok = false, kind = kind.apiValue, name = safeName, detail = detail)
                    },
                )
            } else {
                fontManager.importFontFile(safeName, tmp).fold(
                    onSuccess = { font ->
                        val detail = "已导入字体：${font.displayName}"
                        upsertEvent(
                            WifiTransferEvent(
                                id = eventId,
                                kind = WifiTransferKind.Font,
                                name = font.displayName,
                                detail = "字重 ${font.detectedWeight} · 可在阅读排版中选用",
                                status = WifiTransferStatus.Success,
                                sizeBytes = contentLength,
                            ),
                        )
                        writeUploadJson(output, "200 OK", ok = true, kind = kind.apiValue, name = font.displayName, detail = detail)
                    },
                    onFailure = { err ->
                        val detail = err.message ?: "字体解析失败"
                        upsertEvent(
                            WifiTransferEvent(
                                id = eventId,
                                kind = WifiTransferKind.Font,
                                name = safeName,
                                detail = detail,
                                status = WifiTransferStatus.Failed,
                                sizeBytes = contentLength,
                            ),
                        )
                        writeUploadJson(output, "400 Bad Request", ok = false, kind = kind.apiValue, name = safeName, detail = detail)
                    },
                )
            }
        } finally {
            tmp.delete()
        }
    }

    private fun upsertEvent(event: WifiTransferEvent) {
        _events.update { current ->
            val rest = current.filterNot { it.id == event.id }
            (listOf(event) + rest).take(30)
        }
        refreshNotification()
    }

    private fun writeUploadJson(
        output: java.io.OutputStream,
        status: String,
        ok: Boolean,
        kind: String,
        name: String,
        detail: String,
    ) {
        val json = buildString {
            append("{\"ok\":").append(ok)
            append(",\"kind\":\"").append(escapeJson(kind)).append('"')
            append(",\"name\":\"").append(escapeJson(name)).append('"')
            append(",\"detail\":\"").append(escapeJson(detail)).append("\"}")
        }
        writeResponse(output, status, "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8))
    }

    private fun writeResponse(output: java.io.OutputStream, status: String, contentType: String, body: ByteArray) {
        val header = "HTTP/1.1 $status\r\nContent-Type: $contentType\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        output.write(header.toByteArray(Charsets.US_ASCII))
        output.write(body)
        output.flush()
    }

    private fun readLineAscii(input: BufferedInputStream): String? {
        val bos = ByteArrayOutputStream(64)
        var gotAny = false
        while (true) {
            val b = input.read()
            if (b < 0) return if (gotAny) bos.toString("US-ASCII") else null
            gotAny = true
            if (b == '\n'.code) break
            if (b != '\r'.code) bos.write(b)
            if (bos.size() > 8192) break
        }
        return bos.toString("US-ASCII")
    }

    private fun extractQueryParam(path: String, key: String): String? {
        val q = path.substringAfter('?', "")
        if (q.isEmpty()) return null
        return q.split('&').firstOrNull { it.startsWith("$key=") }?.substringAfter('=')
    }

    private fun findLocalIpv4(): String? = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
        for (intf in interfaces) {
            if (!intf.isUp || intf.isLoopback) continue
            for (addr in intf.inetAddresses) {
                if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                    return addr.hostAddress
                }
            }
        }
        null
    }.getOrNull()

    companion object {
        internal const val MAX_BOOK_UPLOAD_BYTES = 200L * 1024L * 1024L
        internal const val MAX_FONT_UPLOAD_BYTES = 64L * 1024L * 1024L
        private val HTML_BYTES: ByteArray = WifiTransferWebPage.HTML.toByteArray(Charsets.UTF_8)

        internal fun escapeJson(raw: String): String = buildString(raw.length + 8) {
            for (c in raw) {
                when (c) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
                }
            }
        }

        internal fun buildStatusJson(
            books: List<LocalBook>,
            fonts: List<CustomFontInfo>,
            events: List<WifiTransferEvent>,
        ): String {
            val sessionBooks = events.count { it.kind == WifiTransferKind.Book && it.status == WifiTransferStatus.Success }
            val sessionFonts = events.count { it.kind == WifiTransferKind.Font && it.status == WifiTransferStatus.Success }
            val sortedBooks = books.sortedByDescending { it.importedAt }.take(50)
            return buildString {
                append("{\"booksTotal\":").append(books.size)
                append(",\"fontsTotal\":").append(fonts.size)
                append(",\"sessionBooks\":").append(sessionBooks)
                append(",\"sessionFonts\":").append(sessionFonts)
                append(",\"books\":[")
                sortedBooks.forEachIndexed { i, b ->
                    if (i > 0) append(',')
                    append("{\"title\":\"").append(escapeJson(b.title))
                    append("\",\"chapters\":").append(b.chapterCount)
                    append(",\"charset\":\"").append(escapeJson(b.charset))
                    append("\",\"size\":").append(b.byteSize).append('}')
                }
                append("],\"fonts\":[")
                fonts.forEachIndexed { i, f ->
                    if (i > 0) append(',')
                    append("{\"name\":\"").append(escapeJson(f.displayName))
                    append("\",\"weight\":").append(f.detectedWeight).append('}')
                }
                append("],\"events\":[")
                events.forEachIndexed { i, e ->
                    if (i > 0) append(',')
                    append("{\"id\":\"").append(escapeJson(e.id))
                    append("\",\"kind\":\"").append(escapeJson(e.kind.apiValue))
                    append("\",\"name\":\"").append(escapeJson(e.name))
                    append("\",\"detail\":\"").append(escapeJson(e.detail))
                    append("\",\"status\":\"").append(escapeJson(e.status.apiValue))
                    append("\",\"size\":").append(e.sizeBytes)
                    append(",\"ts\":").append(e.timestampMs).append('}')
                }
                append("]}")
            }
        }
    }
}
