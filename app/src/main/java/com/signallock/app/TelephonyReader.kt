package com.signallock.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellIdentityLte
import android.telephony.CellIdentityNr
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat

data class CellReading(
    val kind: String,
    val bands: List<Int>,
    val arfcn: Long?,
    val pci: Int?,
    val rsrp: Int?,
    val rsrq: Int?,
    val sinr: Int?,
    /** 是否为系统上报的已注册（服务）小区。 */
    val registered: Boolean = false,
    /** 信道带宽（kHz）。LTE 由系统上报；NR 系统不提供，保持 null。 */
    val bandwidthKHz: Int? = null,
)

data class TelephonyReading(
    val operatorName: String,
    val networkType: String,
    val nr: CellReading? = null,
    val lte: CellReading? = null,
    val note: String? = null,
    /** 本次扫描到的全部 4G / 5G 小区（服务小区 + 邻区），已按 服务小区优先、综合评分降序 排序。 */
    val cells: List<CellReading> = emptyList(),
)

/** 通过 Android TelephonyManager 读取服务小区与邻区（仅用于界面展示 / 推荐，不参与锁频控制）。 */
object TelephonyReader {
    fun hasPhonePermission(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    fun hasLocationPermission(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun read(ctx: Context, simSlot: Int): TelephonyReading {
        val defaultTm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        if (!hasPhonePermission(ctx)) {
            return TelephonyReading("未知", "未知", note = "未授予“电话状态”权限，无法读取服务小区")
        }

        var tm = defaultTm
        var simNote: String? = null
        try {
            val sm = ctx.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
            val info = sm.activeSubscriptionInfoList?.firstOrNull { it.simSlotIndex == simSlot - 1 }
            if (info != null) {
                tm = defaultTm.createForSubscriptionId(info.subscriptionId)
            } else {
                simNote = "SIM $simSlot 未检测到卡槽对应订阅，显示当前默认数据卡"
            }
        } catch (_: Throwable) {
        }

        val operator = runCatching { tm.networkOperatorName }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: runCatching { tm.simOperatorName }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: "未知运营商"
        val netType = networkTypeName(runCatching { tm.dataNetworkType }.getOrDefault(TelephonyManager.NETWORK_TYPE_UNKNOWN))

        if (!hasLocationPermission(ctx)) {
            return TelephonyReading(operator, netType, note = "未授予位置权限，无法读取小区信息（无法显示服务小区 / 邻区与推荐）")
        }

        val cells = try {
            tm.allCellInfo
        } catch (e: SecurityException) {
            return TelephonyReading(operator, netType, note = "缺少权限，无法读取服务小区：${e.message}")
        } catch (e: Throwable) {
            return TelephonyReading(operator, netType, note = "读取服务小区失败：${e.message}")
        }
        if (cells.isNullOrEmpty()) {
            return TelephonyReading(
                operator, netType,
                note = simNote ?: "无小区信息（请确认系统定位开关已开启，并授予精确位置权限）",
            )
        }

        val collected = ArrayList<CellReading>()
        for (ci in cells) {
            when (ci) {
                is CellInfoNr -> readNr(ci)?.let { collected.add(it) }
                is CellInfoLte -> readLte(ci)?.let { collected.add(it) }
            }
        }
        val sorted = collected.sortedWith(
            compareByDescending<CellReading> { it.registered }.thenByDescending { CellAnalyzer.score(it) }
        )
        val nr = sorted.firstOrNull { it.kind == "NR" }
        val lte = sorted.firstOrNull { it.kind == "LTE" }
        val note = when {
            simNote != null -> simNote
            sorted.isEmpty() -> "未读取到 4G / 5G 小区（请确认系统定位开关已开启）"
            else -> null
        }
        return TelephonyReading(operator, netType, nr, lte, note, sorted)
    }

    private fun readNr(ci: CellInfoNr): CellReading? {
        val id = ci.cellIdentity as? CellIdentityNr ?: return null
        val ss = ci.cellSignalStrength as? CellSignalStrengthNr
        val bands = runCatching { id.bands?.toList() ?: emptyList() }.getOrDefault(emptyList())
        val arfcn = runCatching { id.nrarfcn.toLong() }.getOrNull()?.takeIf { it > 0 }
        val pci = runCatching { id.pci }.getOrNull()?.takeIf { it >= 0 }
        val rsrp = ss?.ssRsrp?.takeIf { it in -170..-20 }
        val rsrq = ss?.ssRsrq?.takeIf { it in -60..30 }
        val sinr = ss?.ssSinr?.takeIf { it in -50..60 }
        return CellReading("NR", bands, arfcn, pci, rsrp, rsrq, sinr, registered = ci.isRegistered)
    }

    private fun readLte(ci: CellInfoLte): CellReading? {
        val id = ci.cellIdentity as? CellIdentityLte ?: return null
        val ss = ci.cellSignalStrength as? CellSignalStrengthLte
        val bands = runCatching { id.bands?.toList() ?: emptyList() }.getOrDefault(emptyList())
        val arfcn = runCatching { id.earfcn.toLong() }.getOrNull()?.takeIf { it > 0 }
        val pci = runCatching { id.pci }.getOrNull()?.takeIf { it >= 0 }
        val rsrp = ss?.rsrp?.takeIf { it in -170..-20 }
        val rsrq = ss?.rsrq?.takeIf { it in -60..30 }
        val sinr = ss?.rssnr?.takeIf { it in -50..60 }
        // getBandwidth(): 单位 kHz；未知时系统返回 Integer.MAX_VALUE，这里只接受 100 kHz – 100 MHz 的有效值。
        val bw = runCatching { id.bandwidth }.getOrNull()?.takeIf { it in 100..100000 }
        return CellReading("LTE", bands, arfcn, pci, rsrp, rsrq, sinr, registered = ci.isRegistered, bandwidthKHz = bw)
    }

    private fun networkTypeName(type: Int): String = when (type) {
        TelephonyManager.NETWORK_TYPE_NR -> "5G NR"
        TelephonyManager.NETWORK_TYPE_LTE -> "4G LTE"
        19 -> "4G+ LTE CA" // NETWORK_TYPE_LTE_CA
        TelephonyManager.NETWORK_TYPE_IWLAN -> "VoWiFi"
        TelephonyManager.NETWORK_TYPE_UMTS,
        TelephonyManager.NETWORK_TYPE_HSDPA,
        TelephonyManager.NETWORK_TYPE_HSUPA,
        TelephonyManager.NETWORK_TYPE_HSPA,
        TelephonyManager.NETWORK_TYPE_HSPAP,
        TelephonyManager.NETWORK_TYPE_TD_SCDMA -> "3G"
        TelephonyManager.NETWORK_TYPE_GSM,
        TelephonyManager.NETWORK_TYPE_GPRS,
        TelephonyManager.NETWORK_TYPE_EDGE,
        TelephonyManager.NETWORK_TYPE_CDMA,
        TelephonyManager.NETWORK_TYPE_1xRTT,
        TelephonyManager.NETWORK_TYPE_EVDO_0,
        TelephonyManager.NETWORK_TYPE_EVDO_A,
        TelephonyManager.NETWORK_TYPE_EVDO_B,
        TelephonyManager.NETWORK_TYPE_EHRPD -> "2G"
        TelephonyManager.NETWORK_TYPE_UNKNOWN -> "未知"
        else -> "其他($type)"
    }
}