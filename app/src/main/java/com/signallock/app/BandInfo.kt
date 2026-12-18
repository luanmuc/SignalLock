package com.signallock.app

/** 3GPP 频段号 → 常用下行频率说明，仅用于界面展示。 */
object BandInfo {
    private val LTE_MHZ = mapOf(
        1 to "2100", 2 to "1900", 3 to "1800", 4 to "1700", 5 to "850", 7 to "2600", 8 to "900",
        12 to "700", 17 to "700", 18 to "800", 19 to "800", 20 to "800", 26 to "850", 28 to "700",
        34 to "2000", 38 to "2600", 39 to "1900", 40 to "2300", 41 to "2500", 42 to "3500",
        43 to "3700", 46 to "5 GHz", 48 to "3500", 66 to "1700", 71 to "600",
    )
    private val NR_MHZ = mapOf(
        1 to "2100", 3 to "1800", 5 to "850", 8 to "900", 28 to "700", 38 to "2600", 40 to "2300",
        41 to "2500", 77 to "3.3–4.2 GHz", 78 to "3.3–3.8 GHz", 79 to "4.4–5.0 GHz",
        257 to "28 GHz", 258 to "26 GHz", 259 to "41 GHz", 260 to "39 GHz",
    )

    private fun freqText(v: String): String = if (v.contains("Hz")) v else "$v MHz"

    fun lteLabel(band: Int): String = LTE_MHZ[band]?.let { "B$band · ${freqText(it)}" } ?: "B$band"
    fun nrLabel(band: Int): String = NR_MHZ[band]?.let { "n$band · ${freqText(it)}" } ?: "n$band"
    fun lteFreqShort(band: Int): String = LTE_MHZ[band]?.let { freqText(it) } ?: "—"
    fun nrFreqShort(band: Int): String = NR_MHZ[band]?.let { freqText(it) } ?: "—"

    /**
     * 5G NR 频段常见信道带宽参考（MHz）。Android 系统 API 不提供 NR 实时信道带宽，
     * 界面标注为“频段参考”，实际带宽以运营商网络配置为准。
     */
    private val NR_REF_BW_MHZ = mapOf(
        1 to 20, 3 to 20, 5 to 10, 8 to 10, 28 to 20,
        41 to 100, 77 to 100, 78 to 100, 79 to 100,
        257 to 400, 258 to 400, 260 to 400, 261 to 400,
    )

    fun nrRefBandwidthMHz(band: Int): Int? = NR_REF_BW_MHZ[band]

    val FALLBACK_LTE = listOf(1, 2, 3, 4, 5, 7, 8, 18, 19, 20, 26, 28, 34, 38, 39, 40, 41, 42, 48, 66)
    val FALLBACK_NR = listOf(1, 3, 5, 8, 28, 38, 40, 41, 48, 77, 78, 79)
}
