package reader.layout

/**
 * L01 unified effective layout inputs. Every consumer (preview, pagination, scroll, counting)
 * resolves the same immutable [EffectiveLayoutInputs] from one [LayoutSessionFactory] call,
 * so system font scale, density, actual font file contents, conversion/punctuation rules and
 * header/footer reserves can never be applied differently by different readers.
 */
data class LayoutEnvironment(
    val density: Float,
    val fontScale: Float,
    val viewportWidthPx: Float,
    val viewportHeightPx: Float,
) {
    init {
        require(density > 0f) { "density must be positive: $density" }
        require(fontScale > 0f) { "fontScale must be positive: $fontScale" }
        require(viewportWidthPx > 0f && viewportHeightPx > 0f) { "viewport must be positive" }
    }

    val scaledDensity: Float get() = density * fontScale
}

/** Resolved actual font identity: the key changes when the font file contents change. */
data class FontSelection(
    val key: String,
    val family: String,
    val weight: Int,
)

fun interface FontResolver {
    fun resolve(fontId: String, weight: Int): FontSelection
}

data class LayoutRoleSpec(
    val fontSizeSp: Float,
    val lineHeight: Float,
    val letterSpacingEm: Float,
    val fontId: String,
    val fontWeight: Int,
) {
    init {
        require(fontSizeSp > 0f) { "fontSizeSp must be positive" }
        require(lineHeight > 0f) { "lineHeight must be positive" }
    }
}

data class LayoutInputSpec(
    val body: LayoutRoleSpec,
    val title: LayoutRoleSpec,
    val paragraphSpacing: Float,
    val titleSpacingAfterEm: Float,
    val horizontalPaddingDp: Float,
    val bodyPaddingTopDp: Float,
    val bodyPaddingBottomDp: Float,
    val headerReserveDp: Float,
    val footerReserveDp: Float,
    val chineseConversion: String = "none",
    val punctStyle: String = "standard",
    val compactPunct: Boolean = false,
    val elasticSqueeze: Boolean = true,
    val effectiveHangPunct: Boolean = true,
    val autoSpace: Boolean = true,
    val widowOrphanControl: Boolean = true,
    val rulesVersion: Int = 1,
    val wordListVersion: Int = 1,
)

enum class LayoutConsumer { Preview, Pagination, Scroll, Counting }

data class EffectiveLayoutInputs(
    val environment: LayoutEnvironment,
    val bodyFontSizePx: Float,
    val titleFontSizePx: Float,
    val bodyLineHeightPx: Float,
    val titleLineHeightPx: Float,
    val paragraphSpacingPx: Float,
    val titleSpacingAfterPx: Float,
    val bodyLetterSpacingPx: Float,
    val titleLetterSpacingPx: Float,
    val contentWidthPx: Float,
    val contentHeightPx: Float,
    val bodyPaddingTopPx: Float,
    val bodyPaddingBottomPx: Float,
    val headerReservePx: Float,
    val footerReservePx: Float,
    val bodyFont: FontSelection,
    val titleFont: FontSelection,
    val chineseConversion: String,
    val punctStyle: String,
    val compactPunct: Boolean,
    val elasticSqueeze: Boolean,
    val effectiveHangPunct: Boolean,
    val autoSpace: Boolean,
    val widowOrphanControl: Boolean,
    val rulesVersion: Int,
    val wordListVersion: Int,
) {
    /**
     * Canonical immutable key material for layout caches. It includes the horizontal-break
     * inputs (width, font sizes/keys, letter spacing, conversion/punctuation) and the vertical
     * inputs (height, line heights, spacing, reserves) plus rule/word-list versions.
     */
    fun stableKey(): String = buildString {
        append("env=").append(environment.density).append('x').append(environment.fontScale)
        append("|w=").append(contentWidthPx).append("|h=").append(contentHeightPx)
        append("|body=").append(bodyFontSizePx).append('*').append(bodyLineHeightPx)
        append('*').append(bodyLetterSpacingPx).append('*').append(bodyFont.key).append('@').append(bodyFont.weight)
        append("|title=").append(titleFontSizePx).append('*').append(titleLineHeightPx)
        append('*').append(titleLetterSpacingPx).append('*').append(titleFont.key).append('@').append(titleFont.weight)
        append("|gap=").append(paragraphSpacingPx).append("|titleAfter=").append(titleSpacingAfterPx)
        append("|pad=").append(bodyPaddingTopPx).append('/').append(bodyPaddingBottomPx)
        append("|hf=").append(headerReservePx).append('/').append(footerReservePx)
        append("|conv=").append(chineseConversion).append("|punct=").append(punctStyle)
        append("|flags=").append(compactPunct).append(elasticSqueeze).append(effectiveHangPunct)
        append(autoSpace).append(widowOrphanControl)
        append("|v=").append(rulesVersion).append('/').append(wordListVersion)
    }
}

/**
 * L01 single factory for a layout session. [LayoutSessionInputs.forConsumer] returns the exact
 * same immutable inputs to preview, pagination, scrolling and counting; there is no separate
 * conversion path for any consumer.
 */
class LayoutSessionInputs internal constructor(val inputs: EffectiveLayoutInputs) {
    fun forConsumer(consumer: LayoutConsumer): EffectiveLayoutInputs {
        // Every consumer reads the same frozen instance; nothing is recomputed per consumer.
        return inputs
    }

    val stableKey: String get() = inputs.stableKey()
}

class LayoutSessionFactory(private val fonts: FontResolver) {
    fun session(spec: LayoutInputSpec, environment: LayoutEnvironment): LayoutSessionInputs {
        val bodyPx = spec.body.fontSizeSp * environment.scaledDensity
        val titlePx = spec.title.fontSizeSp * environment.scaledDensity
        val contentWidth = environment.viewportWidthPx - 2f * spec.horizontalPaddingDp * environment.density
        require(contentWidth > 0f) { "Effective content width is not positive: $contentWidth" }
        val topPx = spec.bodyPaddingTopDp * environment.density
        val bottomPx = spec.bodyPaddingBottomDp * environment.density
        val headerPx = spec.headerReserveDp * environment.density
        val footerPx = spec.footerReserveDp * environment.density
        val contentHeight = environment.viewportHeightPx - topPx - bottomPx - headerPx - footerPx
        require(contentHeight > 0f) { "Effective content height is not positive: $contentHeight" }
        val bodyFont = fonts.resolve(spec.body.fontId, spec.body.fontWeight)
        val titleFont = fonts.resolve(spec.title.fontId, spec.title.fontWeight)
        val inputs = EffectiveLayoutInputs(
            environment = environment,
            bodyFontSizePx = bodyPx,
            titleFontSizePx = titlePx,
            bodyLineHeightPx = bodyPx * spec.body.lineHeight,
            titleLineHeightPx = titlePx * spec.title.lineHeight,
            paragraphSpacingPx = bodyPx * spec.paragraphSpacing,
            titleSpacingAfterPx = titlePx * spec.titleSpacingAfterEm,
            bodyLetterSpacingPx = bodyPx * spec.body.letterSpacingEm,
            titleLetterSpacingPx = titlePx * spec.title.letterSpacingEm,
            contentWidthPx = contentWidth,
            contentHeightPx = contentHeight,
            bodyPaddingTopPx = topPx,
            bodyPaddingBottomPx = bottomPx,
            headerReservePx = headerPx,
            footerReservePx = footerPx,
            bodyFont = bodyFont,
            titleFont = titleFont,
            chineseConversion = spec.chineseConversion,
            punctStyle = spec.punctStyle,
            compactPunct = spec.compactPunct,
            elasticSqueeze = spec.elasticSqueeze,
            effectiveHangPunct = spec.effectiveHangPunct,
            autoSpace = spec.autoSpace,
            widowOrphanControl = spec.widowOrphanControl,
            rulesVersion = spec.rulesVersion,
            wordListVersion = spec.wordListVersion,
        )
        return LayoutSessionInputs(inputs)
    }
}
