package com.shuli.reader.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** 命名排版方案预设（打包保存主题底色与四区全部排版参数，一键切换）。 */
data class ReaderPreset(
    val id: String,
    val name: String,
    val settings: ReaderSettings,
    val isBuiltin: Boolean = false,
)

class ReaderPresetStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _presets = MutableStateFlow(loadUserPresets())
    val userPresets: StateFlow<List<ReaderPreset>> = _presets.asStateFlow()

    val builtinPresets: List<ReaderPreset> = listOf(
        ReaderPreset(
            id = "builtin_day_serif",
            name = "日间宋体",
            settings = ReaderSettings(
                background = ReaderBackground.Default,
                themeMode = ThemeMode.Light,
                bodyFontId = ReaderFontFamily.Serif.id,
                titleFontId = ReaderFontFamily.Serif.id,
                fontSizeSp = 18f,
                lineHeight = 1.72f,
                paragraphSpacing = 0.6f,
                firstLineIndentEm = 2f,
                bodyAlign = BodyAlign.Justify,
            ),
            isBuiltin = true,
        ),
        ReaderPreset(
            id = "builtin_parchment",
            name = "羊皮书感",
            settings = ReaderSettings(
                background = ReaderBackground.Parchment,
                themeMode = ThemeMode.Light,
                bodyFontId = ReaderFontFamily.Serif.id,
                titleFontId = ReaderFontFamily.Serif.id,
                fontSizeSp = 19f,
                lineHeight = 1.78f,
                paragraphSpacing = 0.7f,
                titleTextColorArgb = 0xFF3B3225.toInt(),
                firstLineIndentEm = 2f,
                bodyAlign = BodyAlign.Justify,
            ),
            isBuiltin = true,
        ),
        ReaderPreset(
            id = "builtin_green",
            name = "护眼豆沙",
            settings = ReaderSettings(
                background = ReaderBackground.Green,
                themeMode = ThemeMode.Light,
                fontSizeSp = 18f,
                lineHeight = 1.75f,
                paragraphSpacing = 0.6f,
                firstLineIndentEm = 2f,
            ),
            isBuiltin = true,
        ),
        ReaderPreset(
            id = "builtin_night",
            name = "深夜纯黑",
            settings = ReaderSettings(
                background = ReaderBackground.Black,
                themeMode = ThemeMode.Dark,
                customTextColorArgb = 0xFFB8BCC2.toInt(),
                titleTextColorArgb = 0xFFB8BCC2.toInt(),
                fontSizeSp = 18f,
                lineHeight = 1.80f,
                paragraphSpacing = 0.7f,
                headerAlpha = 0.45f,
                footerAlpha = 0.45f,
            ),
            isBuiltin = true,
        ),
        ReaderPreset(
            id = "builtin_commute",
            name = "通勤大字",
            settings = ReaderSettings(
                background = ReaderBackground.Default,
                themeMode = ThemeMode.System,
                fontSizeSp = 22f,
                lineHeight = 1.65f,
                paragraphSpacing = 0.5f,
                horizontalPaddingDp = 16,
                bodyFontWeight = 500,
                titleFontSizeSp = 26f,
            ),
            isBuiltin = true,
        ),
    )

    fun savePreset(name: String, settings: ReaderSettings): ReaderPreset? {
        val clean = name.trim().take(20)
        if (clean.isEmpty()) return null
        val preset = ReaderPreset(
            id = "user_${UUID.randomUUID().toString().take(8)}",
            name = clean,
            settings = settings.normalized(),
            isBuiltin = false,
        )
        val next = _presets.value + preset
        persist(next)
        _presets.value = next
        return preset
    }

    fun deletePreset(id: String) {
        val next = _presets.value.filterNot { it.id == id }
        if (next.size == _presets.value.size) return
        persist(next)
        _presets.value = next
    }

    fun reload() {
        _presets.value = loadUserPresets()
    }

    private fun loadUserPresets(): List<ReaderPreset> {
        val raw = prefs.getString(KEY_PRESETS_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val id = obj.optString("id")
                    val name = obj.optString("name")
                    val settingsObj = obj.optJSONObject("settings") ?: continue
                    if (id.isNotEmpty() && name.isNotEmpty()) {
                        add(
                            ReaderPreset(
                                id = id,
                                name = name,
                                settings = ReadingPreferences.decodeSettingsJson(settingsObj, ReaderSettings()).normalized(),
                                isBuiltin = false,
                            ),
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persist(list: List<ReaderPreset>) {
        val arr = JSONArray()
        for (p in list) {
            arr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("settings", ReadingPreferences.encodeSettingsJson(p.settings))
                },
            )
        }
        prefs.edit().putString(KEY_PRESETS_JSON, arr.toString()).apply()
    }

    companion object {
        const val PREFS_NAME = "reader_presets_v1"
        private const val KEY_PRESETS_JSON = "presets_json"

        /**
         * 当开启「日/夜双方案自动切换」时，根据系统深浅色套用对应预设的外观与排版参数，
         * 同时保留翻页模式、书架视图/排序与双方案配置本身。
         */
        fun resolveForSystemDark(
            settings: ReaderSettings,
            isSystemDark: Boolean,
            presets: List<ReaderPreset>,
        ): ReaderSettings {
            if (!settings.autoSwitchDayNight) return settings
            val targetId = if (isSystemDark) settings.nightPresetId else settings.dayPresetId
            val target = presets.firstOrNull { it.id == targetId }?.settings ?: return settings
            return target.copy(
                autoSwitchDayNight = true,
                dayPresetId = settings.dayPresetId,
                nightPresetId = settings.nightPresetId,
                themeMode = ThemeMode.System,
                pageMode = settings.pageMode,
                pageTurnSpeed = settings.pageTurnSpeed,
                eInkFlash = settings.eInkFlash,
                tapZoneMode = settings.tapZoneMode,
                progressDisplayMode = settings.progressDisplayMode,
                volumeKeys = settings.volumeKeys,
                tapToPage = settings.tapToPage,
                autoScroll = settings.autoScroll,
                shelfViewMode = settings.shelfViewMode,
                shelfSort = settings.shelfSort,
                shelfSortAscending = settings.shelfSortAscending,
                shelfPinFirst = settings.shelfPinFirst,
                shelfGridColumns = settings.shelfGridColumns,
                shelfListDensity = settings.shelfListDensity,
                shelfGroupDisplay = settings.shelfGroupDisplay,
                shelfShowContinueCard = settings.shelfShowContinueCard,
                shelfShowFilterTabs = settings.shelfShowFilterTabs,
                shelfShowProgress = settings.shelfShowProgress,
                shelfShowRevisionBadge = settings.shelfShowRevisionBadge,
                shelfPureCover = settings.shelfPureCover,
                shelfShowCover = settings.shelfShowCover,
                shelfCompactHeader = settings.shelfCompactHeader,
                shelfGroupSource = settings.shelfGroupSource,
                shelfHideZeroFilters = settings.shelfHideZeroFilters,
                shelfEnabledFilters = settings.shelfEnabledFilters,
                shelfListMeta = settings.shelfListMeta,
                shelfListBadges = settings.shelfListBadges,
                shelfGridBadges = settings.shelfGridBadges,
                shelfGridSubField = settings.shelfGridSubField,
                shelfCustomCategories = settings.shelfCustomCategories,
                warmthTintAlpha = settings.warmthTintAlpha,
                paperTexture = if (target.paperTexture != PaperTexture.None) target.paperTexture else settings.paperTexture,
                paperImagePath = settings.paperImagePath,
                paperImageDimAlpha = settings.paperImageDimAlpha,
            ).normalized()
        }
    }
}
