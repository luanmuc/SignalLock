package com.signallock.app

import kotlin.math.roundToInt

/**
 * ARFCN / EARFCN 与绝对频率的换算，公式来自 3GPP TS 38.104 §5.4.2.1（NR）与 TS 36.104 §5.7.3（LTE）。
 */
object Arfcn {
    fun nrToMhz(n: Int): Double = when {
        n < 600000 -> n * 0.005
        n < 2016667 -> 3000.0 + (n - 600000) * 0.015
        else -> 24250.0 + (n - 2016667) * 0.06
    }

    fun mhzToNr(f: Double): Int = when {
        f < 3000.0 -> (f / 0.005).roundToInt()
        f < 24250.0 -> (600000 + (f - 3000.0) / 0.015).roundToInt()
        else -> (2016667 + (f - 24250.0) / 0.06).roundToInt()
    }

    /** DL: F = F_dl_low + 0.1 * (N - N_Offs-DL) */
    fun lteToMhz(n: Int, band: LteBand): Double = band.dlLow + 0.1 * (n - band.earfcnLo)

    fun mhzToLte(f: Double, band: LteBand): Int = (band.earfcnLo + (f - band.dlLow) / 0.1).roundToInt()

    fun lteBandOf(n: Int, table: List<LteBand>): LteBand? = table.firstOrNull { n in it.earfcnLo..it.earfcnHi }

    /** NR 频段 ARFCN 区间存在重叠（n38 落在 n41 内，n78 落在 n77 内），优先返回最窄频段。 */
    fun nrBandsOf(n: Int, table: List<NrBand>): List<NrBand> =
        table.filter { n in it.arfcnLo..it.arfcnHi }.sortedBy { it.arfcnHi - it.arfcnLo }

    fun nrBandOf(n: Int, table: List<NrBand>): NrBand? = nrBandsOf(n, table).firstOrNull()

    fun freqText(mhz: Double): String = String.format(java.util.Locale.US, "%.2f MHz", mhz)
}
