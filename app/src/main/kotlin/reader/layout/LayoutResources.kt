package reader.layout

/**
 * L06 mutable-resource ownership.
 *
 * A layout worker thread exclusively owns its mutable layout state: the font probe
 * (`GlyphMetrics`, with its `Paint` on Android), the cancellation signal and the reusable
 * [ParagraphScratch]. Only frozen results ([TextLine], [ParagraphLineRange]) may cross
 * threads; a returned line never aliases scratch arrays.
 *
 * The reusable paragraph scratch is charged by array payload bytes. It may grow temporarily
 * for one layout (for example a huge paragraph that bypasses the streaming window), but after
 * the call it is shrunk back under [DEFAULT_SCRATCH_BUDGET_BYTES], so a short chapter after a
 * huge paragraph cannot keep a multi-megabyte workspace alive on the thread.
 */
const val DEFAULT_SCRATCH_BUDGET_BYTES: Long = 256L * 1024L

/**
 * L06 cooperative cancellation for long paragraph layout. It is polled on the layout worker
 * thread; when it returns true, or the thread's interrupt status is set, [ParagraphLayouter]
 * stops with [java.util.concurrent.CancellationException] and releases oversized scratch
 * buffers before the exception leaves the call.
 */
fun interface LayoutCancelSignal {
    fun isCancelled(): Boolean
}
