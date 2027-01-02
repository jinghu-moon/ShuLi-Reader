package reader.layout

/** Layout-affecting settings. Render-only fields (color/theme/background) are deliberately absent. */
data class SettingsLayoutSpec(
    val fontSizeSp: Float,
    val lineHeight: Float = 1.6f,
    val paragraphSpacingEm: Float = 0.6f,
    val letterSpacingEm: Float = 0f,
    val fontKey: String = "default",
    val chineseConversion: String = "none",
    val compactPunct: Boolean = true,
) {
    fun key(): String = buildString {
        append("fs=").append(java.lang.Float.floatToIntBits(fontSizeSp).toUInt().toString(16))
        append("|lh=").append(java.lang.Float.floatToIntBits(lineHeight).toUInt().toString(16))
        append("|ps=").append(java.lang.Float.floatToIntBits(paragraphSpacingEm).toUInt().toString(16))
        append("|ls=").append(java.lang.Float.floatToIntBits(letterSpacingEm).toUInt().toString(16))
        append("|font=").append(fontKey)
        append("|conv=").append(chineseConversion)
        append("|cp=").append(compactPunct)
    }
}

/** Color/background/theme only: must never invalidate line breaks or start a layout computation. */
data class RenderOnlySpec(
    val colorArgb: Int = 0xFF000000.toInt(),
    val backgroundArgb: Int = 0xFFFFFFFF.toInt(),
    val theme: String = "light",
)

/** The original resume anchor fixed for the whole settings burst. */
data class SettingsAnchor(
    val bookId: String,
    val textRevision: String,
    val structureRevision: String,
    val utf16: Int,
    val affinity: AnchorAffinity = AnchorAffinity.After,
)

data class SettingsFrame(
    val requestSeq: Long,
    val layoutKey: String,
    val anchor: SettingsAnchor,
    val lineCount: Int,
)

data class FooterSnapshot(
    val layoutKey: String,
    val anchor: SettingsAnchor,
    val requestSeq: Long,
    val lineCount: Int,
    val text: String,
)

data class SettingsChangeOutcome(
    val requestSeq: Long,
    val layoutKey: String,
    val memoryHit: Boolean,
    val startedNow: Boolean,
    val scheduled: Boolean,
)

sealed class SettingsStartOutcome {
    data class Started(val requestSeq: Long, val layoutKey: String) : SettingsStartOutcome()
    data object None : SettingsStartOutcome()
}

sealed class SettingsResultOutcome {
    data class Accepted(val footer: FooterSnapshot) : SettingsResultOutcome()
    data class Ignored(val reason: String) : SettingsResultOutcome()
}

/**
 * H05 rapid-settings session (virtual clock; no real timers/threads).
 *
 * - The resume anchor is fixed at burst start for every intermediate and final layout.
 * - Every setting change advances the request sequence and first checks the in-memory layout
 *   cache. A cache hit publishes immediately without computation; a miss arms one debounce
 *   (500–800 ms). Stability or release starts the computation for the latest key exactly once,
 *   even when both fire at the same virtual instant.
 * - Only the result matching the latest sequence, latest key and original anchor may update the
 *   footer and remember/cache the layout. Old in-flight results are ignored.
 * - Render-only changes (color/background/theme) change neither the layout key nor the request
 *   sequence and never start a layout computation (zero reflow).
 */
class RapidSettingsSession(
    val debounceMs: Int = 600,
    initialMemoryCache: Map<String, Int> = emptyMap(),
    private val launcher: (requestSeq: Long, spec: SettingsLayoutSpec, key: String, anchor: SettingsAnchor) -> Unit,
) {
    init {
        require(debounceMs in 500..800) { "debounceMs must be within 500..800 ms: $debounceMs" }
    }

    private data class PendingStart(
        val requestSeq: Long,
        val layoutKey: String,
        val spec: SettingsLayoutSpec,
        val startAtMs: Long,
    )

    private val memoryFrames = HashMap<String, Int>(initialMemoryCache)
    private val publishedKeys = LinkedHashSet<String>()
    private val startedKeys = ArrayList<String>()

    var anchor: SettingsAnchor? = null
        private set
    private var currentSpec: SettingsLayoutSpec? = null
    private var currentKey: String? = null
    private var currentRender: RenderOnlySpec? = null
    private var seqCounter = 0L
    private var latestSeq = 0L
    private var pending: PendingStart? = null
    private var currentFrame: SettingsFrame? = null
    private var currentFooter: FooterSnapshot? = null

    var staleResultsIgnored: Long = 0L
        private set
    var renderOnlyChanges: Long = 0L
        private set

    val layoutStartCount: Int get() = startedKeys.size
    fun startedKeys(): List<String> = startedKeys.toList()
    fun publishedLayoutKeys(): Set<String> = publishedKeys.toSet()
    fun currentLayoutKey(): String? = currentKey
    fun currentLayoutSpec(): SettingsLayoutSpec? = currentSpec
    fun currentRenderSpec(): RenderOnlySpec? = currentRender
    fun footer(): FooterSnapshot? = currentFooter
    fun currentFrame(): SettingsFrame? = currentFrame
    fun hasPendingStart(): Boolean = pending != null
    fun pendingStartAtMs(): Long? = pending?.startAtMs

    fun beginBurst(newAnchor: SettingsAnchor) {
        anchor = newAnchor
        currentSpec = null
        currentKey = null
        pending = null
        latestSeq = ++seqCounter // any in-flight result from an older burst is now stale
    }

    /** Render-only change: no layout key/request sequence change, zero relayout starts. */
    fun onRenderChange(render: RenderOnlySpec): Boolean {
        if (render == currentRender) return false
        currentRender = render
        renderOnlyChanges++
        return true
    }

    fun onSettingChange(nowMs: Long, spec: SettingsLayoutSpec): SettingsChangeOutcome {
        val fixedAnchor = anchor ?: error("beginBurst(anchor) must be called first")
        val seq = ++seqCounter
        latestSeq = seq
        currentSpec = spec
        val key = spec.key()
        currentKey = key
        val cachedLines = memoryFrames[key]
        if (cachedLines != null) {
            pending = null
            acceptFrame(SettingsFrame(seq, key, fixedAnchor, cachedLines))
            return SettingsChangeOutcome(seq, key, memoryHit = true, startedNow = false, scheduled = false)
        }
        pending = PendingStart(seq, key, spec, nowMs + debounceMs)
        return SettingsChangeOutcome(seq, key, memoryHit = false, startedNow = false, scheduled = true)
    }

    /** Finger-up: start the latest uncached key now, at most once. */
    fun onRelease(nowMs: Long): SettingsStartOutcome = startPending()

    /** Virtual clock advance: start when the 500–800 ms debounce has elapsed. */
    fun onTick(nowMs: Long): SettingsStartOutcome {
        val p = pending ?: return SettingsStartOutcome.None
        if (nowMs < p.startAtMs) return SettingsStartOutcome.None
        return startPending()
    }

    fun onResult(requestSeq: Long, frame: SettingsFrame): SettingsResultOutcome {
        if (requestSeq != latestSeq || frame.requestSeq != requestSeq) {
            staleResultsIgnored++
            return SettingsResultOutcome.Ignored("stale request sequence")
        }
        if (frame.layoutKey != currentKey) {
            staleResultsIgnored++
            return SettingsResultOutcome.Ignored("stale layout key")
        }
        if (frame.anchor != anchor) {
            staleResultsIgnored++
            return SettingsResultOutcome.Ignored("stale resume anchor/burst")
        }
        acceptFrame(frame)
        return SettingsResultOutcome.Accepted(currentFooter!!)
    }

    private fun startPending(): SettingsStartOutcome {
        val p = pending ?: return SettingsStartOutcome.None
        pending = null
        if (p.requestSeq != latestSeq || p.layoutKey != currentKey) return SettingsStartOutcome.None
        val fixedAnchor = anchor ?: return SettingsStartOutcome.None
        startedKeys += p.layoutKey
        launcher(p.requestSeq, p.spec, p.layoutKey, fixedAnchor)
        return SettingsStartOutcome.Started(p.requestSeq, p.layoutKey)
    }

    private fun acceptFrame(frame: SettingsFrame) {
        memoryFrames[frame.layoutKey] = frame.lineCount
        publishedKeys += frame.layoutKey
        currentFrame = frame
        val footer = FooterSnapshot(
            layoutKey = frame.layoutKey,
            anchor = frame.anchor,
            requestSeq = frame.requestSeq,
            lineCount = frame.lineCount,
            text = "layout=${frame.layoutKey} lines=${frame.lineCount}",
        )
        currentFooter = footer
    }
}
