package reader.layout

enum class PageDemandKind(val rank: Int) {
    CURRENT_SCREEN(0),
    ADJACENT_PAGE(1),
    ACTIVE_SPEECH(2),
    TARGET_PREFIX(3),
    REMAINING_CHAPTERS(4),
}

enum class PageDisplayNeed { PERCENT_ONLY, CHAPTER_ONLY, GLOBAL_PAGE }

data class PageCountKey(
    val bookId: String,
    val textRevision: String,
    val structureRevision: String,
    val layoutKey: String,
    val chapterId: String,
)

data class PageCountDemand(
    val key: PageCountKey,
    val kind: PageDemandKind,
    val slotId: String,
    val targetPage: Long? = null,
)

data class BatchCost(val cpuUnits: Int, val ioUnits: Int, val candidateBatches: Int = 1) {
    init {
        require(cpuUnits >= 0 && ioUnits >= 0) { "batch cost must not be negative" }
        require(cpuUnits + ioUnits > 0) { "a batch must consume CPU or I/O" }
    }
}

interface PageCountWork {
    val totalBatches: Int
    fun cost(batchIndex: Int): BatchCost
}

sealed class PageRequestResult {
    data class Created(val jobId: Long) : PageRequestResult()
    data class Merged(val jobId: Long, val waiterCount: Int) : PageRequestResult()
    data class AlreadyKnown(val key: PageCountKey) : PageRequestResult()
    data class Rejected(val reason: String) : PageRequestResult()
}

enum class PageJobState { QUEUED, RUNNING, PAUSED, COMPLETED, CANCELLED }

data class PageCountJob(
    val id: Long,
    val key: PageCountKey,
    val kind: PageDemandKind,
    val waiters: Map<String, PageDemandKind>,
    val executedBatches: Int,
    val totalBatches: Int,
    val state: PageJobState,
    val pauseReason: String? = null,
    val cancelReason: String? = null,
) {
    val waiterCount: Int get() = waiters.size
}

data class BatchExecution(
    val jobId: Long,
    val key: PageCountKey,
    val batchIndex: Int,
    val cost: BatchCost,
)

data class SchedulerTickResult(
    val tick: Long,
    val executed: List<BatchExecution>,
    val cpuUsed: Int,
    val ioUsed: Int,
    val completedJobIds: List<Long>,
    val cancelledJobIds: List<Long>,
    val skippedPaused: Int,
    val skippedBudget: Int,
)

/**
 * H04 on-demand pagination scheduler (pure deterministic model:
 * `overlappingDemandsShareOneJob`).
 *
 * - Demands for the same key (book/text/structure/layout/chapter) merge into one job and one
 *   work allocation; waiters are tracked per slot and the job takes the highest-priority waiter.
 * - Percentage-only display never traverses the book; global-page/current/output demands submit
 *   only what they need. Current screen > adjacent page > active speech > target prefix >
 *   remaining chapters.
 * - CPU and I/O budgets are independent per tick; a job that cannot fit is skipped so a
 *   lower-priority job may still use the other budget. Every batch is a cancellation checkpoint.
 * - Pause/background only stop background work; navigation/submission is never blocked.
 * - Missing chapters are scheduled after import seal (deduplicated/merged), while already known
 *   chapters are skipped; a job with no demand (all waiters hidden) is stopped.
 */
class PaginationScheduler(
    private val cpuBudgetPerTick: Int,
    private val ioBudgetPerTick: Int,
    private val workFactory: (PageCountKey) -> PageCountWork,
    private val isChapterComplete: (PageCountKey) -> Boolean = { false },
    /** Test/diagnostic hook checked before every candidate batch; true cancels that job. */
    private val cancelCheckpoint: ((jobId: Long, batchIndex: Int) -> Boolean)? = null,
) {
    init {
        require(cpuBudgetPerTick >= 0 && ioBudgetPerTick >= 0) { "budgets must not be negative" }
    }

    private class Job(
        val id: Long,
        val key: PageCountKey,
        val work: PageCountWork,
        val waiters: LinkedHashMap<String, PageDemandKind>,
    ) {
        var state: PageJobState = PageJobState.QUEUED
        var executed: Int = 0
        var pausedUser: Boolean = false
        var pausedBackground: Boolean = false
        var pauseReason: String? = null
        var cancelReason: String? = null
        val kind: PageDemandKind get() = waiters.values.minByOrNull { it.rank } ?: PageDemandKind.REMAINING_CHAPTERS
        val active: Boolean get() = state == PageJobState.QUEUED || state == PageJobState.RUNNING
    }

    private val jobsById = LinkedHashMap<Long, Job>()
    private var nextJobId = 1L
    private var tickCount = 0L

    fun requestDisplay(
        need: PageDisplayNeed,
        current: PageCountDemand,
        remaining: List<PageCountDemand> = emptyList(),
    ): List<PageRequestResult> = when (need) {
        PageDisplayNeed.PERCENT_ONLY -> emptyList()
        PageDisplayNeed.CHAPTER_ONLY -> listOf(submit(current))
        PageDisplayNeed.GLOBAL_PAGE -> listOf(submit(current)) + remaining.map { submit(it) }
    }

    fun submit(demand: PageCountDemand): PageRequestResult {
        require(demand.slotId.isNotBlank()) { "slotId must not be blank" }
        if (isChapterComplete(demand.key)) return PageRequestResult.AlreadyKnown(demand.key)
        val existing = jobsById.values.firstOrNull {
            it.key == demand.key && it.state != PageJobState.COMPLETED && it.state != PageJobState.CANCELLED
        }
        if (existing != null) {
            val previous = existing.waiters[demand.slotId]
            existing.waiters[demand.slotId] = if (previous == null || demand.kind.rank < previous.rank) demand.kind else previous
            return PageRequestResult.Merged(existing.id, existing.waiters.size)
        }
        val work = workFactory(demand.key)
        require(work.totalBatches > 0) { "work must contain at least one batch" }
        val id = nextJobId++
        val job = Job(id, demand.key, work, linkedMapOf(demand.slotId to demand.kind))
        jobsById[id] = job
        return PageRequestResult.Created(id)
    }

    /** A page turn always submits/merges a demand even while counting is paused/backgrounded. */
    fun onPageTurn(demand: PageCountDemand): PageRequestResult = submit(demand)

    /** A slot/tab/page stopped needing its count: remove its waiter and stop empty jobs. */
    fun onSlotHidden(slotId: String, key: PageCountKey? = null): List<Long> {
        val cancelled = ArrayList<Long>()
        for (job in jobsById.values) {
            if (!job.active && job.state != PageJobState.PAUSED) continue
            if (key != null && job.key != key) continue
            if (job.waiters.remove(slotId) != null && job.waiters.isEmpty()) {
                job.state = PageJobState.CANCELLED
                job.cancelReason = "no demand"
                cancelled += job.id
            }
        }
        return cancelled
    }

    fun cancel(jobId: Long, reason: String = "user"): Boolean {
        val job = jobsById[jobId] ?: return false
        if (job.state == PageJobState.COMPLETED || job.state == PageJobState.CANCELLED) return false
        job.state = PageJobState.CANCELLED
        job.cancelReason = reason
        return true
    }

    fun pause(jobId: Long, reason: String = "user pause"): Boolean {
        val job = jobsById[jobId] ?: return false
        if (!job.active && job.state != PageJobState.PAUSED) return false
        job.pausedUser = true
        job.state = PageJobState.PAUSED
        job.pauseReason = reason
        return true
    }

    fun resume(jobId: Long): Boolean {
        val job = jobsById[jobId] ?: return false
        if (!job.pausedUser) return false
        job.pausedUser = false
        if (!job.pausedBackground) {
            job.state = if (job.executed == 0) PageJobState.QUEUED else PageJobState.RUNNING
            job.pauseReason = null
        }
        return true
    }

    /** Background pauses all running work; explicit user pauses remain paused after returning. */
    fun setBackground(backgrounded: Boolean) {
        for (job in jobsById.values) {
            if (job.state == PageJobState.COMPLETED || job.state == PageJobState.CANCELLED) continue
            job.pausedBackground = backgrounded
            if (backgrounded) {
                job.state = PageJobState.PAUSED
                if (job.pauseReason == null) job.pauseReason = "background"
            } else if (!job.pausedUser && job.state == PageJobState.PAUSED) {
                job.state = if (job.executed == 0) PageJobState.QUEUED else PageJobState.RUNNING
                job.pauseReason = null
            }
        }
    }

    /** Import sealed: schedule missing chapters only; already-known/merged chapters are skipped. */
    fun onImportSealed(bookId: String, missingChapters: List<PageCountKey>): List<PageRequestResult> =
        missingChapters.map { key ->
            submit(PageCountDemand(key, PageDemandKind.REMAINING_CHAPTERS, slotId = "import-seal-$bookId"))
        }

    fun runTick(): SchedulerTickResult {
        tickCount++
        var cpuUsed = 0
        var ioUsed = 0
        val executed = ArrayList<BatchExecution>()
        val completed = ArrayList<Long>()
        val cancelled = ArrayList<Long>()
        var skippedPaused = 0
        var skippedBudget = 0
        val ordered = jobsById.values
            .filter {
                when (it.state) {
                    PageJobState.PAUSED -> { skippedPaused++; false }
                    PageJobState.QUEUED, PageJobState.RUNNING -> true
                    else -> false
                }
            }
            .sortedWith(compareBy<Job> { it.kind.rank }.thenBy { it.id })
        for (job in ordered) {
            while (job.active) {
                if (job.executed >= job.work.totalBatches) {
                    job.state = PageJobState.COMPLETED
                    completed += job.id
                    break
                }
                if (cancelCheckpoint?.invoke(job.id, job.executed) == true) {
                    job.state = PageJobState.CANCELLED
                    job.cancelReason = "batch checkpoint at ${job.executed}"
                    cancelled += job.id
                    break
                }
                val cost = job.work.cost(job.executed)
                if (cpuUsed + cost.cpuUnits > cpuBudgetPerTick || ioUsed + cost.ioUnits > ioBudgetPerTick) {
                    skippedBudget++
                    break
                }
                cpuUsed += cost.cpuUnits
                ioUsed += cost.ioUnits
                executed += BatchExecution(job.id, job.key, job.executed, cost)
                job.executed++
                job.state = PageJobState.RUNNING
                if (job.executed >= job.work.totalBatches) {
                    job.state = PageJobState.COMPLETED
                    completed += job.id
                    break
                }
            }
        }
        return SchedulerTickResult(
            tick = tickCount,
            executed = executed,
            cpuUsed = cpuUsed,
            ioUsed = ioUsed,
            completedJobIds = completed,
            cancelledJobIds = cancelled,
            skippedPaused = skippedPaused,
            skippedBudget = skippedBudget,
        )
    }

    fun job(jobId: Long): PageCountJob? = jobsById[jobId]?.let { snapshot(it) }

    fun jobs(): List<PageCountJob> = jobsById.values.map { snapshot(it) }

    private fun snapshot(job: Job): PageCountJob = PageCountJob(
        id = job.id,
        key = job.key,
        kind = job.kind,
        waiters = job.waiters.toMap(),
        executedBatches = job.executed,
        totalBatches = job.work.totalBatches,
        state = job.state,
        pauseReason = job.pauseReason,
        cancelReason = job.cancelReason,
    )
}
