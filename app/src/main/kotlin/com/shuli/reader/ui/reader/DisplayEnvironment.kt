package com.shuli.reader.ui.reader

import com.shuli.reader.data.PaperTexture
import com.shuli.reader.data.ReaderBackground

/** Window/cutout/system-bar insets in pixels. */
data class DisplayInsets(
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
) {
    init {
        require(left >= 0 && top >= 0 && right >= 0 && bottom >= 0) { "insets must not be negative" }
    }

    val horizontal: Int get() = left + right
    val vertical: Int get() = top + bottom
}

/** Effective display geometry. @param maxSingleColumnWidthDp caps the reading column on large screens. */
data class DisplayGeometry(
    val widthPx: Int,
    val heightPx: Int,
    val density: Float = 1f,
    val fontScale: Float = 1f,
    val insets: DisplayInsets = DisplayInsets(),
    val horizontalPaddingDp: Float = 16f,
    val maxSingleColumnWidthDp: Float = 680f,
) {
    init {
        require(widthPx > 0 && heightPx > 0) { "viewport must be positive" }
        require(density > 0f && fontScale > 0f) { "density/fontScale must be positive" }
        require(horizontalPaddingDp >= 0f && maxSingleColumnWidthDp > 0f) { "invalid column config" }
    }

    private val safeWidthPx: Float get() = (widthPx - insets.horizontal).coerceAtLeast(1).toFloat()
    private val safeHeightPx: Float get() = (heightPx - insets.vertical).coerceAtLeast(1).toFloat()

    /** Single-column content width after insets, horizontal padding and large-screen max width. */
    val contentWidthPx: Float
        get() {
            val available = (safeWidthPx - 2f * horizontalPaddingDp * density).coerceAtLeast(1f)
            return minOf(available, maxSingleColumnWidthDp * density)
        }

    /** Left edge of the centered single column (never inside the cutout/system-gesture insets). */
    val contentLeftPx: Float
        get() = insets.left + (safeWidthPx - contentWidthPx) / 2f
    val contentTopPx: Float get() = insets.top.toFloat()
    val contentBottomPx: Float get() = (heightPx - insets.bottom).toFloat()

    /** Available geometry actually used for vertical page assembly. */
    val contentHeightPx: Float get() = (contentBottomPx - contentTopPx).coerceAtLeast(1f)
}

data class DisplayAppearance(
    val theme: ReaderBackground = ReaderBackground.PaperWhite,
    val autoDayNight: Boolean = false,
    val paperTexture: PaperTexture = PaperTexture.None,
    val paperImagePath: String? = null,
    val bodyFontId: String = "system",
    val bodyFontFingerprint: String = "system-default",
    val titleFontId: String = "system",
    val titleFontFingerprint: String = "system-default",
    val bodyFontSizeSp: Float = 18f,
    val titleFontSizeSp: Float = 22f,
    val lineHeightEm: Float = 1.6f,
    val paragraphSpacingEm: Float = 0.6f,
    val bodyLetterSpacingEm: Float = 0f,
    val titleLetterSpacingEm: Float = 0f,
    val bodyAlign: String = "justify",
    val titleAlign: String = "start",
    val brightness: Float? = null,
    val keepScreenOn: Boolean = false,
    val systemBarsVisible: Boolean = true,
) {
    init {
        require(bodyFontSizeSp > 0f && titleFontSizeSp > 0f && lineHeightEm > 0f) { "invalid typography" }
        require(paragraphSpacingEm >= 0f) { "negative paragraph spacing" }
    }

    // Layout keys split so title/colour/texture changes only invalidate the affected stage.
    fun bodyLayoutKey(g: DisplayGeometry): String = buildString {
        append("w=").append(g.contentWidthPx)
        append("|fs=").append(bodyFontSizeSp * g.fontScale)
        append("|font=").append(bodyFontId).append('#').append(bodyFontFingerprint)
        append("|ls=").append(bodyLetterSpacingEm)
        append("|align=").append(bodyAlign)
    }

    fun titleLayoutKey(g: DisplayGeometry): String = buildString {
        append("w=").append(g.contentWidthPx)
        append("|ts=").append(titleFontSizeSp * g.fontScale)
        append("|font=").append(titleFontId).append('#').append(titleFontFingerprint)
        append("|ls=").append(titleLetterSpacingEm)
        append("|align=").append(titleAlign)
    }

    /** Vertical-only inputs: never include colour, texture, brightness or chrome state. */
    fun verticalLayoutKey(g: DisplayGeometry): String = buildString {
        append("h=").append(g.contentHeightPx)
        append("|lh=").append(bodyFontSizeSp * g.fontScale * lineHeightEm)
        append("|th=").append(titleFontSizeSp * g.fontScale * lineHeightEm)
        append("|ps=").append(bodyFontSizeSp * g.fontScale * paragraphSpacingEm)
    }

    fun renderKey(): String = buildString {
        append(theme.name).append('|').append(autoDayNight)
        append('|').append(paperTexture.name).append('|').append(paperImagePath ?: "")
        append('|').append(brightness ?: "auto").append('|').append(keepScreenOn)
        append('|').append(systemBarsVisible).append('|').append(bodyAlign).append('/').append(titleAlign)
    }
}

/** Per-book preset overrides a global preset; clearing the override falls back to global. */
class DisplayPresetStore(global: DisplayAppearance, perBook: Map<String, DisplayAppearance> = emptyMap()) {
    var global: DisplayAppearance = global
        private set
    private val overrides = LinkedHashMap(perBook)

    fun effectiveFor(bookId: String): DisplayAppearance = overrides[bookId] ?: global
    fun setGlobal(appearance: DisplayAppearance) { global = appearance }
    fun setBookOverride(bookId: String, appearance: DisplayAppearance) { overrides[bookId] = appearance }
    fun clearBookOverride(bookId: String) { overrides.remove(bookId) }
    fun hasBookOverride(bookId: String): Boolean = overrides.containsKey(bookId)
    fun overriddenBooks(): Set<String> = overrides.keys.toSet()
}

data class DisplayReflowDelta(
    val bodyReflowed: Boolean,
    val titleReflowed: Boolean,
    val repaginated: Boolean,
    val redrawn: Boolean,
)

data class DisplayReflowCounts(
    val bodyReflows: Int = 0,
    val titleReflows: Int = 0,
    val repaginations: Int = 0,
    val redraws: Int = 0,
)

/**
 * V04 attribution state: compares only the inputs relevant to each stage. Texture, colour,
 * custom image, brightness, keep-screen-on and chrome changes are redraw-only. Title style
 * changes never touch body line breaking. Geometry changes only count when they change the
 * effective content width/height (large-screen single-column cap keeps width stable).
 */
class DisplayReflowSession(initialAppearance: DisplayAppearance, initialGeometry: DisplayGeometry) {
    var appearance: DisplayAppearance = initialAppearance
        private set
    var geometry: DisplayGeometry = initialGeometry
        private set
    var counts: DisplayReflowCounts = DisplayReflowCounts()
        private set

    fun update(
        nextAppearance: DisplayAppearance = appearance,
        nextGeometry: DisplayGeometry = geometry,
    ): DisplayReflowDelta {
        val (oldBody, oldTitle, oldVertical, oldRender) = keys(appearance, geometry)
        val (newBody, newTitle, newVertical, newRender) = keys(nextAppearance, nextGeometry)
        val body = oldBody != newBody
        val title = oldTitle != newTitle
        val vertical = oldVertical != newVertical
        val render = oldRender != newRender || body || title || vertical
        appearance = nextAppearance
        geometry = nextGeometry
        counts = DisplayReflowCounts(
            bodyReflows = counts.bodyReflows + if (body) 1 else 0,
            titleReflows = counts.titleReflows + if (title) 1 else 0,
            repaginations = counts.repaginations + if (body || title || vertical) 1 else 0,
            redraws = counts.redraws + if (render) 1 else 0,
        )
        return DisplayReflowDelta(body, title, body || title || vertical, render)
    }

    private fun keys(a: DisplayAppearance, g: DisplayGeometry): List<String> =
        listOf(a.bodyLayoutKey(g), a.titleLayoutKey(g), a.verticalLayoutKey(g), a.renderKey())
}
