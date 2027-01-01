package com.shuli.reader.benchmark

/** A readable page plus the wall-clock time the probe waited for it. */
data class MeasuredReadablePage(
    val page: ReadablePage,
    val elapsedMs: Double,
    val polls: Int,
)

/** Raised when the reader never commits a readable page before the probe times out. */
class ReadableFrameTimeout(message: String) : AssertionError(message)

/**
 * Polls a UI source until it reports a committed, readable reader page.
 *
 * The clock is inclusive of everything that delays the source on the measuring thread (for example
 * a blocking read or an `am start`), so a stalled UI cannot be hidden. The source is only asked for
 * the reader-page accessibility description; visible text is validated by [ReadablePageContract]
 * and then dropped, which keeps book content out of timings and logs.
 */
class FirstReadableFrameProbe(
    private val timeoutMs: Long,
    private val pollIntervalMs: Long = 10,
    private val nowNs: () -> Long = { System.nanoTime() },
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
) {
    fun awaitFirstReadable(readDescription: () -> CharSequence?): MeasuredReadablePage {
        require(timeoutMs > 0) { "timeoutMs must be positive" }
        require(pollIntervalMs >= 0) { "pollIntervalMs must not be negative" }
        val startedNs = nowNs()
        val deadlineNs = startedNs + timeoutMs * 1_000_000
        var polls = 0
        while (true) {
            polls += 1
            val page = ReadablePageContract.parse(readDescription())
            if (page != null) {
                return MeasuredReadablePage(
                    page = page,
                    elapsedMs = (nowNs() - startedNs) / 1_000_000.0,
                    polls = polls,
                )
            }
            val now = nowNs()
            if (now >= deadlineNs) {
                throw ReadableFrameTimeout(
                    "Reader did not expose a readable page within ${timeoutMs}ms " +
                        "($polls polls). A shelf/cover, loading placeholder, empty source range or " +
                        "missing page description cannot stop the first-interactive-frame clock.",
                )
            }
            sleeper(minOf(pollIntervalMs, ((deadlineNs - now) / 1_000_000).coerceAtLeast(1)))
        }
    }
}
