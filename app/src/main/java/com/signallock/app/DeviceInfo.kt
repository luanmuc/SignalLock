package com.signallock.app

import android.os.Build

data class DeviceDiag(
    val model: String,
    val android: String,
    val soc: String,
    val baseband: String,
    val platform: String,
) {
    fun socLine(): String = if (baseband.isNotBlank() && baseband != soc) "$soc · 基带 $baseband" else soc
}

/** 芯片 / 基带目录：把 Build 里的代号映射成可读的 SoC 与基带厂商。 */
object DeviceInfo {
    private data class Rule(val token: String, val vendor: String, val name: String)

    private val rules: List<Rule> = listOf(
        // Qualcomm
        Rule("sm8750", "高通", "骁龙 8 Elite"),
        Rule("sun", "高通", "骁龙 8 Elite"),
        Rule("sm8650", "高通", "骁龙 8 Gen 3"),
        Rule("pineapple", "高通", "骁龙 8 Gen 3"),
        Rule("sm8635", "高通", "骁龙 8s Gen 3"),
        Rule("sm8550", "高通", "骁龙 8 Gen 2"),
        Rule("kalama", "高通", "骁龙 8 Gen 2"),
        Rule("sm8475", "高通", "骁龙 8+ Gen 1"),
        Rule("sm8450", "高通", "骁龙 8 Gen 1"),
        Rule("taro", "高通", "骁龙 8 Gen 1"),
        Rule("sm8350", "高通", "骁龙 888"),
        Rule("lahaina", "高通", "骁龙 888"),
        Rule("sm8250", "高通", "骁龙 870 / 865"),
        Rule("kona", "高通", "骁龙 865"),
        Rule("sm8150", "高通", "骁龙 855"),
        Rule("sm7750", "高通", "骁龙 7+ Gen 3"),
        Rule("sm7675", "高通", "骁龙 7+ Gen 3"),
        Rule("sm7550", "高通", "骁龙 7 Gen 3"),
        Rule("sm7475", "高通", "骁龙 7+ Gen 2"),
        Rule("sm7450", "高通", "骁龙 7 Gen 1"),
        Rule("sm7325", "高通", "骁龙 778G"),
        Rule("sm7250", "高通", "骁龙 765G"),
        Rule("sm7150", "高通", "骁龙 730G"),
        Rule("sm7125", "高通", "骁龙 720G"),
        Rule("sm6375", "高通", "骁龙 695"),
        Rule("sm6350", "高通", "骁龙 690"),
        Rule("sm6225", "高通", "骁龙 680 / 685"),
        Rule("sm6115", "高通", "骁龙 662"),
        Rule("sdm845", "高通", "骁龙 845"),
        Rule("sdm710", "高通", "骁龙 710"),
        Rule("msm8998", "高通", "骁龙 835"),
        Rule("msm8996", "高通", "骁龙 820"),
        // MediaTek
        Rule("mt6991", "联发科", "天玑 9400"),
        Rule("mt6989", "联发科", "天玑 9300 / 9300+"),
        Rule("mt6985", "联发科", "天玑 9200 / 9200+"),
        Rule("mt6983", "联发科", "天玑 9000 / 9000+"),
        Rule("mt6899", "联发科", "天玑 8400"),
        Rule("mt6897", "联发科", "天玑 8300 / 8350"),
        Rule("mt6896", "联发科", "天玑 8200"),
        Rule("mt6895", "联发科", "天玑 8100 / 8000"),
        Rule("mt6893", "联发科", "天玑 1200"),
        Rule("mt6877", "联发科", "天玑 900"),
        Rule("mt6833", "联发科", "天玑 700"),
        Rule("mt6789", "联发科", "天玑 7020 / Helio G99"),
        Rule("mt6785", "联发科", "Helio G90T"),
        Rule("mt6769", "联发科", "Helio G88 / G85"),
        Rule("mt6765", "联发科", "Helio P35 / G35"),
        // Samsung / Google / Huawei / Unisoc
        Rule("exynos2400", "三星", "Exynos 2400"),
        Rule("exynos2200", "三星", "Exynos 2200"),
        Rule("exynos2100", "三星", "Exynos 2100"),
        Rule("exynos990", "三星", "Exynos 990"),
        Rule("exynos9820", "三星", "Exynos 9820"),
        Rule("tensor g4", "Google", "Tensor G4"),
        Rule("tensor g3", "Google", "Tensor G3"),
        Rule("tensor g2", "Google", "Tensor G2"),
        Rule("tensor", "Google", "Tensor"),
        Rule("kirin9000s", "华为", "麒麟 9000S"),
        Rule("kirin9000", "华为", "麒麟 9000"),
        Rule("kirin990", "华为", "麒麟 990"),
        Rule("kirin980", "华为", "麒麟 980"),
        Rule("kirin810", "华为", "麒麟 810"),
        Rule("t618", "紫光展锐", "展锐 T618"),
        Rule("t820", "紫光展锐", "展锐 T820"),
        Rule("t760", "紫光展锐", "展锐 T760"),
        Rule("t606", "紫光展锐", "展锐 T606"),
        Rule("ums512", "紫光展锐", "展锐 T618 / T610"),
        Rule("ud710", "紫光展锐", "展锐 T740"),
    )

    private fun basebandOf(vendor: String): String = when (vendor) {
        "高通" -> "高通（Qualcomm）"
        "联发科" -> "联发科（MediaTek）"
        "三星" -> "三星（Exynos）"
        "华为" -> "华为巴龙（Balong）"
        "Google" -> "三星（Exynos）"
        "紫光展锐" -> "紫光展锐（Unisoc）"
        else -> "未知"
    }

    fun describe(): DeviceDiag {
        val model = listOf(Build.MANUFACTURER, Build.MODEL).filter { it.isNotBlank() }.joinToString(" ")
            .replaceFirstChar { it.uppercase() }
        val socModel = runCatching { Build::class.java.getField("SOC_MODEL").get(null) as? String }.getOrNull()
            ?: runCatching { Build.SOC_MODEL }.getOrNull()
        val socMfr = runCatching { Build.SOC_MANUFACTURER }.getOrNull()
        val platform = listOfNotNull(
            runCatching { Build.BOARD }.getOrNull(),
            runCatching { Build.HARDWARE }.getOrNull(),
        ).filter { it.isNotBlank() }.distinct().joinToString(" / ")
        val raw = listOfNotNull(socModel, platform).joinToString(" ").lowercase()
        val hit = rules.firstOrNull { raw.contains(it.token) }
        val vendor = hit?.vendor ?: when {
            socMfr?.contains("qualcomm", true) == true || raw.contains("qcom") || raw.contains("sm") -> "高通"
            socMfr?.contains("mediatek", true) == true || raw.contains("mt") -> "联发科"
            socMfr?.contains("samsung", true) == true || raw.contains("exynos") -> "三星"
            socMfr?.contains("google", true) == true || raw.contains("tensor") -> "Google"
            socMfr?.contains("huawei", true) == true || raw.contains("kirin") -> "华为"
            socMfr?.contains("unisoc", true) == true || raw.contains("spreadtrum") -> "紫光展锐"
            else -> "未知"
        }
        val socName = hit?.name ?: socModel?.takeIf { it.isNotBlank() } ?: if (vendor == "未知") "未识别" else vendor
        return DeviceDiag(
            model = model.ifBlank { Build.MODEL.ifBlank { "未知" } },
            android = "Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）",
            soc = socName,
            baseband = if (vendor == "未知") "未知" else basebandOf(vendor),
            platform = platform.ifBlank { "未知" },
        )
    }

    fun qmiChannel(): String = "QMI over QRTR（高通 NAS / DMS，KernelSU Root）"
}
