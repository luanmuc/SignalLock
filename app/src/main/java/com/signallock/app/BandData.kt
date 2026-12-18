package com.signallock.app

import android.content.Context
import org.json.JSONObject
import kotlin.math.min

/** LTE 频段元数据（对应 3GPP TS 36.101）。 */
data class LteBand(
    val b: Int,
    val name: String,
    val duplex: String,
    val dlLow: Double,
    val earfcnLo: Int,
    val earfcnHi: Int,
    val maxBw: Int,
)

/** NR 频段元数据（对应 3GPP TS 38.104）。 */
data class NrBand(
    val b: Int,
    val name: String,
    val duplex: String,
    val fLow: Int,
    val fHigh: Int,
    val arfcnLo: Int,
    val arfcnHi: Int,
    val maxBw: Int,
) {
    val isMmWave: Boolean get() = b >= 257
}

/** 运营商在某频段上的部署评级：score = 理论峰值能力，cov = 覆盖 / 穿透能力。 */
data class BandRank(
    val rat: String,
    val band: Int,
    val bw: Int,
    val score: Int,
    val cov: Int,
    val role: String,
    val note: String,
)

data class Carrier(
    val id: String,
    val name: String,
    val short: String,
    val country: String,
    val mcc: String,
    val mnc: List<String>,
    val spn: List<String>,
    val rank: List<BandRank>,
    val fastest: String?,
    val balanced: String?,
    val coverage: String?,
) {
    fun nrRanks(): List<BandRank> = rank.filter { it.rat == "NR" }.sortedByDescending { it.score }
    fun lteRanks(): List<BandRank> = rank.filter { it.rat == "LTE" }.sortedByDescending { it.score }
}

/** 强锁策略：同一张卡在不同场景下「最好的频段」并不相同。 */
enum class LockStrategy(val key: String, val label: String, val desc: String) {
    PEAK("peak", "峰值", "追求最高理论速率，优先大带宽高频段"),
    BALANCED("balanced", "均衡", "容量与覆盖折中，日常最稳"),
    COVERAGE("coverage", "覆盖", "优先信号穿透与稳定驻留，室内 / 郊区首选"),
    ;

    companion object {
        fun of(key: String?): LockStrategy = entries.firstOrNull { it.key == key } ?: BALANCED

        /** 把数据集里的 hint（如 "n41" / "B3"）解析成 (RAT, band)。 */
        fun parseHint(hint: String?): Pair<String, Int>? {
            val s = hint?.trim()?.uppercase().orEmpty()
            if (s.length < 2) return null
            val num = s.substring(1).toIntOrNull() ?: return null
            return when (s[0]) {
                'N' -> "NR" to num
                'B' -> "LTE" to num
                else -> null
            }
        }
    }
}

/** 从 assets/carrier_bands.json 读取的完整射频表与运营商库（31 家运营商 / 31 个 LTE 频段 / 27 个 NR 频段）。 */
class BandTables private constructor(
    val lte: List<LteBand>,
    val nr: List<NrBand>,
    val carriers: List<Carrier>,
    val genericNr: List<Int>,
    val genericLte: List<Int>,
    val version: String,
) {
    private val lteByBand = lte.associateBy { it.b }
    private val nrByBand = nr.associateBy { it.b }

    fun lteBand(b: Int): LteBand? = lteByBand[b]
    fun nrBand(b: Int): NrBand? = nrByBand[b]

    fun carrierById(id: String?): Carrier? = carriers.firstOrNull { it.id == id }

    fun findByPlmn(mcc: String, mnc: String): Carrier? {
        val m = mnc.padStart(if (mnc.length <= 2) 2 else 3, '0')
        return carriers.firstOrNull { c -> c.mcc == mcc && c.mnc.any { it == m || it == mnc } }
    }

    fun findByName(name: String?): Carrier? {
        if (name.isNullOrBlank()) return null
        val s = name.uppercase()
        return carriers.firstOrNull { c ->
            c.spn.any { spn ->
                val t = spn.uppercase()
                s.contains(t) || t.contains(s)
            } || c.name.uppercase().let { s.contains(it) || it.contains(s) }
        }
    }

    fun bandName(rat: String, band: Int): String = when (rat.uppercase()) {
        "NR" -> nrByBand[band]?.let { "n$band (${it.name}MHz)" } ?: "n$band"
        else -> lteByBand[band]?.let { "B$band (${it.name}MHz)" } ?: "B$band"
    }

    companion object {
        @Volatile private var inst: BandTables? = null

        fun get(ctx: Context): BandTables = inst ?: synchronized(this) {
            inst ?: load(ctx.applicationContext).also { inst = it }
        }

        private fun load(ctx: Context): BandTables {
            val raw = ctx.assets.open("carrier_bands.json").bufferedReader().use { it.readText() }
            val root = JSONObject(raw)

            val lte = ArrayList<LteBand>()
            val lteArr = root.getJSONArray("lte")
            for (i in 0 until lteArr.length()) {
                val o = lteArr.getJSONObject(i)
                lte.add(
                    LteBand(
                        b = o.getInt("b"),
                        name = o.optString("name", ""),
                        duplex = o.optString("duplex", "FDD"),
                        dlLow = o.optDouble("dl_low", 0.0),
                        earfcnLo = o.getInt("earfcn_lo"),
                        earfcnHi = o.getInt("earfcn_hi"),
                        maxBw = o.optInt("max_bw", 20),
                    )
                )
            }

            val nr = ArrayList<NrBand>()
            val nrArr = root.getJSONArray("nr")
            for (i in 0 until nrArr.length()) {
                val o = nrArr.getJSONObject(i)
                nr.add(
                    NrBand(
                        b = o.getInt("b"),
                        name = o.optString("name", ""),
                        duplex = o.optString("duplex", "TDD"),
                        fLow = o.optInt("f_low", 0),
                        fHigh = o.optInt("f_high", 0),
                        arfcnLo = o.getInt("nrarfcn_lo"),
                        arfcnHi = o.getInt("nrarfcn_hi"),
                        maxBw = o.optInt("max_bw", 100),
                    )
                )
            }

            val carriers = ArrayList<Carrier>()
            val cArr = root.getJSONArray("carriers")
            for (i in 0 until cArr.length()) {
                val o = cArr.getJSONObject(i)
                val ranks = ArrayList<BandRank>()
                val rArr = o.optJSONArray("rank") ?: org.json.JSONArray()
                for (j in 0 until rArr.length()) {
                    val r = rArr.getJSONObject(j)
                    ranks.add(
                        BandRank(
                            rat = r.optString("rat", "NR"),
                            band = r.optInt("band", 0),
                            bw = r.optInt("bw", 0),
                            score = r.optInt("score", 0),
                            cov = r.optInt("cov", 0),
                            role = r.optString("role", ""),
                            note = r.optString("note", ""),
                        )
                    )
                }
                val hint = o.optJSONObject("hint")
                carriers.add(
                    Carrier(
                        id = o.optString("id", "c$i"),
                        name = o.optString("name", o.optString("short", "未知运营商")),
                        short = o.optString("short", ""),
                        country = o.optString("country", ""),
                        mcc = o.optString("mcc", ""),
                        mnc = o.optJSONArray("mnc")?.let { arr ->
                            (0 until arr.length()).map { arr.optString(it) }
                        } ?: emptyList(),
                        spn = o.optJSONArray("spn")?.let { arr ->
                            (0 until arr.length()).map { arr.optString(it) }
                        } ?: emptyList(),
                        rank = ranks,
                        fastest = hint?.optString("fastest")?.takeIf { it.isNotBlank() },
                        balanced = hint?.optString("balanced")?.takeIf { it.isNotBlank() },
                        coverage = hint?.optString("coverage")?.takeIf { it.isNotBlank() },
                    )
                )
            }

            val generic = root.optJSONObject("generic")
            fun intArray(key: String, fallback: List<Int>): List<Int> {
                val arr = generic?.optJSONArray(key) ?: return fallback
                val out = ArrayList<Int>()
                for (i in 0 until arr.length()) out.add(arr.optInt(i))
                return out
            }

            return BandTables(
                lte = lte,
                nr = nr,
                carriers = carriers,
                genericNr = intArray("nr", listOf(78, 41, 1, 3, 28, 5, 8, 77, 79)),
                genericLte = intArray("lte", listOf(3, 1, 7, 20, 28, 5, 8, 41)),
                version = root.optString("version", ""),
            )
        }

        /** 未收录运营商时的通用先验：按带宽给容量分、按频率给覆盖分。 */
        fun genericRanks(t: BandTables): List<BandRank> {
            val nr = t.genericNr.mapNotNull { b ->
                t.nrBand(b)?.let { nb ->
                    val bw = if (nb.isMmWave) 400 else min(nb.maxBw, 100)
                    val score = (40 + bw * 0.55).toInt().coerceIn(0, 100)
                    val cov = covOfFreq(nb.fLow)
                    BandRank("NR", nb.b, bw, score, cov, roleOf(cov, score), "通用先验（未收录该运营商精确部署）")
                }
            }
            val lte = t.genericLte.mapNotNull { b ->
                t.lteBand(b)?.let { lb ->
                    val score = (30 + lb.maxBw * 1.4).toInt().coerceIn(0, 100)
                    val cov = covOfFreq(lb.dlLow.toInt())
                    BandRank("LTE", lb.b, lb.maxBw, score, cov, roleOf(cov, score), "通用先验（未收录该运营商精确部署）")
                }
            }
            return nr + lte
        }

        private fun covOfFreq(f: Int): Int = when {
            f <= 900 -> 92
            f <= 1500 -> 84
            f <= 2100 -> 72
            f <= 2700 -> 55
            f <= 4200 -> 45
            f <= 6000 -> 30
            else -> 8
        }

        private fun roleOf(cov: Int, score: Int): String = when {
            cov >= 88 -> "覆盖层"
            score >= 88 -> "峰值层"
            score >= 70 -> "容量层"
            else -> "补充层"
        }
    }
}
