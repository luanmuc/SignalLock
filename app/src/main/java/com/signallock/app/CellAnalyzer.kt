package com.signallock.app

import java.util.Locale
import kotlin.math.roundToInt

/**
 * 小区 / 频段信号分析与锁定推荐。
 * 评分规则（0–100）：RSRP 55% + SINR 30% + RSRQ 15%，缺失项按剩余权重归一化。
 * 推荐规则：优先当前服务小区所在频段（已证明本地可用），其次取综合评分最高的频段。
 */
object CellAnalyzer {
    data class BandStat(
        val kind: String,              // "NR" / "LTE"
        val band: Int,
        val strongest: CellReading,
        val cells: List<CellReading>,
        val score: Double,
        val serving: Boolean,
    ) {
        val bandLabel: String get() = if (kind == "NR") "n$band" else "B$band"
        val ratLabel: String get() = if (kind == "NR") "5G" else "4G"
        val fullLabel: String get() = if (kind == "NR") "5G NR $bandLabel" else "4G LTE $bandLabel"
        val rank: Double get() = score + if (serving) 8.0 else 0.0
    }

    data class Recommendation(
        val primary: BandStat?,
        val bestLte: BandStat?,
        val bestNr: BandStat?,
        val alternatives: List<BandStat>,
        val headline: String,
        val detail: String,
    )

    fun bandOf(c: CellReading): Int = c.bands.firstOrNull { it > 0 } ?: 0

    fun bandListLabel(c: CellReading): String {
        val bands = c.bands.filter { it > 0 }.distinct()
        if (bands.isEmpty()) return "频段未知"
        return bands.joinToString("、") { if (c.kind == "NR") "n$it" else "B$it" }
    }

    private fun norm(v: Int, lo: Double, hi: Double): Double =
        ((v.toDouble() - lo) / (hi - lo)).coerceIn(0.0, 1.0)

    fun score(c: CellReading): Double {
        var sum = 0.0
        var weight = 0.0
        c.rsrp?.let { sum += norm(it, -120.0, -60.0) * 0.55; weight += 0.55 }
        c.sinr?.let { sum += norm(it, -10.0, 30.0) * 0.30; weight += 0.30 }
        c.rsrq?.let { sum += norm(it, -20.0, -3.0) * 0.15; weight += 0.15 }
        return if (weight <= 0.0) 0.0 else (sum / weight) * 100.0
    }

    /** RSRP（-120…-50 dBm）映射为 0–100 的强度百分比，用于展示。 */
    fun strengthPercent(rsrp: Int?): Int {
        val v = rsrp ?: return 0
        return ((v + 120) / 70.0 * 100.0).coerceIn(4.0, 100.0).roundToInt()
    }

    fun signalWord(rsrp: Int?): String = when {
        rsrp == null -> "未知"
        rsrp >= -80 -> "很强"
        rsrp >= -90 -> "强"
        rsrp >= -100 -> "中等"
        rsrp >= -110 -> "弱"
        else -> "很弱"
    }

    /** 带宽文案：4G 为系统上报的实测信道带宽；5G 系统不提供，用频段常见配置参考值并明确标注。 */
    fun bandwidthText(c: CellReading): String {
        val khz = c.bandwidthKHz
        if (khz != null && khz > 0) {
            return if (khz % 1000 == 0) "${khz / 1000} MHz（实测）"
            else String.format(Locale.US, "%.1f MHz（实测）", khz / 1000.0)
        }
        if (c.kind == "NR") {
            val b = bandOf(c)
            val ref = if (b > 0) BandInfo.nrRefBandwidthMHz(b) else null
            if (ref != null) return "$ref MHz（频段参考）"
        }
        return "—"
    }

    fun metricsText(c: CellReading): String {
        val parts = ArrayList<String>()
        c.rsrp?.let { parts.add("RSRP $it dBm（${signalWord(it)}）") }
        c.rsrq?.let { parts.add("RSRQ $it dB") }
        c.sinr?.let { parts.add("SINR $it dB") }
        parts.add("带宽 ${bandwidthText(c)}")
        return parts.joinToString(" · ")
    }

    /** 按 (制式, 频段) 聚合，取该频段综合分最高的小区作为代表；按“频段排名”降序。 */
    fun bandStats(cells: List<CellReading>): List<BandStat> {
        val groups = LinkedHashMap<String, MutableList<CellReading>>()
        for (c in cells) {
            if (c.kind != "NR" && c.kind != "LTE") continue
            val b = bandOf(c)
            if (b <= 0) continue
            groups.getOrPut("${c.kind}:$b") { ArrayList() }.add(c)
        }
        return groups.values.map { list ->
            val strongest = list.maxByOrNull { score(it) }!!
            BandStat(
                kind = strongest.kind,
                band = bandOf(strongest),
                strongest = strongest,
                cells = list,
                score = score(strongest),
                serving = list.any { it.registered },
            )
        }.sortedByDescending { it.rank }
    }

    fun bestFor(stats: List<BandStat>): BandStat? = stats.maxByOrNull { it.rank }

    fun recommendTitle(stat: BandStat): String {
        val kindName = if (stat.kind == "NR") "5G 频段" else "4G 频段"
        val why = if (stat.serving) "当前服务小区" else "实测信号最佳"
        return "推荐锁定 $kindName ${stat.bandLabel}（$why）"
    }

    fun recommendDetail(stat: BandStat): String =
        "${metricsText(stat.strongest)} · 综合 ${stat.score.roundToInt()} 分"

    fun analyze(cells: List<CellReading>): Recommendation {
        val stats = bandStats(cells)
        if (stats.isEmpty()) {
            return Recommendation(
                null, null, null, emptyList(),
                "暂无 4G / 5G 频段数据",
                if (cells.isNotEmpty()) "读取到小区但未识别出频段号，可点右上角“刷新”重试。"
                else "未读取到小区信息：请确认已授予位置权限并开启系统定位，然后点右上角“刷新”。",
            )
        }
        val primary = stats.maxByOrNull { it.rank }!!
        val bestLte = bestFor(stats.filter { it.kind == "LTE" })
        val bestNr = bestFor(stats.filter { it.kind == "NR" })
        val others = stats.filter { it !== primary }.take(4)
        val headline = recommendTitle(primary)
        val detail = buildString {
            append(recommendDetail(primary))
            if (others.isNotEmpty()) {
                append("\n备选：")
                append(others.joinToString("；") {
                    "${it.bandLabel} ${it.strongest.rsrp?.let { r -> "$r dBm" } ?: "—"}${if (it.serving) "（服务中）" else ""}"
                })
            }
            append("\n依据：优先当前服务小区所在频段，其次取 RSRP / SINR / RSRQ 综合评分最高的频段。")
        }
        return Recommendation(primary, bestLte, bestNr, others, headline, detail)
    }
}
