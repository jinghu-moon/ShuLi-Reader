package com.shuli.reader.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * 阅读设置的唯一持久化契约：支持全局默认与单书覆写（共用 [ReaderSettings] 模型）。
 * - 内存缓存单书覆写，避免重组/滑块拖动时在主线程重复解析 JSON。
 * - 磁盘写入做 300ms 防抖合并，即时更新内存 StateFlow 保持滑块 60/120fps 跟手。
 */
class ReadingPreferences(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val overrideCache = ConcurrentHashMap<String, ReaderSettings>()
    private val missingOverrides = ConcurrentHashMap.newKeySet<String>()
    private val pendingOverrideSaves = ConcurrentHashMap<String, Job>()
    @Volatile private var pendingGlobalSave: Job? = null

    private val _settings = MutableStateFlow(readGlobal())
    val settings: StateFlow<ReaderSettings> = _settings.asStateFlow()

    private val _bookOverrideVersion = MutableStateFlow(0)
    val bookOverrideVersion: StateFlow<Int> = _bookOverrideVersion.asStateFlow()

    fun update(transform: (ReaderSettings) -> ReaderSettings) {
        val next = transform(_settings.value).normalized()
        if (next == _settings.value) return
        _settings.value = next
        schedulePersistGlobal(next)
    }

    fun reset() = update { ReaderSettings() }

    fun hasBookOverride(bookId: String): Boolean {
        if (overrideCache.containsKey(bookId)) return true
        if (missingOverrides.contains(bookId)) return false
        val exists = prefs.contains(overrideKey(bookId))
        if (!exists) missingOverrides.add(bookId)
        return exists
    }

    fun effectiveSettings(bookId: String): ReaderSettings {
        overrideCache[bookId]?.let { return it }
        if (missingOverrides.contains(bookId)) return _settings.value
        val raw = prefs.getString(overrideKey(bookId), null)
        if (raw == null) {
            missingOverrides.add(bookId)
            return _settings.value
        }
        val decoded = runCatching { decodeSettingsJson(JSONObject(raw), _settings.value).normalized() }
            .getOrDefault(_settings.value)
        overrideCache[bookId] = decoded
        return decoded
    }

    fun updateForBook(bookId: String, transform: (ReaderSettings) -> ReaderSettings) {
        val current = effectiveSettings(bookId)
        val next = transform(current).normalized()
        if (next == current) return
        missingOverrides.remove(bookId)
        overrideCache[bookId] = next
        _bookOverrideVersion.update { it + 1 }
        schedulePersistOverride(bookId, next)
    }

    fun clearBookOverride(bookId: String) {
        pendingOverrideSaves.remove(bookId)?.cancel()
        overrideCache.remove(bookId)
        missingOverrides.add(bookId)
        prefs.edit().remove(overrideKey(bookId)).apply()
        _bookOverrideVersion.update { it + 1 }
    }

    /** 删除某个自定义字体后，将所有引用它的区域回退为系统默认字体。 */
    fun clearDeletedFont(customFontId: String) {
        val fallback = ReaderFontFamily.Default.id
        fun sanitize(s: ReaderSettings): ReaderSettings = s.copy(
            bodyFontId = if (s.bodyFontId == customFontId) fallback else s.bodyFontId,
            titleFontId = if (s.titleFontId == customFontId) fallback else s.titleFontId,
            headerFontId = if (s.headerFontId == customFontId) fallback else s.headerFontId,
            footerFontId = if (s.footerFontId == customFontId) fallback else s.footerFontId,
        )
        update(::sanitize)
        var changedOverride = false
        overrideCache.keys.toList().forEach { bookId ->
            val old = overrideCache[bookId] ?: return@forEach
            val next = sanitize(old)
            if (next != old) {
                overrideCache[bookId] = next
                schedulePersistOverride(bookId, next)
                changedOverride = true
            }
        }
        if (changedOverride) {
            _bookOverrideVersion.update { it + 1 }
        }
    }

    fun reload() {
        overrideCache.clear()
        missingOverrides.clear()
        _settings.value = readGlobal()
        _bookOverrideVersion.update { it + 1 }
    }

    /** 立即落盘尚未执行的防抖写入，避免应用切后台/退出丢失最后 300ms 的修改。 */
    fun flush() {
        val gJob = pendingGlobalSave
        if (gJob != null && gJob.isActive) {
            gJob.cancel()
            pendingGlobalSave = null
            persistGlobal(_settings.value)
        }
        val keys = pendingOverrideSaves.keys.toList()
        for (bookId in keys) {
            val job = pendingOverrideSaves.remove(bookId)
            if (job != null && job.isActive) {
                job.cancel()
                overrideCache[bookId]?.let {
                    prefs.edit().putString(overrideKey(bookId), encodeSettingsJson(it).toString()).apply()
                }
            }
        }
    }

    private fun overrideKey(bookId: String) = "book_override_$bookId"

    private fun readGlobal(): ReaderSettings {
        val raw = prefs.getString(KEY_GLOBAL_JSON, null) ?: return ReaderSettings()
        return runCatching { decodeSettingsJson(JSONObject(raw), ReaderSettings()).normalized() }
            .getOrDefault(ReaderSettings())
    }

    private fun schedulePersistGlobal(settings: ReaderSettings) {
        pendingGlobalSave?.cancel()
        pendingGlobalSave = persistScope.launch {
            delay(PERSIST_DEBOUNCE_MS)
            persistGlobal(settings)
        }
    }

    private fun schedulePersistOverride(bookId: String, settings: ReaderSettings) {
        pendingOverrideSaves.remove(bookId)?.cancel()
        pendingOverrideSaves[bookId] = persistScope.launch {
            delay(PERSIST_DEBOUNCE_MS)
            prefs.edit().putString(overrideKey(bookId), encodeSettingsJson(settings).toString()).apply()
            pendingOverrideSaves.remove(bookId)
        }
    }

    private fun persistGlobal(settings: ReaderSettings) {
        prefs.edit().putString(KEY_GLOBAL_JSON, encodeSettingsJson(settings).toString()).apply()
    }

    companion object {
        const val PREFS_NAME = "reader_settings_v6"
        private const val KEY_GLOBAL_JSON = "global_json"
        private const val PERSIST_DEBOUNCE_MS = 300L

        private fun JSONObject.putNullableInt(key: String, value: Int?) {
            if (value != null) put(key, value) else remove(key)
        }

        private fun JSONObject.optNullableInt(key: String): Int? =
            if (has(key) && !isNull(key)) optInt(key) else null

        private inline fun <reified T : Enum<T>> JSONObject.enum(key: String, default: T): T {
            val raw = optString(key, "")
            if (raw.isEmpty()) return default
            return runCatching { enumValueOf<T>(raw) }.getOrDefault(default)
        }

        internal fun encodeSettingsJson(s: ReaderSettings): JSONObject = JSONObject().apply {
            // 正文
            put("fontSizeSp", s.fontSizeSp.toDouble())
            put("lineHeight", s.lineHeight.toDouble())
            put("letterSpacingEm", s.letterSpacingEm.toDouble())
            put("paragraphSpacing", s.paragraphSpacing.toDouble())
            putNullableInt("customTextColorArgb", s.customTextColorArgb)
            put("bodyFontId", s.bodyFontId)
            put("bodyFontWeight", s.bodyFontWeight)
            put("horizontalPaddingDp", s.horizontalPaddingDp)
            put("bodyPaddingTopDp", s.bodyPaddingTopDp)
            put("bodyPaddingBottomDp", s.bodyPaddingBottomDp)
            put("firstLineIndentEm", s.firstLineIndentEm.toDouble())
            put("bodyAlign", s.bodyAlign.name)
            // 标题
            put("titleFontSizeSp", s.titleFontSizeSp.toDouble())
            put("titleLineHeight", s.titleLineHeight.toDouble())
            put("titleLetterSpacingEm", s.titleLetterSpacingEm.toDouble())
            put("titleSpacingAfterEm", s.titleSpacingAfterEm.toDouble())
            putNullableInt("titleTextColorArgb", s.titleTextColorArgb)
            put("titleFontId", s.titleFontId)
            put("titleFontWeight", s.titleFontWeight)
            put("titleAlign", s.titleAlign.name)
            // 微排版
            put("compactPunct", s.compactPunct)
            put("elasticSqueeze", s.elasticSqueeze)
            put("hangPunct", s.hangPunct)
            put("autoSpace", s.autoSpace)
            put("autoSpaceNumberUnits", s.autoSpaceNumberUnits)
            put("minLastLineGlyphs", s.minLastLineGlyphs)
            put("strictBreakDashEllipsis", s.strictBreakDashEllipsis)
            put("allowShortAsciiBreak", s.allowShortAsciiBreak)
            put("widowOrphanControl", s.widowOrphanControl)
            put("mergeHardWraps", s.mergeHardWraps)
            // 主题与显示
            put("themeMode", s.themeMode.name)
            put("background", s.background.name)
            putNullableInt("customBackgroundArgb", s.customBackgroundArgb)
            put("paperTexture", s.paperTexture.name)
            if (!s.paperImagePath.isNullOrBlank()) put("paperImagePath", s.paperImagePath) else remove("paperImagePath")
            put("paperImageDimAlpha", s.paperImageDimAlpha.toDouble())
            put("warmthTintAlpha", s.warmthTintAlpha.toDouble())
            put("autoSwitchDayNight", s.autoSwitchDayNight)
            put("dayPresetId", s.dayPresetId)
            put("nightPresetId", s.nightPresetId)
            put("chineseConversion", s.chineseConversion.name)
            put("punctStyle", s.punctStyle.name)
            put("immersive", s.immersive)
            put("keepScreenOn", s.keepScreenOn)
            put("brightness", s.brightness.toDouble())
            put("xrayDebug", s.xrayDebug)
            // 页眉
            put("headerFooterMode", s.headerFooterMode.name)
            put("headerLeft", s.headerLeft.name)
            put("headerCenter", s.headerCenter.name)
            put("headerRight", s.headerRight.name)
            put("headerFontSizeSp", s.headerFontSizeSp.toDouble())
            put("headerLineHeight", s.headerLineHeight.toDouble())
            put("headerLetterSpacingEm", s.headerLetterSpacingEm.toDouble())
            putNullableInt("headerTextColorArgb", s.headerTextColorArgb)
            put("headerAlpha", s.headerAlpha.toDouble())
            put("headerFontId", s.headerFontId)
            put("headerFontWeight", s.headerFontWeight)
            put("showHeaderDivider", s.showHeaderDivider)
            put("headerPaddingTopDp", s.headerPaddingTopDp)
            put("headerPaddingBottomDp", s.headerPaddingBottomDp)
            // 页脚
            put("footerLeft", s.footerLeft.name)
            put("footerCenter", s.footerCenter.name)
            put("footerRight", s.footerRight.name)
            put("footerFontSizeSp", s.footerFontSizeSp.toDouble())
            put("footerLineHeight", s.footerLineHeight.toDouble())
            put("footerLetterSpacingEm", s.footerLetterSpacingEm.toDouble())
            putNullableInt("footerTextColorArgb", s.footerTextColorArgb)
            put("footerAlpha", s.footerAlpha.toDouble())
            put("footerFontId", s.footerFontId)
            put("footerFontWeight", s.footerFontWeight)
            put("showFooterDivider", s.showFooterDivider)
            put("footerPaddingTopDp", s.footerPaddingTopDp)
            put("footerPaddingBottomDp", s.footerPaddingBottomDp)
            // 翻页与操作
            put("pageMode", s.pageMode.name)
            put("pageTurnSpeed", s.pageTurnSpeed.name)
            put("eInkFlash", s.eInkFlash)
            put("tapZoneMode", s.tapZoneMode.name)
            put("customTapZones", s.customTapZones)
            put("progressDisplayMode", s.progressDisplayMode.name)
            put("volumeKeys", s.volumeKeys)
            put("volumeKeysInvert", s.volumeKeysInvert)
            put("edgeBrightnessGesture", s.edgeBrightnessGesture)
            put("tapToPage", s.tapToPage)
            put("autoScroll", s.autoScroll.name)
            put("autoPageIntervalSec", s.autoPageIntervalSec)
            put("shelfViewMode", s.shelfViewMode.name)
            put("shelfSort", s.shelfSort.name)
            put("shelfSortAscending", s.shelfSortAscending)
            put("shelfPinFirst", s.shelfPinFirst)
            put("shelfGridColumns", s.shelfGridColumns)
            put("shelfListDensity", s.shelfListDensity.name)
            put("shelfGroupDisplay", s.shelfGroupDisplay.name)
            put("shelfShowContinueCard", s.shelfShowContinueCard)
            put("shelfShowFilterTabs", s.shelfShowFilterTabs)
            put("shelfShowProgress", s.shelfShowProgress)
            put("shelfShowRevisionBadge", s.shelfShowRevisionBadge)
            put("shelfPureCover", s.shelfPureCover)
            put("shelfShowCover", s.shelfShowCover)
            put("shelfCompactHeader", s.shelfCompactHeader)
            put("shelfGroupSource", s.shelfGroupSource.name)
            put("shelfHideZeroFilters", s.shelfHideZeroFilters)
            put("shelfEnabledFilters", s.shelfEnabledFilters.joinToString(","))
            put("shelfListMeta", s.shelfListMeta.joinToString(","))
            put("shelfListBadges", s.shelfListBadges.joinToString(","))
            put("shelfGridBadges", s.shelfGridBadges.joinToString(","))
            put("shelfGridSubField", s.shelfGridSubField)
            put("shelfCustomCategories", ShelfCategoryCodec.encode(s.shelfCustomCategories))
        }

        internal fun decodeSettingsJson(o: JSONObject, d: ReaderSettings): ReaderSettings = ReaderSettings(
            fontSizeSp = o.optDouble("fontSizeSp", d.fontSizeSp.toDouble()).toFloat(),
            lineHeight = o.optDouble("lineHeight", d.lineHeight.toDouble()).toFloat(),
            letterSpacingEm = o.optDouble("letterSpacingEm", d.letterSpacingEm.toDouble()).toFloat(),
            paragraphSpacing = o.optDouble("paragraphSpacing", d.paragraphSpacing.toDouble()).toFloat(),
            customTextColorArgb = o.optNullableInt("customTextColorArgb"),
            bodyFontId = o.optString("bodyFontId", d.bodyFontId).ifBlank { d.bodyFontId },
            bodyFontWeight = o.optInt("bodyFontWeight", d.bodyFontWeight),
            horizontalPaddingDp = o.optInt("horizontalPaddingDp", d.horizontalPaddingDp),
            bodyPaddingTopDp = o.optInt("bodyPaddingTopDp", d.bodyPaddingTopDp),
            bodyPaddingBottomDp = o.optInt("bodyPaddingBottomDp", d.bodyPaddingBottomDp),
            firstLineIndentEm = o.optDouble("firstLineIndentEm", d.firstLineIndentEm.toDouble()).toFloat(),
            bodyAlign = o.enum("bodyAlign", d.bodyAlign),

            titleFontSizeSp = o.optDouble("titleFontSizeSp", d.titleFontSizeSp.toDouble()).toFloat(),
            titleLineHeight = o.optDouble("titleLineHeight", d.titleLineHeight.toDouble()).toFloat(),
            titleLetterSpacingEm = o.optDouble("titleLetterSpacingEm", d.titleLetterSpacingEm.toDouble()).toFloat(),
            titleSpacingAfterEm = o.optDouble("titleSpacingAfterEm", d.titleSpacingAfterEm.toDouble()).toFloat(),
            titleTextColorArgb = o.optNullableInt("titleTextColorArgb"),
            titleFontId = o.optString("titleFontId", d.titleFontId).ifBlank { d.titleFontId },
            titleFontWeight = o.optInt("titleFontWeight", d.titleFontWeight),
            titleAlign = o.enum("titleAlign", d.titleAlign),

            compactPunct = o.optBoolean("compactPunct", d.compactPunct),
            elasticSqueeze = o.optBoolean("elasticSqueeze", d.elasticSqueeze),
            hangPunct = o.optBoolean("hangPunct", d.hangPunct),
            autoSpace = o.optBoolean("autoSpace", d.autoSpace),
            autoSpaceNumberUnits = o.optBoolean("autoSpaceNumberUnits", d.autoSpaceNumberUnits),
            minLastLineGlyphs = o.optInt("minLastLineGlyphs", d.minLastLineGlyphs),
            strictBreakDashEllipsis = o.optBoolean("strictBreakDashEllipsis", d.strictBreakDashEllipsis),
            allowShortAsciiBreak = o.optBoolean("allowShortAsciiBreak", d.allowShortAsciiBreak),
            widowOrphanControl = o.optBoolean("widowOrphanControl", d.widowOrphanControl),
            mergeHardWraps = o.optBoolean("mergeHardWraps", d.mergeHardWraps),

            themeMode = o.enum("themeMode", d.themeMode),
            background = o.enum("background", d.background),
            customBackgroundArgb = o.optNullableInt("customBackgroundArgb"),
            paperTexture = o.enum("paperTexture", d.paperTexture),
            paperImagePath = o.optString("paperImagePath", "").takeIf { it.isNotEmpty() && it != "null" } ?: d.paperImagePath,
            paperImageDimAlpha = o.optDouble("paperImageDimAlpha", d.paperImageDimAlpha.toDouble()).toFloat(),
            warmthTintAlpha = o.optDouble("warmthTintAlpha", d.warmthTintAlpha.toDouble()).toFloat(),
            autoSwitchDayNight = o.optBoolean("autoSwitchDayNight", d.autoSwitchDayNight),
            dayPresetId = o.optString("dayPresetId", d.dayPresetId).ifBlank { d.dayPresetId },
            nightPresetId = o.optString("nightPresetId", d.nightPresetId).ifBlank { d.nightPresetId },
            chineseConversion = o.enum("chineseConversion", d.chineseConversion),
            punctStyle = o.enum("punctStyle", d.punctStyle),
            immersive = o.optBoolean("immersive", d.immersive),
            keepScreenOn = o.optBoolean("keepScreenOn", d.keepScreenOn),
            brightness = o.optDouble("brightness", d.brightness.toDouble()).toFloat(),
            xrayDebug = o.optBoolean("xrayDebug", d.xrayDebug),

            headerFooterMode = o.enum("headerFooterMode", d.headerFooterMode),
            headerLeft = o.enum("headerLeft", d.headerLeft),
            headerCenter = o.enum("headerCenter", d.headerCenter),
            headerRight = o.enum("headerRight", d.headerRight),
            headerFontSizeSp = o.optDouble("headerFontSizeSp", d.headerFontSizeSp.toDouble()).toFloat(),
            headerLineHeight = o.optDouble("headerLineHeight", d.headerLineHeight.toDouble()).toFloat(),
            headerLetterSpacingEm = o.optDouble("headerLetterSpacingEm", d.headerLetterSpacingEm.toDouble()).toFloat(),
            headerTextColorArgb = o.optNullableInt("headerTextColorArgb"),
            headerAlpha = o.optDouble("headerAlpha", d.headerAlpha.toDouble()).toFloat(),
            headerFontId = o.optString("headerFontId", d.headerFontId).ifBlank { d.headerFontId },
            headerFontWeight = o.optInt("headerFontWeight", d.headerFontWeight),
            showHeaderDivider = o.optBoolean("showHeaderDivider", d.showHeaderDivider),
            headerPaddingTopDp = o.optInt("headerPaddingTopDp", d.headerPaddingTopDp),
            headerPaddingBottomDp = o.optInt("headerPaddingBottomDp", d.headerPaddingBottomDp),

            footerLeft = o.enum("footerLeft", d.footerLeft),
            footerCenter = o.enum("footerCenter", d.footerCenter),
            footerRight = o.enum("footerRight", d.footerRight),
            footerFontSizeSp = o.optDouble("footerFontSizeSp", d.footerFontSizeSp.toDouble()).toFloat(),
            footerLineHeight = o.optDouble("footerLineHeight", d.footerLineHeight.toDouble()).toFloat(),
            footerLetterSpacingEm = o.optDouble("footerLetterSpacingEm", d.footerLetterSpacingEm.toDouble()).toFloat(),
            footerTextColorArgb = o.optNullableInt("footerTextColorArgb"),
            footerAlpha = o.optDouble("footerAlpha", d.footerAlpha.toDouble()).toFloat(),
            footerFontId = o.optString("footerFontId", d.footerFontId).ifBlank { d.footerFontId },
            footerFontWeight = o.optInt("footerFontWeight", d.footerFontWeight),
            showFooterDivider = o.optBoolean("showFooterDivider", d.showFooterDivider),
            footerPaddingTopDp = o.optInt("footerPaddingTopDp", d.footerPaddingTopDp),
            footerPaddingBottomDp = o.optInt("footerPaddingBottomDp", d.footerPaddingBottomDp),

            pageMode = o.enum("pageMode", d.pageMode),
            pageTurnSpeed = o.enum("pageTurnSpeed", d.pageTurnSpeed),
            eInkFlash = o.optBoolean("eInkFlash", d.eInkFlash),
            tapZoneMode = o.enum("tapZoneMode", d.tapZoneMode),
            customTapZones = o.optString("customTapZones", d.customTapZones).ifBlank { d.customTapZones },
            progressDisplayMode = o.enum("progressDisplayMode", d.progressDisplayMode),
            volumeKeys = o.optBoolean("volumeKeys", d.volumeKeys),
            volumeKeysInvert = o.optBoolean("volumeKeysInvert", d.volumeKeysInvert),
            edgeBrightnessGesture = o.optBoolean("edgeBrightnessGesture", d.edgeBrightnessGesture),
            tapToPage = o.optBoolean("tapToPage", d.tapToPage),
            autoScroll = o.enum("autoScroll", d.autoScroll),
            autoPageIntervalSec = o.optInt("autoPageIntervalSec", d.autoPageIntervalSec),
            shelfViewMode = o.enum("shelfViewMode", d.shelfViewMode),
            shelfSort = o.enum("shelfSort", d.shelfSort),
            shelfSortAscending = o.optBoolean("shelfSortAscending", d.shelfSortAscending),
            shelfPinFirst = o.optBoolean("shelfPinFirst", d.shelfPinFirst),
            shelfGridColumns = o.optInt("shelfGridColumns", d.shelfGridColumns),
            shelfListDensity = o.enum("shelfListDensity", d.shelfListDensity),
            shelfGroupDisplay = o.enum("shelfGroupDisplay", d.shelfGroupDisplay),
            shelfShowContinueCard = o.optBoolean("shelfShowContinueCard", d.shelfShowContinueCard),
            shelfShowFilterTabs = o.optBoolean("shelfShowFilterTabs", d.shelfShowFilterTabs),
            shelfShowProgress = o.optBoolean("shelfShowProgress", d.shelfShowProgress),
            shelfShowRevisionBadge = o.optBoolean("shelfShowRevisionBadge", d.shelfShowRevisionBadge),
            shelfPureCover = o.optBoolean("shelfPureCover", d.shelfPureCover),
            shelfShowCover = o.optBoolean("shelfShowCover", d.shelfShowCover),
            shelfCompactHeader = o.optBoolean("shelfCompactHeader", d.shelfCompactHeader),
            shelfGroupSource = o.enum("shelfGroupSource", d.shelfGroupSource),
            shelfHideZeroFilters = o.optBoolean("shelfHideZeroFilters", d.shelfHideZeroFilters),
            shelfEnabledFilters = o.optString("shelfEnabledFilters", d.shelfEnabledFilters.joinToString(","))
                .split(',').filter { it.isNotBlank() }.toSet(),
            shelfListMeta = o.optString("shelfListMeta", d.shelfListMeta.joinToString(","))
                .split(',').filter { it.isNotBlank() }.toSet(),
            shelfListBadges = o.optString("shelfListBadges", d.shelfListBadges.joinToString(","))
                .split(',').filter { it.isNotBlank() }.toSet(),
            shelfGridBadges = o.optString("shelfGridBadges", d.shelfGridBadges.joinToString(","))
                .split(',').filter { it.isNotBlank() }.toSet(),
            shelfGridSubField = o.optString("shelfGridSubField", d.shelfGridSubField).ifBlank { d.shelfGridSubField },
            shelfCustomCategories = if (o.has("shelfCustomCategories")) {
                ShelfCategoryCodec.decode(o.optString("shelfCustomCategories"))
            } else {
                d.shelfCustomCategories
            },
        )
    }
}
