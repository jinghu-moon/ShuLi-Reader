package com.shuli.reader.data

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

data class CustomFontInfo(
    val id: String,
    val displayName: String,
    val fileName: String,
    val familyKey: String = CustomFontManager.inferFamilyKey(displayName),
    val detectedWeight: Int = CustomFontManager.inferWeight(displayName),
) {
    val fontId: String get() = CustomFontManager.customFontId(id)
}

/** 同家族聚合后的字体族（多字重文件自动归并，切换字重时直选真实字重文件）。 */
data class CustomFontFamilyGroup(
    val familyKey: String,
    val displayName: String,
    val variants: List<CustomFontInfo>,
) {
    val primaryFontId: String get() = variants.minByOrNull { abs(it.detectedWeight - 400) }?.fontId ?: variants.first().fontId
    val variantCount: Int get() = variants.size
}

/**
 * 本地自定义字体管理（支持 `.ttf` / `.otf` / `.ttc`）：
 * - 统一复制到 App 私有目录 `filesDir/fonts/`，按 SHA-256 去重；
 * - 按文件名/字重后缀自动归并同家族多字重变体（如 Regular / Medium / Bold），
 *   `resolveTypeface(fontId, weight)` 优先匹配最接近真实字重文件，减少系统伪粗体。
 */
class CustomFontManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val fontsDir: File = File(appContext.filesDir, FONTS_DIR).apply { mkdirs() }

    private val mutationLock = Any()
    private val typefaceCache = ConcurrentHashMap<String, Typeface>()
    private val weightedCache = ConcurrentHashMap<String, Typeface>()

    private val _fonts = MutableStateFlow(loadFonts())
    val fonts: StateFlow<List<CustomFontInfo>> = _fonts.asStateFlow()

    @Volatile private var familyIndex: Map<String, List<CustomFontInfo>> = buildFamilyIndex(_fonts.value)
    @Volatile private var byIdIndex: Map<String, CustomFontInfo> = _fonts.value.associateBy { it.id }

    private fun updateFontsLocked(next: List<CustomFontInfo>) {
        familyIndex = buildFamilyIndex(next)
        byIdIndex = next.associateBy { it.id }
        saveFonts(next)
        _fonts.value = next
    }

    private fun buildFamilyIndex(list: List<CustomFontInfo>): Map<String, List<CustomFontInfo>> {
        val map = HashMap<String, MutableList<CustomFontInfo>>()
        for (item in list) {
            map.getOrPut(item.familyKey) { ArrayList() }.add(item)
        }
        return map
    }

    /** 返回按家族聚合后的字体列表（保留导入顺序）。 */
    fun familyGroups(list: List<CustomFontInfo> = _fonts.value): List<CustomFontFamilyGroup> {
        val grouped = LinkedHashMap<String, MutableList<CustomFontInfo>>()
        for (info in list) {
            val key = info.familyKey.ifBlank { inferFamilyKey(info.displayName) }
            grouped.getOrPut(key) { ArrayList() }.add(info)
        }
        return grouped.entries.map { (key, variants) ->
            val sorted = variants.sortedBy { it.detectedWeight }
            val rep = sorted.firstOrNull { it.detectedWeight == 400 } ?: sorted.first()
            val label = cleanFamilyDisplayName(rep.displayName)
            CustomFontFamilyGroup(
                familyKey = key,
                displayName = label,
                variants = sorted,
            )
        }
    }

    suspend fun importFont(uri: Uri): Result<CustomFontInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val rawName = queryDisplayName(uri) ?: "自定义字体.ttf"
            importFromStream(rawName) {
                appContext.contentResolver.openInputStream(uri) ?: error("无法读取所选字体文件")
            }
        }
    }

    /** 供局域网 Wi-Fi 传书或备份恢复直接导入字节流。 */
    suspend fun importFontFile(rawName: String, sourceFile: File): Result<CustomFontInfo> = withContext(Dispatchers.IO) {
        runCatching {
            importFromStream(rawName) { sourceFile.inputStream() }
        }
    }

    private fun importFromStream(rawName: String, openInput: () -> java.io.InputStream): CustomFontInfo {
        val ext = resolveExtension(rawName)
        val tempFile = File(fontsDir, ".import_${System.nanoTime()}.$ext")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var totalBytes = 0L
            val header = ByteArray(4)
            var headerRead = 0

            openInput().use { src ->
                tempFile.outputStream().buffered().use { dst ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val read = src.read(buf)
                        if (read <= 0) break
                        if (headerRead < 4) {
                            val take = minOf(4 - headerRead, read)
                            System.arraycopy(buf, 0, header, headerRead, take)
                            headerRead += take
                        }
                        totalBytes += read
                        if (totalBytes > MAX_FONT_BYTES) {
                            error("字体文件超过 64 MB 上限")
                        }
                        digest.update(buf, 0, read)
                        dst.write(buf, 0, read)
                    }
                }
            }

            if (headerRead < 4 || !isValidFontHeader(header)) {
                error("不支持的字体格式，请选择有效的 .ttf / .otf / .ttc 文件")
            }

            val probe = runCatching { Typeface.createFromFile(tempFile) }.getOrNull()
                ?: error("字体文件已损坏或无法解析")
            if (probe === Typeface.DEFAULT) {
                error("无法加载该字体，请确认文件未损坏")
            }

            synchronized(mutationLock) {
                val hashId = digest.digest().take(8).joinToString("") { "%02x".format(it) }
                val existing = _fonts.value.firstOrNull { it.id == hashId }
                if (existing != null) {
                    return existing
                }

                val fileName = "$hashId.$ext"
                val finalFile = File(fontsDir, fileName)
                if (!tempFile.renameTo(finalFile)) {
                    tempFile.copyTo(finalFile, overwrite = true)
                    tempFile.delete()
                }
                typefaceCache[hashId] = probe
                weightedCache.keys.removeAll { it.startsWith("$hashId@") }

                val cleaned = cleanDisplayName(rawName)
                val info = CustomFontInfo(
                    id = hashId,
                    displayName = cleaned,
                    fileName = fileName,
                    familyKey = inferFamilyKey(cleaned),
                    detectedWeight = inferWeight(cleaned),
                )
                updateFontsLocked(_fonts.value + info)
                return info
            }
        } finally {
            if (tempFile.exists()) tempFile.delete()
        }
    }

    /** 批量导入多个字体文件；逐个校验并报告进度，单个失败不中断其余文件。 */
    suspend fun importBatch(
        candidates: List<ImportCandidate>,
        onProgress: suspend (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Pair<BatchImportSummary, List<CustomFontInfo>> = withContext(Dispatchers.IO) {
        val imported = ArrayList<CustomFontInfo>()
        val failed = ArrayList<ImportFailure>()
        val total = candidates.size
        candidates.forEachIndexed { index, item ->
            onProgress(index, total)
            importFont(item.uri).onSuccess { info ->
                imported.add(info)
            }.onFailure { err ->
                failed.add(
                    ImportFailure(
                        uri = item.uri.toString(),
                        name = item.name,
                        message = err.message ?: "无法导入字体",
                    ),
                )
            }
        }
        onProgress(total, total)
        val summary = BatchImportSummary(
            importedCount = imported.size,
            failed = failed,
            unitLabel = "款字体",
            successHint = "已加入字体列表",
        )
        summary to imported
    }

    fun deleteFont(id: String): Boolean = synchronized(mutationLock) {
        val current = _fonts.value
        val target = current.firstOrNull { it.id == id } ?: return@synchronized false
        typefaceCache.remove(id)
        weightedCache.keys.removeAll { it.startsWith("$id@") }
        File(fontsDir, target.fileName).delete()
        updateFontsLocked(current.filterNot { it.id == id })
        true
    }

    /** 删除整个字体家族（含全部已合并字重文件）。 */
    fun deleteFamily(familyKey: String): List<String> = synchronized(mutationLock) {
        val current = _fonts.value
        val toRemove = current.filter { it.familyKey == familyKey }
        if (toRemove.isEmpty()) return@synchronized emptyList()
        val removedIds = ArrayList<String>(toRemove.size)
        for (item in toRemove) {
            typefaceCache.remove(item.id)
            weightedCache.keys.removeAll { it.startsWith("${item.id}@") }
            File(fontsDir, item.fileName).delete()
            removedIds.add(item.fontId)
        }
        updateFontsLocked(current.filterNot { it.familyKey == familyKey })
        removedIds
    }

    /** 重命名已导入自定义字体或整个字体家族。 */
    fun renameFont(id: String, newName: String): Boolean = synchronized(mutationLock) {
        val cleaned = sanitizeCustomName(newName) ?: return@synchronized false
        val current = _fonts.value
        val idx = current.indexOfFirst { it.id == id }
        if (idx < 0) return@synchronized false
        val targetFamily = current[idx].familyKey
        val newFamilyKey = inferFamilyKey(cleaned)
        val updated = current.map { item ->
            if (item.familyKey == targetFamily) {
                item.copy(displayName = cleaned, familyKey = newFamilyKey)
            } else {
                item
            }
        }
        updateFontsLocked(updated)
        true
    }

    /**
     * 解析指定字体与目标字重的 Typeface：
     * 使用预建家族索引与原子 `computeIfAbsent` 缓存，优先直选最接近的真实字重文件。
     */
    fun resolveTypeface(fontId: String, weight: Int = ReaderSettings.DEFAULT_BODY_FONT_WEIGHT): Typeface {
        val w = ReaderSettings.normalizeFontWeight(weight)
        val builtin = ReaderFontFamily.fromId(fontId)
        if (builtin != null) return builtin.toTypeface(w)

        val customId = extractCustomId(fontId) ?: return ReaderFontFamily.Default.toTypeface(w)
        val anchor = byIdIndex[customId] ?: return ReaderFontFamily.Default.toTypeface(w)
        val siblings = familyIndex[anchor.familyKey] ?: listOf(anchor)
        val best = pickClosestVariant(siblings, w) ?: anchor

        val base = typefaceCache.computeIfAbsent(best.id) {
            val file = File(fontsDir, best.fileName)
            if (!file.exists()) ReaderFontFamily.Default.toTypeface(ReaderSettings.DEFAULT_BODY_FONT_WEIGHT)
            else runCatching { Typeface.createFromFile(file) }.getOrNull()
                ?: ReaderFontFamily.Default.toTypeface(ReaderSettings.DEFAULT_BODY_FONT_WEIGHT)
        }
        if (abs(best.detectedWeight - w) <= 50) return base
        return weightedCache.computeIfAbsent("${best.id}@$w") { applyFontWeight(base, w) }
    }

    fun displayLabel(fontId: String): String {
        ReaderFontFamily.fromId(fontId)?.let { return it.label }
        val customId = extractCustomId(fontId) ?: return ReaderFontFamily.Default.label
        val info = byIdIndex[customId] ?: return ReaderFontFamily.Default.label
        return cleanFamilyDisplayName(info.displayName)
    }

    /** 恢复备份后重新从磁盘/SharedPreferences 加载字体表。 */
    fun reload() = synchronized(mutationLock) {
        typefaceCache.clear()
        weightedCache.clear()
        val loaded = loadFonts()
        familyIndex = buildFamilyIndex(loaded)
        byIdIndex = loaded.associateBy { it.id }
        _fonts.value = loaded
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()

    private fun loadFonts(): List<CustomFontInfo> {
        val raw = prefs.getString(KEY_FONTS_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val id = obj.optString("id")
                    val name = obj.optString("displayName").ifBlank { id }
                    val fileName = obj.optString("fileName")
                    if (id.isNotEmpty() && fileName.isNotEmpty() && File(fontsDir, fileName).exists()) {
                        val fam = obj.optString("familyKey").ifBlank { inferFamilyKey(name) }
                        val w = obj.optInt("detectedWeight", inferWeight(name))
                        add(
                            CustomFontInfo(
                                id = id,
                                displayName = name,
                                fileName = fileName,
                                familyKey = fam,
                                detectedWeight = ReaderSettings.normalizeFontWeight(w),
                            ),
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveFonts(list: List<CustomFontInfo>) {
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("displayName", item.displayName)
                    put("fileName", item.fileName)
                    put("familyKey", item.familyKey)
                    put("detectedWeight", item.detectedWeight)
                },
            )
        }
        prefs.edit().putString(KEY_FONTS_JSON, arr.toString()).apply()
    }

    companion object {
        const val CUSTOM_PREFIX = "custom:"
        const val PREFS_NAME = "custom_fonts_v1"
        private const val KEY_FONTS_JSON = "fonts_json"
        private const val FONTS_DIR = "fonts"
        private const val MAX_FONT_BYTES = 64L * 1024L * 1024L

        private val WEIGHT_SUFFIX_REGEX = Regex(
            """[-_\s]?(extralight|ultralight|semibold|demibold|extrabold|ultrabold|regular|normal|medium|heavy|black|light|thin|bold|book|text|w[1-9])$""",
            RegexOption.IGNORE_CASE,
        )
        private val FAMILY_SEP_REGEX = Regex("""[-_\s]+""")

        fun customFontId(id: String): String = "$CUSTOM_PREFIX$id"

        fun isCustomFontId(fontId: String): Boolean = fontId.startsWith(CUSTOM_PREFIX)

        fun extractCustomId(fontId: String): String? =
            if (fontId.startsWith(CUSTOM_PREFIX)) fontId.removePrefix(CUSTOM_PREFIX).takeIf { it.isNotEmpty() } else null

        internal fun resolveExtension(rawName: String): String {
            val ext = rawName.substringAfterLast('.', "").lowercase()
            return if (ext == "otf" || ext == "ttc" || ext == "ttf") ext else "ttf"
        }

        internal fun cleanDisplayName(rawName: String): String =
            sanitizeCustomName(rawName.substringBeforeLast('.')) ?: "自定义字体"

        internal fun sanitizeCustomName(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            return trimmed.take(32)
        }

        /** 从文件名推断字体家族显示名（剥离 Regular/Medium/Bold 等字重后缀）。 */
        internal fun cleanFamilyDisplayName(displayName: String): String {
            val base = displayName.substringBeforeLast('.').trim()
            val stripped = WEIGHT_SUFFIX_REGEX.replace(base, "").trimEnd('-', '_', ' ')
            return stripped.ifBlank { base }.ifBlank { "自定义字体" }
        }

        /** 归一化家族键（小写去空格/连字符），确保同族不同命名方式合并在一起。 */
        internal fun inferFamilyKey(displayName: String): String {
            val fam = cleanFamilyDisplayName(displayName)
            return fam.lowercase().replace(FAMILY_SEP_REGEX, "")
                .ifBlank { displayName.lowercase() }
        }

        /** 从文件名推断 OpenType 字重（100..900）。 */
        internal fun inferWeight(displayName: String): Int {
            val base = displayName.substringBeforeLast('.').trim()
            val match = WEIGHT_SUFFIX_REGEX.find(base) ?: return 400
            return when (match.groupValues[1].lowercase()) {
                "thin", "w1" -> 100
                "extralight", "ultralight", "w2" -> 200
                "light", "w3" -> 300
                "regular", "normal", "book", "text", "w4" -> 400
                "medium", "w5" -> 500
                "semibold", "demibold", "w6" -> 600
                "bold", "w7" -> 700
                "extrabold", "ultrabold", "w8" -> 800
                "black", "heavy", "w9" -> 900
                else -> 400
            }
        }

        internal fun pickClosestVariant(variants: List<CustomFontInfo>, targetWeight: Int): CustomFontInfo? =
            variants.minByOrNull { abs(it.detectedWeight - targetWeight) * 10 + (if (it.detectedWeight == 400) 0 else 1) }

        /** 校验 TTF / OTF / TTC 字体文件头魔数。 */
        internal fun isValidFontHeader(header: ByteArray): Boolean {
            if (header.size < 4) return false
            val b0 = header[0].toInt() and 0xFF
            val b1 = header[1].toInt() and 0xFF
            val b2 = header[2].toInt() and 0xFF
            val b3 = header[3].toInt() and 0xFF
            if (b0 == 0x00 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) return true
            if (b0 == 'O'.code && b1 == 'T'.code && b2 == 'T'.code && b3 == 'O'.code) return true
            if (b0 == 't'.code && b1 == 't'.code && b2 == 'c'.code && b3 == 'f'.code) return true
            if (b0 == 't'.code && b1 == 'r'.code && b2 == 'u'.code && b3 == 'e'.code) return true
            return false
        }
    }
}
