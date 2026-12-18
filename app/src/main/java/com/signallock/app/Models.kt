package com.signallock.app

import org.json.JSONArray
import org.json.JSONObject

private fun JSONArray.toInts(): List<Int> {
    val out = ArrayList<Int>(length())
    for (i in 0 until length()) out.add(optInt(i))
    return out
}

private fun JSONObject.listOrNull(key: String): List<Int>? {
    if (!has(key) || isNull(key)) return null
    return optJSONArray(key)?.toInts()
}

data class HwBands(val lte: List<Int>, val nr: List<Int>)

data class SspState(
    val rat: Int?,
    val lte: List<Int>?,
    val nr: List<Int>?,
    val nrSa: List<Int>?,
    val nrNsa: List<Int>?,
    val nrMode: Int?,
) {
    private fun bandsText(list: List<Int>?, prefix: String): String = when {
        list == null -> "—"
        list.isEmpty() -> "无"
        else -> list.joinToString("、") { prefix + it }
    }

    fun lteText(): String = bandsText(lte, "B")
    fun nrText(): String = bandsText(nrSa ?: nr, "n")
    fun nrSaText(): String = bandsText(nrSa, "n")
    fun nrNsaText(): String = bandsText(nrNsa, "n")

    fun ratText(): String {
        val r = rat ?: return "—"
        val parts = ArrayList<String>()
        if (r and 0x40 != 0) parts.add("5G")
        if (r and 0x10 != 0) parts.add("4G")
        if (r and 0x08 != 0) parts.add("3G")
        if (r and 0x04 != 0) parts.add("2G")
        return if (parts.isEmpty()) "无" else parts.joinToString(" / ")
    }

    fun nrModeText(): String = when (nrMode) {
        0 -> "SA + NSA"
        1 -> "仅 NSA（SA 已禁用）"
        2 -> "仅 SA（NSA 已禁用）"
        null -> "—"
        else -> "未知（$nrMode）"
    }
}

data class LteLockCell(val pci: Int, val earfcn: Long)

data class LteLockState(val active: Boolean, val cells: List<LteLockCell>) {
    fun summary(): String =
        if (!active || cells.isEmpty()) "未锁定"
        else cells.joinToString("\n") { "EARFCN ${it.earfcn} · PCI ${it.pci}" }
}

data class NrLockState(
    val active: Boolean,
    val type: Int,
    val pci: Int?,
    val pcis: List<Int>,
    val band: Int?,
    val scs: Int?,
    val arfcn: Long?,
) {
    fun summary(): String = when {
        !active -> "未锁定"
        type == 0 -> "PCI ${pci ?: "?"} · ARFCN ${arfcn ?: "?"}（n${band ?: "?"}${if (scs != null) " · ${scs}kHz" else ""}）"
        type == 1 -> "仅频点 ARFCN ${arfcn ?: "?"}${if (scs != null) "（${scs}kHz）" else ""}"
        type == 3 -> "PCI ${pcis.joinToString("/")} · ARFCN ${arfcn ?: "?"}（n${band ?: "?"}）"
        else -> "已锁定（type=$type）"
    }
}

data class ModemState(
    val hw: HwBands?,
    val ssp: SspState?,
    val lteLock: LteLockState?,
    val nrLock: NrLockState?,
)

fun parseModemState(j: JSONObject): ModemState {
    val hwJ = j.optJSONObject("hw")
    val hw = hwJ?.let { HwBands(it.listOrNull("lte") ?: emptyList(), it.listOrNull("nr") ?: emptyList()) }

    val sJ = j.optJSONObject("ssp")
    val ssp = sJ?.let {
        SspState(
            rat = if (it.has("rat")) it.optInt("rat") else null,
            lte = it.listOrNull("lte"),
            nr = it.listOrNull("nr"),
            nrSa = it.listOrNull("nrSa"),
            nrNsa = it.listOrNull("nrNsa"),
            nrMode = if (it.has("nrMode")) it.optInt("nrMode") else null,
        )
    }

    val lteLock = j.optJSONObject("lteLock")?.let { ll ->
        val cells = ArrayList<LteLockCell>()
        ll.optJSONArray("cells")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                cells.add(LteLockCell(c.optInt("pci"), c.optLong("earfcn")))
            }
        }
        LteLockState(ll.optBoolean("active"), cells)
    }

    val nrLock = j.optJSONObject("nrLock")?.let { nl ->
        NrLockState(
            active = nl.optBoolean("active"),
            type = nl.optInt("type", 2),
            pci = if (nl.has("pci")) nl.optInt("pci") else null,
            pcis = nl.optJSONArray("pcis")?.toInts() ?: emptyList(),
            band = if (nl.has("band")) nl.optInt("band") else null,
            scs = if (nl.has("scs")) nl.optInt("scs") else null,
            arfcn = if (nl.has("arfcn")) nl.optLong("arfcn") else null,
        )
    }
    return ModemState(hw, ssp, lteLock, nrLock)
}
