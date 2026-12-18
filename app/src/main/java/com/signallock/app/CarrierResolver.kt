package com.signallock.app

import android.content.Context
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager

/** 运营商识别结果：主运营商 + 识别依据 + 置信度 + 虚拟运营商标注。 */
data class CarrierMatch(
    val carrier: Carrier?,
    val plmn: String?,
    val basis: String,
    val confidence: Int,
    val mvnoName: String? = null,
) {
    fun label(): String = carrier?.name ?: "未识别运营商"
    fun fullBasis(): String = buildString {
        append(basis)
        if (!mvnoName.isNullOrBlank()) append(" · 虚拟运营商 ").append(mvnoName)
    }
}

/**
 * 多源运营商识别：手动选择 > SIM PLMN > 网络 PLMN > 运营商名 / SPN 模糊匹配。
 * 覆盖大陆四大运营商与内置 31 家境外运营商，同时识别常见虚拟运营商品牌。
 */
object CarrierResolver {
    private val mvnoBrands: List<Pair<String, List<String>>> = listOf(
        "小米移动" to listOf("小米移动", "MI MOBILE", "XIAOMI MVNO"),
        "京东通信" to listOf("京东通信", "JINGDONG"),
        "阿里通信" to listOf("阿里通信", "ALICOM"),
        "蜗牛移动" to listOf("蜗牛移动", "SNAIL", "免卡"),
        "分享通信" to listOf("分享通信", "SHARING"),
        "天音移动" to listOf("天音移动", "天音"),
        "迪信通" to listOf("迪信通", "DIXIN"),
        "话机世界" to listOf("话机世界"),
        "远特通信" to listOf("远特通信", "远特"),
        "三五互联" to listOf("三五互联"),
        "中兴视通" to listOf("中兴视通", "ZTE VISION"),
        "联想懂的通信" to listOf("懂的通信", "联想懂的"),
        "民生通讯" to listOf("民生通讯"),
        "海航通信" to listOf("海航通信"),
        "国美极信" to listOf("国美极信", "极信通信"),
        "恒大和通信" to listOf("恒大和"),
        "网信移动" to listOf("网信移动"),
        "乐语通信" to listOf("乐语通信"),
    )

    private fun matchMvno(vararg names: String?): String? {
        for (n in names) {
            val s = n?.trim()?.uppercase() ?: continue
            if (s.isEmpty()) continue
            for ((brand, keys) in mvnoBrands) {
                if (keys.any { s.contains(it.uppercase()) }) return brand
            }
        }
        return null
    }

    private fun cleanPlmn(raw: String?): Pair<String, String>? {
        val digits = raw?.filter { it.isDigit() } ?: return null
        if (digits.length < 5 || digits.length > 6) return null
        return digits.substring(0, 3) to digits.substring(3)
    }

    /** 读取 SIM / 网络 PLMN 与名称并解析运营商。manualId 非空时优先使用手动选择。 */
    fun resolve(ctx: Context, tables: BandTables, simSlot: Int, manualId: String?): CarrierMatch {
        if (!manualId.isNullOrBlank()) {
            tables.carrierById(manualId)?.let {
                return CarrierMatch(it, null, "手动选择", 100)
            }
        }
        val defaultTm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        var tm = defaultTm
        runCatching {
            if (defaultTm != null) {
                val sm = ctx.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
                val info = sm?.activeSubscriptionInfoList?.firstOrNull { it.simSlotIndex == simSlot - 1 }
                if (info != null) tm = defaultTm.createForSubscriptionId(info.subscriptionId)
            }
        }
        val simPlmn = runCatching { tm?.simOperator }.getOrNull()
        val netPlmn = runCatching { tm?.networkOperator }.getOrNull()
        val simName = runCatching { tm?.simOperatorName }.getOrNull()
        val netName = runCatching { tm?.networkOperatorName }.getOrNull()

        val mvno = matchMvno(simName, netName)

        val sim = cleanPlmn(simPlmn)
        val net = cleanPlmn(netPlmn)
        val simCarrier = sim?.let { tables.findByPlmn(it.first, it.second) }
        val netCarrier = net?.let { tables.findByPlmn(it.first, it.second) }

        if (simCarrier != null) {
            return CarrierMatch(simCarrier, sim.first + sim.second, "SIM PLMN ${sim.first + sim.second}", if (mvno != null) 92 else 96, mvno)
        }
        if (netCarrier != null) {
            return CarrierMatch(netCarrier, net.first + net.second, "网络 PLMN ${net.first + net.second}", 90, mvno)
        }
        val named = tables.findByName(netName) ?: tables.findByName(simName)
        if (named != null) {
            return CarrierMatch(named, null, "运营商名称匹配", 72, mvno)
        }
        // 大陆运营商名称兜底
        val text = listOfNotNull(simName, netName).joinToString(" ")
        val cn = listOf(
            "中国移动" to "cmcc", "中国联通" to "cucc", "中国电信" to "ctcc", "中国广电" to "cbng",
        ).firstOrNull { text.contains(it.first) }
        if (cn != null) {
            tables.carrierById(cn.second)?.let {
                return CarrierMatch(it, null, "运营商名称匹配", 68, mvno)
            }
        }
        return CarrierMatch(null, sim?.let { it.first + it.second } ?: net?.let { it.first + it.second }, "未识别 PLMN", 20, mvno)
    }
}
