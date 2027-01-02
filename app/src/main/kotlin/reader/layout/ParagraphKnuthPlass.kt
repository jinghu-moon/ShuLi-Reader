package reader.layout

import reader.layout.CjkRules.SPACE
import kotlin.math.abs

/**
 * 局部 Knuth–Plass DP 与末行防孤字修补（从 [ParagraphLayouter] 拆出）。
 * 相比旧版优化：
 * 1. `prefGlyphs` 前缀数组将末行字数查询降为 O(1)（消除内层 O(L²) 重扫）；
 * 2. 将 `badness`/`fit`/`baseDem` 提至 `for (prevF in 0..3)` 之外，消除 4× 重复立方计算；
 * 3. `avoidShortLastLine` 保留 `elasticPerMark`，避免拉回末行时静默丢失微压导致溢出。
 */
internal fun ParagraphLayouter.shouldTryLocalDp(sc: ParagraphScratch): Boolean {
    val count = sc.count
    if (count < 2 || sc.n > MAX_DP_GLYPHS || cfg.lineWidth <= 0f) return false
    val needLast = cfg.minLastLineGlyphs
    if (needLast > 1 && contentGlyphs(sc, sc.lineStarts[count - 1], sc.n) < needLast) return true
    val elasticTrigger = TRIGGER_ELASTIC_EM * em
    val maxStretchUnit = TRIGGER_STRETCH_EM * em
    for (li in 0 until count - 1) {
        if (sc.lineElastics[li] > elasticTrigger) return true
        val s = sc.lineStarts[li]
        val e = sc.lineEnds[li]
        val hang = sc.lineHangs[li]
        val indent = indentAt(s)
        val maxW = cfg.lineWidth - indent
        var lastIdx = e - 1
        while (lastIdx > s && (sc.cps[lastIdx] == SPACE || CjkRules.isDefaultIgnorable(sc.cps[lastIdx]))) lastIdx--
        val contentEnd = if (hang >= 0) hang else lastIdx + 1
        var nat = 0f
        var relaxable = 0f
        var totalW = 0f
        for (i in s until contentEnd) {
            var w = widthAt(sc, i, s)
            if (i == lastIdx && hang < 0) w = (w - endTrimOf(sc, i)).coerceAtLeast(0f)
            nat += w + (if (i > s) charGap(sc, i, s) else 0f)
            relaxable += sc.lt[i] + sc.rt[i]
            if (i > s) totalW += stretchWeight(sc, i - 1, i)
        }
        val leftover = maxW - nat - relaxable
        // 仅在真正超过单档舒适拉伸上限时触发 DP，避免常规行无谓进入 DP
        if (leftover > 0f && totalW > 0f && leftover > maxStretchUnit * 1.45f * totalW) return true
    }
    return false
}

internal fun ParagraphLayouter.computeGreedyDemerits(sc: ParagraphScratch): Double {
    var total = 0.0
    var prevFit = 1
    val count = sc.count
    for (li in 0 until count) {
        val s = sc.lineStarts[li]
        val e = sc.lineEnds[li]
        val hang = sc.lineHangs[li]
        val isLast = li == count - 1
        val maxW = cfg.lineWidth - indentAt(s)
        measureSegmentMetrics(sc, s, e, hang)
        val pen = if (isLast) 0.0 else breakPenalty(sc, e)
        evalBaseDemerits(sc, sc.segNat, maxW, sc.segStretch, sc.segElasticCap, isLast, contentGlyphs(sc, s, e), pen)
        val ld = if (sc.ldBaseDem >= INF_DEM) {
            INF_DEM
        } else {
            val adj = if (li > 0 && abs(prevFit - sc.ldFit) > 1) ADJ_DEMERITS else 0.0
            sc.ldBaseDem + adj
        }
        total += ld
        prevFit = sc.ldFit
    }
    return total
}

internal fun ParagraphLayouter.measureSegmentMetrics(sc: ParagraphScratch, start: Int, end: Int, hang: Int) {
    var lastIdx = end - 1
    while (lastIdx > start && (sc.cps[lastIdx] == SPACE || CjkRules.isDefaultIgnorable(sc.cps[lastIdx]))) lastIdx--
    val contentEnd = if (hang >= 0) hang else lastIdx + 1
    var nat = 0f
    var stretch = 0f
    var elasticCap = 0f
    var elasticMarks = 0
    val stretchUnit = STRETCH_UNIT_EM * em
    for (i in start until contentEnd) {
        var w = widthAt(sc, i, start)
        if (i == lastIdx && hang < 0) w = (w - endTrimOf(sc, i)).coerceAtLeast(0f)
        nat += w + (if (i > start) charGap(sc, i, start) else 0f)
        if (i > start) {
            stretch += stretchWeight(sc, i - 1, i) * stretchUnit
        }
        stretch += sc.lt[i] + sc.rt[i]
        if (cfg.elasticSqueeze && isTail(sc, i) && sc.rt[i] == 0f && !(i == lastIdx && hang < 0)) {
            val cap = minOf(metrics.rightTrim(sc.cps[i]), elasticMaxPx)
            if (cap > 0.01f) {
                elasticCap += cap
                elasticMarks++
            }
        }
    }
    sc.segNat = nat
    sc.segStretch = stretch
    sc.segElasticCap = elasticCap
    sc.segElasticMarks = elasticMarks
}

/** 计算与 `prevFit` 无关的基础 demerits 与档位，写入 `sc.ldBaseDem` / `sc.ldFit`（零分配）。 */
private fun ParagraphLayouter.evalBaseDemerits(
    sc: ParagraphScratch,
    nat: Float,
    maxW: Float,
    stretch: Float,
    elasticCap: Float,
    isLast: Boolean,
    glyphs: Int,
    penalty: Double,
) {
    val diff = maxW - nat
    if (diff < -elasticCap - EPS) {
        sc.ldBaseDem = INF_DEM
        sc.ldFit = 0
        return
    }
    val badness: Double
    val fit: Int
    if (isLast) {
        val fill = if (maxW > 0f) (nat / maxW).coerceIn(0f, 1f) else 1f
        val shortPenalty = if (fill < 0.33f) 50.0 * (1.0 - fill) else 0.0
        val orphanPenalty = if (cfg.minLastLineGlyphs > 1 && glyphs < cfg.minLastLineGlyphs) 600.0 else 0.0
        badness = shortPenalty + orphanPenalty
        fit = 1
    } else {
        val avail = if (diff >= 0f) stretch else elasticCap
        val ratio = when {
            abs(diff) <= EPS -> 0f
            avail <= 0f -> {
                sc.ldBaseDem = INF_DEM
                sc.ldFit = 0
                return
            }
            else -> diff / avail
        }
        val rAbs = abs(ratio.toDouble())
        badness = minOf(INF_PENALTY, 100.0 * rAbs * rAbs * rAbs)
        fit = when {
            ratio < -0.5f -> 0
            ratio <= 0.5f -> 1
            ratio <= 1.0f -> 2
            else -> 3
        }
    }
    val base = LINE_PENALTY + badness
    val penTerm = if (penalty >= 0.0) penalty * penalty else -penalty * penalty
    sc.ldBaseDem = base * base + penTerm
    sc.ldFit = fit
}

internal fun ParagraphLayouter.tryLocalKnuthPlass(sc: ParagraphScratch) {
    recordKnuthPlassTrigger()
    val n = sc.n
    sc.ensureDp(n)
    val prefW = sc.prefW
    val prefStretch = sc.prefStretch
    val prefElastic = sc.prefElastic
    val prefElasticMarks = sc.prefElasticMarks
    val prefGlyphs = sc.prefGlyphs
    val stretchUnit = STRETCH_UNIT_EM * em

    prefW[0] = 0f
    prefStretch[0] = 0f
    prefElastic[0] = 0f
    prefElasticMarks[0] = 0
    prefGlyphs[0] = 0
    for (i in 0 until n) {
        val rawW = (sc.adv[i] - sc.lt[i] - sc.rt[i]).coerceAtLeast(0f)
        val g = if (i > 0) charGap(sc, i, 0) else 0f
        prefW[i + 1] = prefW[i] + rawW + g
        val sw = if (i > 0) stretchWeight(sc, i - 1, i) * stretchUnit else 0f
        prefStretch[i + 1] = prefStretch[i] + sw + sc.lt[i] + sc.rt[i]
        val elCap = if (cfg.elasticSqueeze && isTail(sc, i) && sc.rt[i] == 0f) {
            minOf(metrics.rightTrim(sc.cps[i]), elasticMaxPx).takeIf { it > 0.01f } ?: 0f
        } else 0f
        prefElastic[i + 1] = prefElastic[i] + elCap
        prefElasticMarks[i + 1] = prefElasticMarks[i] + (if (elCap > 0f) 1 else 0)
        val cp = sc.cps[i]
        val isGlyph = cp != SPACE && !CjkRules.isDefaultIgnorable(cp) && !isTail(sc, i)
        prefGlyphs[i + 1] = prefGlyphs[i] + (if (isGlyph) 1 else 0)
    }

    val greedyDem = computeGreedyDemerits(sc)
    val dpDem = sc.dpDem
    val dpPrev = sc.dpPrev
    val dpPrevFit = sc.dpPrevFit
    val totalSlots = (n + 1) * 4

    var pass = 0
    while (pass < 2) {
        val emergency = if (pass == 1) 3.0f * em else 0f
        for (idx in 0 until totalSlots) {
            dpDem[idx] = INF_DEM
            dpPrev[idx] = -1
            dpPrevFit[idx] = 1
        }
        dpDem[1] = 0.0

        for (k in 1..n) {
            val isLast = k == n
            val pen = if (isLast) 0.0 else breakPenalty(sc, k)
            if (!isLast && pen >= INF_PENALTY) continue
            if (!isLast && (sc.cps[k - 1] == SPACE && k < n && sc.cps[k] == SPACE)) continue

            var lastIdx = k - 1
            while (lastIdx > 0 && (sc.cps[lastIdx] == SPACE || CjkRules.isDefaultIgnorable(sc.cps[lastIdx]))) lastIdx--
            val tailCanHang = hangAllowed && !isLast && isTail(sc, lastIdx)

            for (i in k - 1 downTo 0) {
                if (i > 0 && !canBreakBefore(sc, i)) continue
                val startPos = if (i == 0) 0 else absorbSpaces(sc, i)
                if (startPos >= k) continue
                val maxW = cfg.lineWidth - indentAt(startPos)
                val leadGap = if (startPos > 0) charGap(sc, startPos, 0) else 0f
                val leadTrim = if (sc.cls[startPos] == CLS_OPEN && sc.lt[startPos] == 0f) metrics.leftTrim(sc.cps[startPos]) else 0f
                val hangIdx = if (tailCanHang && lastIdx >= startPos) {
                    val natNoHang = (prefW[lastIdx] - prefW[startPos]) - leadGap - leadTrim
                    if (natNoHang <= maxW + EPS) lastIdx else -1
                } else -1
                val contentEnd = if (hangIdx >= 0) hangIdx else lastIdx + 1
                val endTrim = if (hangIdx < 0 && lastIdx >= startPos) endTrimOf(sc, lastIdx) else 0f
                val nat = (prefW[contentEnd] - prefW[startPos]) - leadGap - leadTrim - endTrim
                val elasticCap = (prefElastic[contentEnd] - prefElastic[startPos]) -
                    (if (hangIdx < 0 && lastIdx >= startPos && cfg.elasticSqueeze && isTail(sc, lastIdx) && sc.rt[lastIdx] == 0f) {
                        minOf(metrics.rightTrim(sc.cps[lastIdx]), elasticMaxPx)
                    } else 0f)
                if (nat - elasticCap > maxW + EPS) {
                    break
                }
                val rawStretch = (prefStretch[contentEnd] - prefStretch[startPos]) -
                    (if (startPos > 0) stretchWeight(sc, startPos - 1, startPos) * stretchUnit else 0f)
                val stretch = rawStretch + emergency
                // O(1) 前缀查询替代原来的 O(L²) 重扫
                val glyphs = if (isLast) prefGlyphs[k] - prefGlyphs[startPos] else 0

                // 只计算 1 次基础 badness / fit / baseDem，再对 4 个 prevFit 做 O(1) 转移
                evalBaseDemerits(sc, nat, maxW, stretch, elasticCap, isLast, glyphs, pen)
                val baseDem = sc.ldBaseDem
                if (baseDem >= INF_DEM) continue
                val fit = sc.ldFit

                val baseI = i * 4
                val targetSlot = k * 4 + fit
                var bestAtTarget = dpDem[targetSlot]
                var bestPrev = dpPrev[targetSlot]
                var bestPrevF = dpPrevFit[targetSlot]
                val nonFirst = i > 0
                for (prevF in 0..3) {
                    val pd = dpDem[baseI + prevF]
                    if (pd >= INF_DEM) continue
                    val adj = if (nonFirst && abs(prevF - fit) > 1) ADJ_DEMERITS else 0.0
                    val total = pd + baseDem + adj
                    if (total < bestAtTarget) {
                        bestAtTarget = total
                        bestPrev = i
                        bestPrevF = prevF.toByte()
                    }
                }
                dpDem[targetSlot] = bestAtTarget
                dpPrev[targetSlot] = bestPrev
                dpPrevFit[targetSlot] = bestPrevF
            }
        }

        var bestFit = -1
        var bestDem = INF_DEM
        val endBase = n * 4
        for (f in 0..3) {
            if (dpDem[endBase + f] < bestDem) {
                bestDem = dpDem[endBase + f]
                bestFit = f
            }
        }
        if (bestFit >= 0) {
            if (bestDem + 1.0 < greedyDem) {
                sc.dpCount = 0
                var cur = n
                var curF = bestFit
                while (cur > 0) {
                    val prev = dpPrev[cur * 4 + curF]
                    if (prev < 0) return
                    val startPos = if (prev == 0) 0 else absorbSpaces(sc, prev)
                    val lineEnd = if (cur == n) n else absorbSpaces(sc, cur)
                    var lastIdx = lineEnd - 1
                    while (lastIdx > startPos && (sc.cps[lastIdx] == SPACE || CjkRules.isDefaultIgnorable(sc.cps[lastIdx]))) lastIdx--
                    val isLast = cur == n
                    val maxW = cfg.lineWidth - indentAt(startPos)
                    val leadGap = if (startPos > 0) charGap(sc, startPos, 0) else 0f
                    val leadTrim = if (sc.cls[startPos] == CLS_OPEN && sc.lt[startPos] == 0f) metrics.leftTrim(sc.cps[startPos]) else 0f
                    val hangIdx = if (hangAllowed && !isLast && isTail(sc, lastIdx)) {
                        val natNoHang = (prefW[lastIdx] - prefW[startPos]) - leadGap - leadTrim
                        if (natNoHang <= maxW + EPS) lastIdx else -1
                    } else -1
                    val contentEnd = if (hangIdx >= 0) hangIdx else lastIdx + 1
                    val endTrim = if (hangIdx < 0 && lastIdx >= startPos) endTrimOf(sc, lastIdx) else 0f
                    val nat = (prefW[contentEnd] - prefW[startPos]) - leadGap - leadTrim - endTrim
                    val overflow = nat - maxW
                    val elasticMarks = prefElasticMarks[contentEnd] - prefElasticMarks[startPos] -
                        (if (hangIdx < 0 && lastIdx >= startPos && cfg.elasticSqueeze && isTail(sc, lastIdx) && sc.rt[lastIdx] == 0f) 1 else 0)
                    val elastic = if (overflow > 0f && elasticMarks > 0) {
                        (overflow / elasticMarks).coerceAtMost(elasticMaxPx)
                    } else 0f
                    sc.addDpLine(startPos, lineEnd, hangIdx, elastic)
                    curF = dpPrevFit[cur * 4 + curF].toInt()
                    cur = prev
                }
                sc.adoptDpLines()
            }
            return
        }
        pass++
    }
}

internal fun ParagraphLayouter.contentGlyphs(sc: ParagraphScratch, s: Int, e: Int): Int {
    var c = 0
    for (i in s until e) {
        val cp = sc.cps[i]
        if (cp != SPACE && !CjkRules.isDefaultIgnorable(cp) && !isTail(sc, i)) c++
    }
    return c
}

internal fun ParagraphLayouter.avoidShortLastLine(sc: ParagraphScratch) {
    val need = cfg.minLastLineGlyphs
    val li = sc.count - 1
    if (need <= 1 || li < 1 || contentGlyphs(sc, sc.lineStarts[li], sc.n) >= need) return
    val ps = sc.lineStarts[li - 1]
    val pe = sc.lineEnds[li - 1]
    for (back in 1..3) {
        val e = pe - back
        if (e <= ps) break
        if (!canBreakBefore(sc, e)) continue
        val e2 = absorbSpaces(sc, e)
        if (e2 >= sc.n || contentGlyphs(sc, e2, sc.n) < need) continue
        if (findEnd(sc, e2, cfg.lineWidth) != sc.n || sc.hangAt >= 0) continue
        val pulledElastic = sc.elasticPerMark
        sc.lineEnds[li - 1] = e2
        sc.lineHangs[li - 1] = -1
        sc.lineElastics[li - 1] = 0f
        sc.lineStarts[li] = e2
        sc.lineEnds[li] = sc.n
        sc.lineHangs[li] = -1
        sc.lineElastics[li] = pulledElastic
        return
    }
}
