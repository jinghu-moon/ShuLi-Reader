package com.shuli.reader.data

import reader.layout.ChapterMatchView
import reader.layout.ChapterTitles
import reader.layout.SourceRange
import reader.layout.TocRule
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

data class SegmentationSpec(
    val pattern: String = "",
    val manualRuleId: Int? = null,
    val captureGroup: Int? = null,
    val maxTitleLength: Int = 40,
    val requireSingleLine: Boolean = true,
) {
    init {
        require(maxTitleLength > 0) { "maxTitleLength must be positive" }
        require(captureGroup == null || captureGroup >= 0) { "captureGroup must be non-negative" }
    }
}

data class SegmentedHeading(
    val lineNumber: Int,
    val lineRange: SourceRange,
    val titleRange: SourceRange,
    val title: String,
    val captured: Boolean,
)

data class SegmentationPreview(
    val spec: SegmentationSpec,
    val digest: String,
    val effectivePattern: String,
    val headings: List<SegmentedHeading>,
    val scannedRange: SourceRange,
    val completeScan: Boolean,
    val invalidRegex: Boolean = false,
    val invalidCapture: Boolean = false,
    val unresolvedManualRule: Boolean = false,
    val captureFallbacks: Int = 0,
)

class SegmentationSpecException(message: String) : IllegalStateException(message)

object SegmentationSpecCodec {
    fun encode(spec: SegmentationSpec): String = buildString {
        append("version=1\n")
        append("pattern=").append(URLEncoder.encode(spec.pattern, "UTF-8")).append('\n')
        append("manualRuleId=").append(spec.manualRuleId?.toString() ?: "").append('\n')
        append("captureGroup=").append(spec.captureGroup?.toString() ?: "").append('\n')
        append("maxTitleLength=").append(spec.maxTitleLength).append('\n')
        append("requireSingleLine=").append(spec.requireSingleLine).append('\n')
    }

    fun decode(encoded: String): SegmentationSpec {
        val values = LinkedHashMap<String, String>()
        for (line in encoded.split('\n')) {
            if (line.isEmpty()) continue
            val separator = line.indexOf('=')
            require(separator > 0) { "Invalid segmentation spec field: $line" }
            values[line.substring(0, separator)] = line.substring(separator + 1)
        }
        require(values["version"] == "1") { "Unsupported segmentation spec version" }
        return SegmentationSpec(
            pattern = URLDecoder.decode(values["pattern"] ?: "", "UTF-8"),
            manualRuleId = values["manualRuleId"]?.takeIf { it.isNotEmpty() }?.toInt(),
            captureGroup = values["captureGroup"]?.takeIf { it.isNotEmpty() }?.toInt(),
            maxTitleLength = values["maxTitleLength"]?.toInt() ?: 40,
            requireSingleLine = values["requireSingleLine"]?.toBooleanStrictOrNull() ?: true,
        )
    }
}

/**
 * C05 one segmentation spec/engine for initial import, sampling preview, full preview, apply
 * and reopen. Default title is the whole trimmed line; an explicit capture group extracts a
 * substring with raw source mapping. Manual rules override the inline pattern, invalid
 * regex/capture never applies, a sample scan cannot be committed as a full scan and a changed
 * rule/spec makes an earlier preview stale.
 */
class SegmentationEngine(private val rules: List<TocRule> = emptyList()) {
    private data class ResolvedPattern(val pattern: String?, val unresolvedManualRule: Boolean)

    private fun resolvePattern(spec: SegmentationSpec): ResolvedPattern {
        if (spec.manualRuleId != null) {
            val rule = rules.firstOrNull { it.id == spec.manualRuleId }
            if (rule == null) return ResolvedPattern(null, true)
            return ResolvedPattern(rule.rule, false)
        }
        return ResolvedPattern(spec.pattern, false)
    }

    fun digest(spec: SegmentationSpec): String {
        val resolved = resolvePattern(spec)
        val canonical = buildString {
            append("v=1\npattern=").append(resolved.pattern ?: "<missing>")
            append("\nunresolved=").append(resolved.unresolvedManualRule)
            append("\ncapture=").append(spec.captureGroup)
            append("\nmax=").append(spec.maxTitleLength)
            append("\nsingle=").append(spec.requireSingleLine)
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    fun preview(
        text: CharSequence,
        spec: SegmentationSpec,
        scanLimitChars: Int? = null,
    ): SegmentationPreview {
        require(scanLimitChars == null || scanLimitChars > 0) { "scanLimitChars must be positive" }
        val resolved = resolvePattern(spec)
        val specDigest = digest(spec)
        if (resolved.unresolvedManualRule) {
            return SegmentationPreview(
                spec = spec,
                digest = specDigest,
                effectivePattern = "",
                headings = emptyList(),
                scannedRange = SourceRange(0L, 0L),
                completeScan = false,
                unresolvedManualRule = true,
            )
        }
        val patternText = resolved.pattern ?: ""
        val compiled: Pattern?
        if (patternText.isEmpty()) {
            compiled = null
        } else {
            compiled = try {
                Pattern.compile(patternText, Pattern.MULTILINE)
            } catch (_: PatternSyntaxException) {
                return SegmentationPreview(
                    spec = spec,
                    digest = specDigest,
                    effectivePattern = patternText,
                    headings = emptyList(),
                    scannedRange = SourceRange(0L, 0L),
                    completeScan = false,
                    invalidRegex = true,
                )
            }
        }
        val scanEnd = if (scanLimitChars == null) text.length else minOf(text.length, scanLimitChars)
        val completeScan = scanLimitChars == null || scanLimitChars >= text.length
        val scannedRange = SourceRange(0L, scanEnd.toLong())
        val headings = ArrayList<SegmentedHeading>()
        var fallbacks = 0
        var invalidCapture = false
        var pos = 0
        var lineNumber = 0
        while (pos < scanEnd) {
            var end = pos
            while (end < scanEnd && text[end] != '\n' && text[end] != '\r') end += 1
            var start = pos
            while (start < end && ChapterMatchView.isTrimmable(text[start])) start += 1
            var trimmedEnd = end
            while (trimmedEnd > start && ChapterMatchView.isTrimmable(text[trimmedEnd - 1])) trimmedEnd -= 1
            val length = trimmedEnd - start
            if (length in 1..spec.maxTitleLength) {
                val raw = CharArray(length)
                val normalized = CharArray(length)
                for (i in 0 until length) {
                    raw[i] = text[start + i]
                    normalized[i] = ChapterMatchView.normalizeChar(raw[i])
                }
                if (compiled == null) {
                    if (ChapterTitles.matches(raw, 0, length)) {
                        headings += SegmentedHeading(
                            lineNumber = lineNumber,
                            lineRange = SourceRange(start.toLong(), trimmedEnd.toLong()),
                            titleRange = SourceRange(start.toLong(), trimmedEnd.toLong()),
                            title = String(raw).trim(),
                            captured = false,
                        )
                    }
                } else {
                    val match = compiled.matcher(String(normalized))
                    if (match.find()) {
                        var titleStart = 0
                        var titleEnd = length
                        var captured = false
                        val group = spec.captureGroup
                        if (group != null) {
                            if (group > match.groupCount()) {
                                invalidCapture = true
                                break
                            }
                            val groupStart = match.start(group)
                            val groupEnd = match.end(group)
                            if (groupStart < 0 || groupEnd <= groupStart) {
                                fallbacks += 1
                            } else {
                                titleStart = groupStart
                                titleEnd = groupEnd
                                captured = true
                            }
                        }
                        val title = String(raw, titleStart, titleEnd - titleStart).trim()
                        if (title.isNotEmpty()) {
                            headings += SegmentedHeading(
                                lineNumber = lineNumber,
                                lineRange = SourceRange(start.toLong(), trimmedEnd.toLong()),
                                titleRange = SourceRange((start + titleStart).toLong(), (start + titleEnd).toLong()),
                                title = title,
                                captured = captured,
                            )
                        }
                    }
                }
            }
            pos = if (end < scanEnd && text[end] == '\r' && end + 1 < scanEnd && text[end + 1] == '\n') {
                end + 2
            } else {
                end + 1
            }
            lineNumber += 1
        }
        if (invalidCapture) headings.clear()
        return SegmentationPreview(
            spec = spec,
            digest = specDigest,
            effectivePattern = patternText,
            headings = headings,
            scannedRange = scannedRange,
            completeScan = completeScan && !invalidCapture,
            invalidRegex = false,
            invalidCapture = invalidCapture,
            unresolvedManualRule = false,
            captureFallbacks = fallbacks,
        )
    }

    fun apply(
        preview: SegmentationPreview,
        currentSpec: SegmentationSpec,
    ): List<SegmentedHeading> {
        if (preview.invalidRegex || preview.invalidCapture || preview.unresolvedManualRule) {
            throw SegmentationSpecException("Preview has an invalid segmentation specification")
        }
        if (!preview.completeScan) {
            throw SegmentationSpecException("A sample preview cannot be applied as a full segmentation")
        }
        if (preview.digest != digest(currentSpec)) {
            throw SegmentationSpecException("stale segmentation preview: spec or rule changed")
        }
        return preview.headings.toList()
    }
}
