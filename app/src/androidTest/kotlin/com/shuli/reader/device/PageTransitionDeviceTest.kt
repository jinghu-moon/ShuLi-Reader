package com.shuli.reader.device

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.shuli.reader.data.PageTurnSpeed
import com.shuli.reader.ui.reader.FrozenPage
import com.shuli.reader.ui.reader.PageTransitionBind
import com.shuli.reader.ui.reader.PageTransitionBoundaries
import com.shuli.reader.ui.reader.PageTransitionController
import com.shuli.reader.ui.reader.PageTransitionDegradeReason
import com.shuli.reader.ui.reader.PageTransitionEffect
import com.shuli.reader.ui.reader.PageTransitionHost
import com.shuli.reader.ui.reader.PageTransitionId
import com.shuli.reader.ui.reader.PageTransitionPageSource
import com.shuli.reader.ui.reader.PageTransitionPolicy
import com.shuli.reader.ui.reader.PageTransitionSource
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * V02 on-device evidence (`everyTransitionCommitsOnce`).
 *
 * A real Compose host (same empty-rule + exported ComponentActivity shell launch as V01) renders
 * all seven effects from frozen page snapshots. Every effect is driven by real touch injection
 * (hot-zone tap, rapid double tap in one injection, reversed drag past half, system back key) and
 * volume keys; reducers (reduce motion / e-ink / low-end) are exercised through the production
 * policy. Late-neighbor, background interruption and back-at-book-start are separate journeys.
 * All waits are bounded (<= 15 s) and the class has a hard per-test timeout so a stuck Compose
 * or IME wait can never hold the shared device lock.
 */
@RunWith(AndroidJUnit4::class)
class PageTransitionDeviceTest {

    @get:Rule(order = 0)
    val globalTimeout: Timeout = Timeout.seconds(240)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var hostActivity: ComponentActivity? = null
    private var scenarios: List<Scenario> = emptyList()
    private var scenarioIndex by mutableIntStateOf(0)

    private class Scenario(
        val effect: PageTransitionEffect,
        val policy: PageTransitionPolicy,
        val source: PageTransitionPageSource,
    ) {
        val controller = PageTransitionController(policy)
        val exitRequested = AtomicInteger()
    }

    private class BookTransitionSource(
        private val pageCount: Int,
        private val startIndex: Int,
        private val chapter: Int = 0,
    ) : PageTransitionPageSource {
        private val pages: List<FrozenPage> = (0 until pageCount).map { frozenPage(chapter, it) }
        val loads = AtomicInteger()

        override fun load(current: FrozenPage?): PageTransitionBind {
            loads.incrementAndGet()
            val index = current?.id?.pageIndex ?: startIndex
            return PageTransitionBind(
                current = pages[index],
                previous = pages.getOrNull(index - 1),
                next = pages.getOrNull(index + 1),
                layoutVersion = 1,
                boundaries = PageTransitionBoundaries(
                    atBookStart = index == 0,
                    atBookEnd = index == pageCount - 1,
                ),
            )
        }
    }

    private class GatedNextSource(
        private val pageCount: Int,
        private val startIndex: Int,
        private val nextReady: AtomicBoolean,
    ) : PageTransitionPageSource {
        private val pages: List<FrozenPage> = (0 until pageCount).map { frozenPage(0, it) }

        override fun load(current: FrozenPage?): PageTransitionBind {
            val index = current?.id?.pageIndex ?: startIndex
            val next = pages.getOrNull(index + 1)?.takeIf { nextReady.get() }
            return PageTransitionBind(
                current = pages[index],
                previous = pages.getOrNull(index - 1),
                next = next,
                layoutVersion = 1,
                boundaries = PageTransitionBoundaries(atBookStart = index == 0, atBookEnd = index == pageCount - 1),
            )
        }
    }

    private companion object {
        const val LAYOUT = 1
        val WAIT_MS = 15_000L
        val summaries = CopyOnWriteArrayList<String>()

        @JvmStatic
        @AfterClass
        fun flushSummaries() {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val file = File(context.filesDir, "v02-device-summary.txt")
            file.writeText(summaries.joinToString("\n", postfix = if (summaries.isEmpty()) "" else "\n"))
        }

        fun frozenPage(chapter: Int, index: Int, layoutVersion: Int = LAYOUT): FrozenPage = FrozenPage(
            id = PageTransitionId(chapter, index, index * 1_000, index * 1_000 + 1_000),
            title = "第 ${index + 1} 页 山桥灯火",
            lines = (0 until 8).map { line ->
                "第${index}页第${line + 1}行 风从山桥来，船灯照着江面。"
            },
            layoutVersion = layoutVersion,
            snapshotId = chapter * 1_000L + index + 1L,
        )
    }

    @After
    fun tearDown() {
        hostActivity?.let { activity ->
            runCatching { InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.finish() } }
        }
        hostActivity = null
        runShell("input keyevent KEYCODE_HOME")
    }

    private fun runShell(command: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            .use { it.readBytes().toString(Charsets.UTF_8) }
    }

    /** Launches the exported debug host activity through the shell, as the other UI tests do. */
    private fun launchHostActivity(): ComponentActivity {
        val output = runShell(
            "am start -W -f 0x10000000 -n ${context.packageName}/androidx.activity.ComponentActivity",
        )
        assertTrue(
            "shell launch of the host activity failed: $output",
            output.contains("Status: ok") || output.contains("Activity:"),
        )
        val deadline = System.nanoTime() + 10_000_000_000L
        var found: ComponentActivity? = null
        while (found == null && System.nanoTime() < deadline) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                found = ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<ComponentActivity>()
                    .firstOrNull { it.javaClass.name == "androidx.activity.ComponentActivity" }
            }
            if (found == null) Thread.sleep(100)
        }
        val activity = found
        assertNotNull("host activity must reach RESUMED", activity)
        hostActivity = activity
        return activity!!
    }

    private fun mount(activity: ComponentActivity) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            activity.setContent {
                val idx = scenarioIndex
                val list = scenarios
                if (idx in list.indices) {
                    val scenario = list[idx]
                    key(scenario) {
                        PageTransitionHost(
                            controller = scenario.controller,
                            source = scenario.source,
                            policy = scenario.policy,
                            onExit = {
                                scenario.exitRequested.incrementAndGet()
                                activity.finish()
                            },
                        )
                    }
                }
            }
        }
    }

    private fun statusText(): String {
        val nodes = composeRule.onAllNodesWithTag("page-transition-status", useUnmergedTree = true)
            .fetchSemanticsNodes()
        val node = nodes.firstOrNull() ?: return ""
        return node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.joinToString("") { it.text }
    }

    private fun currentLayerDescription(): String {
        val nodes = composeRule.onAllNodesWithTag("page-transition-current", useUnmergedTree = true)
            .fetchSemanticsNodes()
        val node = nodes.firstOrNull() ?: return ""
        return node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.joinToString(" ")
    }

    private fun surface() = composeRule.onNodeWithTag("page-transition-surface", useUnmergedTree = true)

    private fun isIdle(s: Scenario): Boolean =
        s.controller.activeTurn == null &&
            s.controller.dragPreview == null &&
            s.controller.currentFrame() == null &&
            s.controller.pendingDirection == null

    private fun awaitIdle(s: Scenario, timeoutMs: Long = WAIT_MS) {
        composeRule.waitUntil(timeoutMs) { isIdle(s) }
    }

    private fun tapNext(s: Scenario) {
        val vertical = s.effect == PageTransitionEffect.UP_DOWN
        surface().performTouchInput {
            if (vertical) click(Offset(width * 0.5f, height * 0.88f)) else click(Offset(width * 0.88f, height * 0.5f))
        }
    }

    private fun awaitUiShows(s: Scenario, label: String, timeoutMs: Long = 10_000) {
        composeRule.waitUntil(timeoutMs) {
            val page = s.controller.committedPage
            val commits = s.controller.stats.commits
            page != null && isIdle(s) &&
                statusText().contains("page=0:${page.id.pageIndex}") &&
                statusText().contains("commits=$commits") &&
                statusText().contains("blankFrames=0") &&
                currentLayerDescription().contains("frozen=${page.snapshotId}")
        }
        val text = statusText()
        val page = s.controller.committedPage!!
        val commits = s.controller.stats.commits
        assertTrue("$label: status must show committed page ${page.id.pageIndex}: $text", text.contains("page=0:${page.id.pageIndex}"))
        assertTrue("$label: status must show commits=$commits: $text", text.contains("commits=$commits"))
        assertTrue("$label: status must show blankFrames=0: $text", text.contains("blankFrames=0"))
        val desc = currentLayerDescription()
        assertTrue("$label: current layer must render frozen snapshot ${page.snapshotId}: $desc", desc.contains("frozen=${page.snapshotId}"))
    }

    private fun awaitInitial(s: Scenario, startIndex: Int) {
        composeRule.waitUntil(WAIT_MS) {
            val page = s.controller.committedPage
            page != null && page.id.pageIndex == startIndex && isIdle(s) &&
                statusText().contains("page=0:$startIndex") &&
                currentLayerDescription().contains("frozen=${page.snapshotId}")
        }
        assertEquals("initial page", startIndex, s.controller.committedPage!!.id.pageIndex)
        assertEquals("initial commits", 0, s.controller.stats.commits)
        assertEquals("initial blank frames", 0, s.controller.stats.blankFrames)
    }

    private fun logSummary(tag: String, summary: String) {
        println(summary)
        Log.i(tag, summary)
        summaries += summary
    }

    @Test
    fun everyTransitionCommitsOnce() {
        val list = PageTransitionEffect.entries.map { effect ->
            Scenario(
                effect = effect,
                policy = PageTransitionPolicy(effect = effect, pageTurnSpeed = PageTurnSpeed.Slow),
                source = BookTransitionSource(pageCount = 16, startIndex = 1),
            )
        }
        scenarios = list
        scenarioIndex = 0
        val activity = launchHostActivity()
        mount(activity)
        for ((index, s) in list.withIndex()) {
            scenarioIndex = index
            awaitInitial(s, startIndex = 1)
            val effect = s.effect
            val history = s.controller.history
            val initialPage = s.controller.committedPage!!

            // 1) Hot-zone tap (right for horizontal effects, bottom for UP_DOWN): exactly one page.
            tapNext(s)
            composeRule.waitUntil(WAIT_MS) { s.controller.stats.commits == 1 }
            awaitIdle(s)
            val afterTap = s.controller.committedPage!!
            assertEquals("$effect hot-zone tap must advance exactly one page", initialPage.id.pageIndex + 1, afterTap.id.pageIndex)
            assertTrue("$effect hot-zone tap source", s.controller.history.single().source == PageTransitionSource.TAP)
            assertEquals("$effect hot-zone tap history", 1, s.controller.history.size)
            if (effect == PageTransitionEffect.NONE) {
                assertEquals("$effect NONE must not animate", 0, s.controller.stats.animationFrames)
            } else {
                assertTrue("$effect must render animation frames", s.controller.stats.animationFrames > 0)
                assertTrue("$effect must complete an animation", s.controller.stats.completedAnimations == 1)
            }
            awaitUiShows(s, "$effect hot-zone tap")

            // 2) Rapid double tap inside one injection (the second lands during/right after the first).
            val commitsBeforeDouble = s.controller.stats.commits
            val pageBeforeDouble = s.controller.committedPage!!.id.pageIndex
            surface().performTouchInput {
                val vertical = effect == PageTransitionEffect.UP_DOWN
                val point = if (vertical) Offset(width * 0.5f, height * 0.88f) else Offset(width * 0.88f, height * 0.5f)
                click(point)
                advanceEventTime(60)
                click(point)
            }
            composeRule.waitUntil(WAIT_MS) { s.controller.stats.commits > commitsBeforeDouble }
            composeRule.waitUntil(WAIT_MS) {
                s.controller.stats.commits > commitsBeforeDouble && isIdle(s)
            }
            val doubleDelta = s.controller.stats.commits - commitsBeforeDouble
            assertTrue("$effect rapid double tap may commit one or two pages, never more: $doubleDelta", doubleDelta in 1..2)
            assertEquals(
                "$effect rapid double tap pages must match commits (no skipping)",
                pageBeforeDouble + doubleDelta,
                s.controller.committedPage!!.id.pageIndex,
            )
            awaitUiShows(s, "$effect rapid double tap")
            Thread.sleep(300)
            composeRule.waitForIdle()
            assertEquals(
                "$effect rapid double tap must not commit late again",
                commitsBeforeDouble + doubleDelta,
                s.controller.stats.commits,
            )

            // 3) Drag past half then reverse under the threshold: zero movement, one cancel.
            val commitsBeforeDrag = s.controller.stats.commits
            val cancelsBeforeDrag = s.controller.stats.cancels
            val pageBeforeDrag = s.controller.committedPage!!.id.pageIndex
            surface().performTouchInput {
                if (effect == PageTransitionEffect.UP_DOWN) {
                    val x = width * 0.5f
                    down(Offset(x, height * 0.85f))
                    advanceEventTime(80)
                    moveTo(Offset(x, height * 0.20f))
                    advanceEventTime(250)
                    moveTo(Offset(x, height * 0.65f))
                    advanceEventTime(350)
                    up()
                } else {
                    val y = height * 0.4f
                    down(Offset(width * 0.85f, y))
                    advanceEventTime(80)
                    moveTo(Offset(width * 0.20f, y))
                    advanceEventTime(250)
                    moveTo(Offset(width * 0.65f, y))
                    advanceEventTime(350)
                    up()
                }
            }
            awaitIdle(s)
            composeRule.waitUntil(5_000) { s.controller.stats.cancels == cancelsBeforeDrag + 1 }
            assertEquals("$effect reversed drag must not commit", commitsBeforeDrag, s.controller.stats.commits)
            assertEquals("$effect reversed drag keeps the page", pageBeforeDrag, s.controller.committedPage!!.id.pageIndex)
            awaitUiShows(s, "$effect reversed drag")

            // 4) VolumeDown (default forward) turns exactly one page.
            val commitsBeforeVolume = s.controller.stats.commits
            val pageBeforeVolume = s.controller.committedPage!!.id.pageIndex
            runShell("input keyevent KEYCODE_VOLUME_DOWN")
            composeRule.waitUntil(WAIT_MS) { s.controller.stats.commits == commitsBeforeVolume + 1 }
            awaitIdle(s)
            assertEquals("$effect VolumeDown must advance exactly one page", pageBeforeVolume + 1, s.controller.committedPage!!.id.pageIndex)
            assertEquals("$effect volume key source", PageTransitionSource.VOLUME_KEY, s.controller.history.last().source)
            awaitUiShows(s, "$effect volume key")

            // 5) System back key (edge/back event) on a later page turns exactly one page backward.
            val commitsBeforeBack = s.controller.stats.commits
            val pageBeforeBack = s.controller.committedPage!!.id.pageIndex
            runShell("input keyevent KEYCODE_BACK")
            composeRule.waitUntil(WAIT_MS) { s.controller.stats.commits == commitsBeforeBack + 1 }
            awaitIdle(s)
            assertEquals("$effect back must turn exactly one page backward", pageBeforeBack - 1, s.controller.committedPage!!.id.pageIndex)
            assertEquals("$effect back source", PageTransitionSource.BACK_EDGE, s.controller.history.last().source)
            assertEquals("$effect back must not exit on a later page", 0, s.exitRequested.get())
            awaitUiShows(s, "$effect back edge")

            val stats = s.controller.stats
            assertEquals("$effect blank frames must be zero", 0, stats.blankFrames)
            assertEquals("$effect duplicate commits must be zero", 0, stats.duplicateCommitsRejected)
            assertEquals("$effect stale animation callbacks must be zero", 0, stats.staleAnimationCallbacksIgnored)
            assertEquals("$effect only the reversed drag cancels", 1, stats.cancels)
            assertEquals("$effect interrupts", 0, stats.interrupts)
            assertEquals("$effect downgrades", 0, stats.downgrades.size)
            assertTrue("$effect total commits ${stats.commits} must stay within 4..5", stats.commits in 4..5)
            if (effect == PageTransitionEffect.NONE) {
                assertEquals("$effect NONE immediate commits", stats.commits, stats.immediateCommits)
                assertEquals("$effect NONE must not complete animations", 0, stats.completedAnimations)
                assertEquals("$effect NONE animation frames", 0, stats.animationFrames)
            } else {
                assertTrue("$effect must complete animations: ${stats.completedAnimations}", stats.completedAnimations >= 3)
                assertTrue("$effect animation frames: ${stats.animationFrames}", stats.animationFrames > 0)
                assertTrue("$effect animation duration: ${stats.animationMs}", stats.animationMs > 0)
                assertEquals("$effect immediate commits must be zero", 0, stats.immediateCommits)
            }
            logSummary(
                "V02-device",
                "[V02-device] effect=$effect commits=${stats.commits} blankFrames=${stats.blankFrames} " +
                    "duplicate=${stats.duplicateCommitsRejected} staleCallbacks=${stats.staleAnimationCallbacksIgnored} " +
                    "cancels=${stats.cancels} animationFrames=${stats.animationFrames} animationMs=${stats.animationMs} " +
                    "completedAnimations=${stats.completedAnimations} immediate=${stats.immediateCommits} " +
                    "pageAfter=${s.controller.committedPage!!.id.pageIndex} doubleDelta=$doubleDelta " +
                    "history=${s.controller.history.joinToString("|") { "${it.source}:${it.effect}:${it.target.pageIndex}" }}",
            )
        }
    }

    @Test
    fun degradedPoliciesStillCommitOnce() {
        val list = mutableListOf<Pair<String, Scenario>>()
        for (effect in PageTransitionEffect.entries) {
            list += "reduceMotion" to Scenario(
                effect = effect,
                policy = PageTransitionPolicy(effect = effect, reduceMotion = true),
                source = BookTransitionSource(pageCount = 8, startIndex = 1),
            )
            list += "eInk" to Scenario(
                effect = effect,
                policy = PageTransitionPolicy(effect = effect, eInk = true),
                source = BookTransitionSource(pageCount = 8, startIndex = 1),
            )
            list += "lowEnd" to Scenario(
                effect = effect,
                policy = PageTransitionPolicy(effect = effect, lowEndDevice = true),
                source = BookTransitionSource(pageCount = 8, startIndex = 1),
            )
        }
        scenarios = list.map { it.second }
        scenarioIndex = 0
        val activity = launchHostActivity()
        mount(activity)
        for ((index, entry) in list.withIndex()) {
            val (mode, s) = entry
            scenarioIndex = index
            awaitInitial(s, startIndex = 1)
            val resolved = s.controller.resolve()
            tapNext(s)
            val expectedImmediate = mode == "reduceMotion" || mode == "eInk"
            composeRule.waitUntil(WAIT_MS) { s.controller.stats.commits == 1 }
            awaitIdle(s)
            assertEquals("$mode/$s.effect tap must advance one page", 2, s.controller.committedPage!!.id.pageIndex)
            awaitUiShows(s, "$mode/${s.effect}")
            val stats = s.controller.stats
            when (mode) {
                "reduceMotion" -> {
                    assertEquals("reduceMotion must resolve to NONE", PageTransitionEffect.NONE, resolved.effect)
                    assertTrue("reduceMotion must disable animation", !resolved.animationsEnabled)
                    assertTrue("reduceMotion must be recorded", PageTransitionDegradeReason.REDUCE_MOTION in resolved.reasons)
                }
                "eInk" -> {
                    assertEquals("eInk must resolve to NONE", PageTransitionEffect.NONE, resolved.effect)
                    assertTrue("eInk must disable animation", !resolved.animationsEnabled)
                    assertTrue("eInk must request a flash", resolved.eInkFlash)
                    if (s.effect != PageTransitionEffect.NONE) {
                        assertTrue("eInk must be recorded", PageTransitionDegradeReason.E_INK in resolved.reasons)
                    }
                }
                else -> {
                    if (s.effect == PageTransitionEffect.SIMULATION) {
                        assertEquals("lowEnd simulation must fall back to FADE", PageTransitionEffect.FADE, resolved.effect)
                        assertTrue("lowEnd simulation must be recorded", PageTransitionDegradeReason.LOW_END_SIMULATION in resolved.reasons)
                    } else if (s.effect != PageTransitionEffect.NONE) {
                        assertEquals("lowEnd keeps $s.effect", s.effect, resolved.effect)
                    }
                    if (s.effect != PageTransitionEffect.NONE) {
                        assertTrue("lowEnd must simplify shadows", resolved.simplifiedShadows)
                    }
                }
            }
            if (expectedImmediate) {
                assertEquals("$mode/$s.effect must commit immediately", 1, stats.immediateCommits)
                assertEquals("$mode/$s.effect must not animate frames", 0, stats.animationFrames)
                assertEquals("$mode/$s.effect must not complete animations", 0, stats.completedAnimations)
            } else {
                if (s.effect == PageTransitionEffect.NONE) {
                    assertEquals("lowEnd/NONE is already immediate", 1, stats.immediateCommits)
                    assertEquals("lowEnd/NONE frames", 0, stats.animationFrames)
                } else {
                    assertEquals("lowEnd/$s.effect must animate", 1, stats.completedAnimations)
                    assertTrue("lowEnd/$s.effect frames", stats.animationFrames > 0)
                }
            }
            assertEquals("$mode/$s.effect commits", 1, stats.commits)
            assertEquals("$mode/$s.effect blank frames", 0, stats.blankFrames)
            assertEquals("$mode/$s.effect duplicate commits", 0, stats.duplicateCommitsRejected)
            assertEquals("$mode/$s.effect cancels", 0, stats.cancels)
            when (mode) {
                "reduceMotion" -> assertEquals("reduceMotion downgrade count", 1, stats.downgrades[PageTransitionDegradeReason.REDUCE_MOTION] ?: 0)
                "eInk" -> if (s.effect != PageTransitionEffect.NONE) {
                    assertEquals("eInk downgrade count", 1, stats.downgrades[PageTransitionDegradeReason.E_INK] ?: 0)
                }
                else -> if (s.effect != PageTransitionEffect.NONE) {
                    assertEquals("lowEnd downgrade count for ${s.effect}", 1, stats.downgradesByEffect[s.effect] ?: 0)
                }
            }
            logSummary(
                "V02-device",
                "[V02-device] degrade mode=$mode requested=${s.effect} effective=${resolved.effect} " +
                    "reasons=${resolved.reasons.joinToString("+") { it.name }} commits=${stats.commits} " +
                    "blankFrames=${stats.blankFrames} duplicate=${stats.duplicateCommitsRejected} " +
                    "frames=${stats.animationFrames} immediate=${stats.immediateCommits}",
            )
        }
    }

    @Test
    fun lateNeighborWaitsThenCommitsOnce() {
        val nextReady = AtomicBoolean(false)
        val s = Scenario(
            effect = PageTransitionEffect.COVER,
            policy = PageTransitionPolicy(effect = PageTransitionEffect.COVER, pageTurnSpeed = PageTurnSpeed.Slow),
            source = GatedNextSource(pageCount = 8, startIndex = 0, nextReady = nextReady),
        )
        scenarios = listOf(s)
        scenarioIndex = 0
        val activity = launchHostActivity()
        mount(activity)
        awaitInitial(s, startIndex = 0)

        tapNext(s)
        composeRule.waitUntil(10_000) { s.controller.pendingDirection != null }
        composeRule.waitUntil(5_000) { statusText().contains("pending=Next") }
        Thread.sleep(500)
        assertEquals("missing neighbor must keep the current page", 0, s.controller.committedPage!!.id.pageIndex)
        assertEquals("missing neighbor must not commit", 0, s.controller.stats.commits)
        assertTrue("waiting must keep the current frozen layer", currentLayerDescription().contains("frozen=1"))
        assertTrue("waiting must be announced: ${statusText()}", statusText().contains("pending=Next"))

        // The neighbor arrives late: the single pending turn starts and commits exactly one page.
        nextReady.set(true)
        composeRule.waitUntil(WAIT_MS) { s.controller.stats.commits == 1 }
        awaitIdle(s)
        assertEquals("late neighbor must advance exactly one page", 1, s.controller.committedPage!!.id.pageIndex)
        assertEquals("late neighbor history", 1, s.controller.history.size)
        assertEquals("late neighbor source", PageTransitionSource.PENDING, s.controller.history.single().source)
        awaitUiShows(s, "late neighbor")
        assertEquals("late neighbor blank frames", 0, s.controller.stats.blankFrames)
        assertEquals("late neighbor duplicate commits", 0, s.controller.stats.duplicateCommitsRejected)
        Thread.sleep(400)
        composeRule.waitForIdle()
        assertEquals("late neighbor must not commit twice", 1, s.controller.stats.commits)
        logSummary(
            "V02-device",
            "[V02-device] lateNeighbor commits=${s.controller.stats.commits} blankFrames=${s.controller.stats.blankFrames} " +
                "duplicate=${s.controller.stats.duplicateCommitsRejected} page=${s.controller.committedPage!!.id.pageIndex} " +
                "waitedBeforeNeighbor=true",
        )
    }

    @Test
    fun backgroundMidAnimationCancelsWithZeroMovement() {
        val s = Scenario(
            effect = PageTransitionEffect.SLIDE,
            // Slow + extra duration widens the real-time window in which HOME interrupts the turn.
            policy = PageTransitionPolicy(
                effect = PageTransitionEffect.SLIDE,
                pageTurnSpeed = PageTurnSpeed.Slow,
                animationDurationOverrideMs = 5_000,
            ),
            source = BookTransitionSource(pageCount = 8, startIndex = 1),
        )
        scenarios = listOf(s)
        scenarioIndex = 0
        val activity = launchHostActivity()
        mount(activity)
        awaitInitial(s, startIndex = 1)

        // Start the turn with a real Compose touch while the test frame clock is paused, so the
        // 5 s animation is still in flight when the shell sends HOME (a real lifecycle pause).
        composeRule.mainClock.autoAdvance = false
        try {
            tapNext(s)
            val startDeadline = System.nanoTime() + 8_000_000_000L
            while (System.nanoTime() < startDeadline && s.controller.activeTurn == null && s.controller.stats.commits == 0) {
                Thread.sleep(20)
            }
            val startDiagnostics = "active=${s.controller.activeTurn != null} commits=${s.controller.stats.commits} " +
                "frames=${s.controller.stats.animationFrames} page=${s.controller.committedPage?.id?.pageIndex}"
            assertTrue("real tap must start the animation before backgrounding: $startDiagnostics", s.controller.activeTurn != null)
            // The test clock is paused; advance it explicitly so at least one real animation
            // frame is rendered while the 5 s turn is still in flight, then background it.
            var advancedFrames = 0
            while (advancedFrames < 10 && s.controller.activeTurn != null && s.controller.stats.animationFrames == 0) {
                composeRule.mainClock.advanceTimeByFrame()
                Thread.sleep(20)
                advancedFrames++
            }
            assertTrue(
                "a real animation frame must render before backgrounding: " +
                    "advanced=$advancedFrames frames=${s.controller.stats.animationFrames} " +
                    "active=${s.controller.activeTurn != null}",
                s.controller.stats.animationFrames > 0 && s.controller.activeTurn != null,
            )
            runShell("input keyevent KEYCODE_HOME")
            val deadline = System.nanoTime() + 15_000_000_000L
            while (System.nanoTime() < deadline && !(s.controller.activeTurn == null && s.controller.stats.cancels >= 1)) {
                Thread.sleep(50)
            }
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        val diagnostics = "active=${s.controller.activeTurn != null} pending=${s.controller.pendingDirection} " +
            "cancels=${s.controller.stats.cancels} interrupts=${s.controller.stats.interrupts} " +
            "commits=${s.controller.stats.commits} frames=${s.controller.stats.animationFrames} " +
            "quick=${s.controller.stats.queuedRequests} waiting=${s.controller.stats.waitingRequests} " +
            "page=${s.controller.committedPage?.id?.pageIndex} lifecycle=${activity.lifecycle.currentState}"
        assertTrue("background must cancel the running animation: $diagnostics", s.controller.activeTurn == null && s.controller.stats.cancels >= 1)
        Thread.sleep(400)
        assertEquals("background mid-animation must produce zero commits", 0, s.controller.stats.commits)
        assertEquals("background mid-animation keeps the committed page", 1, s.controller.committedPage!!.id.pageIndex)
        assertTrue("background must cancel the running animation", s.controller.stats.cancels >= 1)
        assertTrue("some animation frames were rendered before the pause", s.controller.stats.animationFrames > 0)
        assertTrue("background counts an interrupt", s.controller.stats.interrupts >= 1)

        // Resume the same host activity: the cancelled animation's late callback must never commit.
        val resume = runShell("am start -W -n ${context.packageName}/androidx.activity.ComponentActivity")
        assertTrue("resume launch failed: $resume", resume.contains("Status: ok") || resume.contains("Activity:"))
        composeRule.waitUntil(WAIT_MS) {
            statusText().isNotEmpty() && currentLayerDescription().contains("frozen=2") && isIdle(s)
        }
        Thread.sleep(1_200)
        assertEquals("cancelled animation must not commit late", 0, s.controller.stats.commits)
        assertEquals("page stays at the committed page after resume", 1, s.controller.committedPage!!.id.pageIndex)
        assertEquals("stable blank frame count", 0, s.controller.stats.blankFrames)
        logSummary(
            "V02-device",
            "[V02-device] backgroundInterrupt commits=${s.controller.stats.commits} cancels=${s.controller.stats.cancels} " +
                "interrupts=${s.controller.stats.interrupts} animationFrames=${s.controller.stats.animationFrames} " +
                "page=${s.controller.committedPage!!.id.pageIndex} lateCallbackCommitted=false",
        )
    }

    @Test
    fun backAtBookStartExitsInsteadOfTurning() {
        val s = Scenario(
            effect = PageTransitionEffect.COVER,
            policy = PageTransitionPolicy(effect = PageTransitionEffect.COVER, pageTurnSpeed = PageTurnSpeed.Fast),
            source = BookTransitionSource(pageCount = 8, startIndex = 0),
        )
        scenarios = listOf(s)
        scenarioIndex = 0
        val activity = launchHostActivity()
        mount(activity)
        awaitInitial(s, startIndex = 0)

        runShell("input keyevent KEYCODE_BACK")
        composeRule.waitUntil(10_000) { s.exitRequested.get() == 1 }
        composeRule.waitUntil(10_000) { s.controller.stats.backExits == 1 }
        Thread.sleep(300)
        assertEquals("back at book start must not commit a turn", 0, s.controller.stats.commits)
        assertEquals("back at book start keeps page 0", 0, s.controller.committedPage!!.id.pageIndex)
        assertEquals("back at book start exits exactly once", 1, s.exitRequested.get())
        assertEquals("back exit is counted", 1, s.controller.stats.backExits)
        assertEquals("no back turn is counted at the book start", 0, s.controller.stats.backTurns)
        assertTrue("host activity exits on back at book start", activity.isFinishing || activity.isDestroyed)
        logSummary(
            "V02-device",
            "[V02-device] backAtBookStart exits=${s.exitRequested.get()} backExits=${s.controller.stats.backExits} " +
                "commits=${s.controller.stats.commits} page=${s.controller.committedPage!!.id.pageIndex}",
        )
    }
}
