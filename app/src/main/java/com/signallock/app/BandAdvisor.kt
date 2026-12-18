package com.signallock.app

import java.util.Locale
import kotlin.math.min

data class BandAdvice(
    val rat: String,
    val band: Int,
    val bw: Int,
    val score: Int,
    val cov: Int,
    val role: String,
    val note: String,
    val prior: Double,
    val finalScore: Double,
    val isCurrent: Boolean,
    val localCell: CellReading?,
    val measuredMbps: Double?,
) {
    val bandLabel: String get() = if (rat == "NR") "n$band" else "B$band"
    val fullLabel: String get() = if (rat == "NR") "5G NR n$band" else "4G LTE B$band"
    val kindName: String get() = if (rat == "NR") "5G" else "4G"
}

/** 可执行的频段锁定方案：主频段 + 同制式备选 + LTE 锚点。 */
data class LockPlan(
    val strategy: LockStrategy,
    val carrierName: String,
    val generic: Boolean,
    val nrPrimary: Int?,
    val nrBands: List<Int>,
    val ltePrimary: Int?,
    val lteBands: List<Int>,
    val primary: BandAdvice?,
    val reason: String,
    val advices: List<BandAdvice>,
) {
    val primaryRat: String get() = primary?.rat ?: if (nrPrimary != null) "NR" else "LTE"
    val primaryBand: Int get() = primary?.band ?: nrPrimary ?: ltePrimary ?: -1
    val hasTarget: Boolean get() = primary != null

    fun targetLine(): String = buildString {
        if (nrBands.isNotEmpty()) append("NR ").append(nrBands.joinToString(" / ") { "n$it" })
        if (nrBands.isNotEmpty() && lteBands.isNotEmpty()) append("  +  ")
        if (lteBands.isNotEmpty()) append("LTE ").append(lteBands.joinToString(" / ") { "B$it" })
        if (nrBands.isEmpty() && lteBands.isEmpty()) append("无可用目标")
    }
}

/**
 * 推荐 + 实测引擎：
 * 「哪个频段更好」= 运营商部署表 + 策略化先验 + 本机实测（信号 / 测速）+ 当前驻留 的加权结论，
 * 再落成可执行的锁定方案（主频段 + 备选 + LTE 锚点）。
 */
object BandAdvisor {
    fun cellBand(c: CellReading, tables: BandTables): Int {
        c.bands.firstOrNull { it > 0 }?.let { return it }
        val arfcn = c.arfcn ?: return 0
        return if (c.kind == "NR") {
            Arfcn.nrBandOf(arfcn.toInt(), tables.nr)?.b ?: 0
        } else {
            Arfcn.lteBandOf(arfcn.toInt(), tables.lte)?.b ?: 0
        }
    }

    fun priorScore(r: BandRank, strategy: LockStrategy): Double {
        val mmPenalty = if (r.rat == "NR" && r.band >= 257) 32.0 else 0.0
        val s = if (r.rat == "NR") {
            when (strategy) {
                LockStrategy.PEAK -> r.score * 0.93 + r.cov * 0.07 - mmPenalty
                LockStrategy.BALANCED -> r.score * 0.55 + r.cov * 0.45 - mmPenalty
                LockStrategy.COVERAGE -> r.score * 0.20 + r.cov * 0.80 - mmPenalty * 0.5
            }
        } else {
            when (strategy) {
                LockStrategy.PEAK -> r.score * 0.70 + r.cov * 0.30
                LockStrategy.BALANCED -> r.score * 0.55 + r.cov * 0.45
                LockStrategy.COVERAGE -> r.score * 0.20 + r.cov * 0.80
            }
        }
        return s.coerceIn(0.0, 100.0)
    }

    private fun measuredScore(mbps: Double, maxMbps: Double): Double {
        val rel = 30.0 + 70.0 * (mbps / maxMbps.coerceAtLeast(0.01)).coerceIn(0.0, 1.0)
        val abs = (mbps * 100.0 / 250.0).coerceIn(0.0, 100.0)
        return rel * 0.5 + abs * 0.5
    }

    fun recommend(
        tables: BandTables,
        carrier: Carrier?,
        cells: List<CellReading>,
        strategy: LockStrategy,
        measured: Map<String, Double> = emptyMap(),
    ): List<BandAdvice> {
        val candidates = carrier?.rank?.takeIf { it.isNotEmpty() } ?: BandTables.genericRanks(tables)

        val localByKey = LinkedHashMap<String, CellReading>()
        for (c in cells) {
            val b = cellBand(c, tables)
            if (b <= 0) continue
            val key = "${c.kind}:$b"
            val prev = localByKey[key]
            if (prev == null || CellAnalyzer.score(c) > CellAnalyzer.score(prev)) localByKey[key] = c
        }
        val measuredMax = candidates.mapNotNull { r ->
            measured["${r.rat}:${r.band}"]?.takeIf { it > 0.01 }
        }.maxOrNull()

        val hint = when (strategy) {
            LockStrategy.PEAK -> carrier?.fastest
            LockStrategy.BALANCED -> carrier?.balanced
            LockStrategy.COVERAGE -> carrier?.coverage
        }
        val hintPair = LockStrategy.parseHint(hint)

        return candidates.map { r ->
            val key = "${r.rat}:${r.band}"
            val local = localByKey[key]
            val isCur = cells.any { it.registered && cellBand(it, tables) == r.band && it.kind == r.rat }
            val mbps = measured[key]?.takeIf { it > 0.01 }
            var prior = priorScore(r, strategy)
            if (hintPair != null && r.rat == hintPair.first && r.band == hintPair.second) {
                prior = (prior + 8.0).coerceAtMost(100.0)
            }
            var s = prior
            when {
                mbps != null && measuredMax != null -> {
                    val ms = measuredScore(mbps, measuredMax)
                    s = prior * 0.42 + ms * 0.58
                }
                local != null -> {
                    val ms = CellAnalyzer.score(local)
                    s = prior * 0.42 + ms * 0.58
                }
            }
            if (isCur) s += 2.5
            BandAdvice(
                rat = r.rat, band = r.band, bw = r.bw, score = r.score, cov = r.cov,
                role = r.role, note = r.note,
                prior = prior, finalScore = s.coerceIn(0.0, 100.0),
                isCurrent = isCur, localCell = local, measuredMbps = mbps,
            )
        }.sortedWith(
            compareByDescending<BandAdvice> { it.finalScore }.thenByDescending { it.score }
        )
    }

    fun plan(
        tables: BandTables,
        carrier: Carrier?,
        cells: List<CellReading>,
        strategy: LockStrategy,
        measured: Map<String, Double> = emptyMap(),
    ): LockPlan {
        val advices = recommend(tables, carrier, cells, strategy, measured)
        val nr = advices.filter { it.rat == "NR" }
        val lte = advices.filter { it.rat == "LTE" }
        val nrPrimary = nr.firstOrNull()
        val ltePrimary = lte.firstOrNull()

        val nrLock = ArrayList<Int>()
        if (nrPrimary != null) {
            nrLock += nrPrimary.band
            val minCov = if (strategy == LockStrategy.COVERAGE) 70 else 45
            val second = nr.drop(1).firstOrNull { it.band < 257 && it.cov >= minCov }
                ?: if (strategy == LockStrategy.PEAK) nr.drop(1).firstOrNull { it.band < 257 } else null
            if (second != null) nrLock += second.band
        }
        val lteLock = ArrayList<Int>()
        for (r in lte) {
            if (lteLock.size < 2) lteLock += r.band
        }

        val p = nrPrimary ?: ltePrimary
        val generic = carrier == null || carrier.rank.isEmpty()
        val carrierName = carrier?.name ?: "未识别运营商"
        if (p == null) {
            return LockPlan(
                strategy, carrierName, generic, null, emptyList(), null, emptyList(),
                null, "数据集为空，无可用候选频段", advices,
            )
        }
        val reason = when {
            p.measuredMbps != null ->
                String.format(Locale.US, "本机测速 %.1f Mbps 驱动，实测权重高于静态先验", p.measuredMbps)
            p.localCell?.rsrp != null ->
                "本机实测 ${p.localCell.rsrp} dBm 驱动，结合「${strategy.label}」先验（容量 ${p.score} / 覆盖 ${p.cov}）"
            generic -> "通用先验（未收录该运营商精确部署）"
            else -> "按「${strategy.label}」先验：容量 ${p.score} / 覆盖 ${p.cov}"
        }
        return LockPlan(
            strategy = strategy,
            carrierName = carrierName,
            generic = generic,
            nrPrimary = nrPrimary?.band,
            nrBands = nrLock,
            ltePrimary = ltePrimary?.band,
            lteBands = lteLock,
            primary = p,
            reason = reason,
            advices = advices,
        )
    }

    /** 智能策略匹配：根据当前驻留小区与信号强度在 峰值 / 均衡 / 覆盖 中自动选择。 */
    fun autoStrategy(
        tables: BandTables,
        carrier: Carrier?,
        cells: List<CellReading>,
        measured: Map<String, Double> = emptyMap(),
    ): LockStrategy {
        if (measured.isNotEmpty()) {
            val best = measured.entries.filter { it.value > 0.01 }.maxByOrNull { it.value }
            if (best != null && best.value >= 180.0) {
                val parts = best.key.split(":")
                val rat = parts.getOrNull(0)
                val band = parts.getOrNull(1)?.toIntOrNull()
                val fastest = LockStrategy.parseHint(carrier?.fastest)
                if (rat != null && band != null && fastest != null && fastest.first == rat && fastest.second == band) {
                    return LockStrategy.PEAK
                }
            }
        }
        val nrCells = cells.filter { it.kind == "NR" && cellBand(it, tables) > 0 }
        val servingNr = nrCells.filter { it.registered }.maxByOrNull { it.rsrp ?: -999 }
            ?: nrCells.maxByOrNull { it.rsrp ?: -999 }
        val bestLte = cells.filter { it.kind == "LTE" }.maxByOrNull { it.rsrp ?: -999 }

        if (servingNr != null) {
            val rsrp = servingNr.rsrp
            val fastest = LockStrategy.parseHint(carrier?.fastest)
            val balanced = LockStrategy.parseHint(carrier?.balanced)
            val band = cellBand(servingNr, tables)
            val isFastest = fastest != null && fastest.first == "NR" && band == fastest.second
            val isBalanced = balanced != null && balanced.first == "NR" && band == balanced.second
            if (rsrp != null) {
                if (rsrp < -102) return LockStrategy.COVERAGE
                if (rsrp >= -88 && isFastest && !isBalanced) return LockStrategy.PEAK
                if (rsrp >= -97) return LockStrategy.BALANCED
                if (bestLte?.rsrp != null && (bestLte.rsrp ?: -999) > rsrp + 8) return LockStrategy.COVERAGE
                return LockStrategy.BALANCED
            }
            return if (isFastest) LockStrategy.PEAK else LockStrategy.BALANCED
        }
        if (bestLte?.rsrp != null && (bestLte.rsrp ?: -999) < -102) return LockStrategy.COVERAGE
        return LockStrategy.BALANCED
    }
}
