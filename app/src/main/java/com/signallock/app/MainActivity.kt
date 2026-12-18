package com.signallock.app

import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var loading = false
    private var speedTesting = false

    private lateinit var tvRootStatus: TextView
    private lateinit var tvOperator: TextView
    private lateinit var tvNetType: TextView
    private lateinit var tvBand: TextView
    private lateinit var tvArfcn: TextView
    private lateinit var tvBandwidth: TextView
    private lateinit var tvPci: TextView
    private lateinit var tvRsrpValue: TextView
    private lateinit var tvSinrValue: TextView
    private lateinit var tvRsrqValue: TextView
    private lateinit var tvServingNote: TextView
    private lateinit var strategyBox: LinearLayout
    private lateinit var tvStrategyDesc: TextView
    private lateinit var recBox: LinearLayout
    private lateinit var btnUseRecommend: Button
    private lateinit var bandStatBox: LinearLayout
    private lateinit var cellListBox: LinearLayout
    private lateinit var tvCellNote: TextView
    private lateinit var tvSspLte: TextView
    private lateinit var tvSspNrSa: TextView
    private lateinit var tvSspNrNsa: TextView
    private lateinit var tvSspMode: TextView
    private lateinit var tvSspRat: TextView
    private lateinit var tvLteLock: TextView
    private lateinit var tvNrLock: TextView
    private lateinit var tvLastLock: TextView
    private lateinit var tvDiagModel: TextView
    private lateinit var tvDiagAndroid: TextView
    private lateinit var tvDiagSoc: TextView
    private lateinit var tvDiagCarrier: TextView
    private lateinit var tvDiagRoot: TextView
    private lateinit var tvDiagChannel: TextView

    private lateinit var tables: BandTables
    private var lastReading: TelephonyReading? = null
    private var lastPlan: LockPlan? = null
    private var lastStateJson: String? = null
    private var carrierMatch: CarrierMatch? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshAll() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tables = BandTables.get(this)

        tvRootStatus = findViewById(R.id.tvRootStatus)
        tvOperator = findViewById(R.id.tvOperator)
        tvNetType = findViewById(R.id.tvNetType)
        tvBand = findViewById(R.id.tvBand)
        tvArfcn = findViewById(R.id.tvArfcn)
        tvBandwidth = findViewById(R.id.tvBandwidth)
        tvPci = findViewById(R.id.tvPci)
        tvRsrpValue = findViewById(R.id.tvRsrpValue)
        tvSinrValue = findViewById(R.id.tvSinrValue)
        tvRsrqValue = findViewById(R.id.tvRsrqValue)
        tvServingNote = findViewById(R.id.tvServingNote)
        strategyBox = findViewById(R.id.strategyBox)
        tvStrategyDesc = findViewById(R.id.tvStrategyDesc)
        recBox = findViewById(R.id.recBox)
        btnUseRecommend = findViewById(R.id.btnUseRecommend)
        bandStatBox = findViewById(R.id.bandStatBox)
        cellListBox = findViewById(R.id.cellListBox)
        tvCellNote = findViewById(R.id.tvCellNote)
        tvSspLte = findViewById(R.id.tvSspLte)
        tvSspNrSa = findViewById(R.id.tvSspNrSa)
        tvSspNrNsa = findViewById(R.id.tvSspNrNsa)
        tvSspMode = findViewById(R.id.tvSspMode)
        tvSspRat = findViewById(R.id.tvSspRat)
        tvLteLock = findViewById(R.id.tvLteLock)
        tvNrLock = findViewById(R.id.tvNrLock)
        tvLastLock = findViewById(R.id.tvLastLock)
        tvDiagModel = findViewById(R.id.tvDiagModel)
        tvDiagAndroid = findViewById(R.id.tvDiagAndroid)
        tvDiagSoc = findViewById(R.id.tvDiagSoc)
        tvDiagCarrier = findViewById(R.id.tvDiagCarrier)
        tvDiagRoot = findViewById(R.id.tvDiagRoot)
        tvDiagChannel = findViewById(R.id.tvDiagChannel)

        findViewById<TextView>(R.id.tvDevice).text = buildString {
            append(Build.MANUFACTURER.replaceFirstChar { it.uppercase() })
            append(" ")
            append(Build.MODEL)
            append(" · Android ")
            append(Build.VERSION.RELEASE)
        }

        fillDiagnostics()
        buildStrategyButtons()

        findViewById<View>(R.id.btnRefresh).setOnClickListener { refreshAll() }
        findViewById<View>(R.id.btnBandLock).setOnClickListener {
            startActivity(Intent(this, BandLockActivity::class.java))
        }
        findViewById<View>(R.id.btnCellLock).setOnClickListener {
            startActivity(Intent(this, CellLockActivity::class.java))
        }
        findViewById<View>(R.id.btnReset).setOnClickListener { confirmReset() }
        findViewById<View>(R.id.btnLogs).setOnClickListener {
            startActivity(Intent(this, LogActivity::class.java))
        }
        findViewById<View>(R.id.btnSpeedTest).setOnClickListener { runSpeedTest() }
        findViewById<View>(R.id.btnExportReport).setOnClickListener { exportReport() }
        tvOperator.setOnClickListener { showCarrierPicker() }
        btnUseRecommend.setOnClickListener { useRecommendation() }
        BottomNav.bind(this, "home")

        if (!TelephonyReader.hasPhonePermission(this) || !TelephonyReader.hasLocationPermission(this)) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_PHONE_STATE,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                )
            )
        }
    }

    override fun onResume() {
        super.onResume()
        tvLastLock.text = Prefs.lastLock(this) ?: "—"
        refreshAll()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun makeText(value: String, sizeSp: Float, colorRes: Int, bold: Boolean = false): TextView {
        val tv = TextView(this)
        tv.text = value
        tv.setTextSize(sizeSp)
        tv.setTextColor(ContextCompat.getColor(this, colorRes))
        if (bold) tv.setTypeface(null, Typeface.BOLD)
        tv.setLineSpacing(0f, 1.15f)
        return tv
    }

    private fun blockBox(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.bg_band_item)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) }
    }

    private fun fillDiagnostics() {
        val d = DeviceInfo.describe()
        tvDiagModel.text = d.model
        tvDiagAndroid.text = d.android
        tvDiagSoc.text = d.socLine()
        tvDiagChannel.text = DeviceInfo.qmiChannel()
    }

    // ---------- 策略选择 ----------

    private fun buildStrategyButtons() {
        strategyBox.removeAllViews()
        val defs = listOf("auto" to "自动", "peak" to "峰值", "balanced" to "均衡", "coverage" to "覆盖")
        for ((i, def) in defs.withIndex()) {
            val (key, label) = def
            val tv = TextView(this).apply {
                text = label
                textSize = 12.5f
                gravity = Gravity.CENTER
                setTypeface(null, Typeface.BOLD)
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f).apply {
                    leftMargin = if (i == 0) 0 else dp(6)
                }
            }
            tv.setOnClickListener {
                Prefs.setStrategyKey(this, key)
                lastReading?.let { renderRecommendation(it) }
            }
            strategyBox.addView(tv)
        }
    }

    private fun paintStrategyButtons(selectedKey: String) {
        for (i in 0 until strategyBox.childCount) {
            val tv = strategyBox.getChildAt(i) as TextView
            val keys = listOf("auto", "peak", "balanced", "coverage")
            val active = keys.getOrNull(i) == selectedKey
            tv.setBackgroundResource(if (active) R.drawable.bg_tab_selected else R.drawable.bg_tab_unselected)
            tv.setTextColor(ContextCompat.getColor(this, if (active) R.color.white else R.color.text_secondary))
        }
    }

    // ---------- 运营商选择 ----------

    private fun showCarrierPicker() {
        val items = ArrayList<String>()
        items.add("自动识别（SIM / 网络 PLMN）")
        for (c in tables.carriers) {
            items.add("${c.name}（${c.short} · ${c.mcc}${c.mnc.firstOrNull() ?: ""}）")
        }
        val current = Prefs.manualCarrierId(this)
        val checked = if (current == null) 0 else {
            val idx = tables.carriers.indexOfFirst { it.id == current }
            if (idx >= 0) idx + 1 else 0
        }
        AlertDialog.Builder(this)
            .setTitle("选择运营商（影响频段部署先验）")
            .setSingleChoiceItems(items.toTypedArray(), checked) { dialog, which ->
                if (which == 0) Prefs.setManualCarrierId(this, null)
                else Prefs.setManualCarrierId(this, tables.carriers[which - 1].id)
                dialog.dismiss()
                refreshAll()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------- 刷新 ----------

    private fun refreshAll() {
        if (loading) return
        loading = true
        val sim = Prefs.simSlot(this)
        tvRootStatus.visibility = View.VISIBLE
        tvRootStatus.setBackgroundResource(R.drawable.bg_banner_info)
        tvRootStatus.setTextColor(ContextCompat.getColor(this, R.color.primary))
        tvRootStatus.text = "正在读取基带状态与小区信号…首次使用时请在 KernelSU 弹窗中允许“信号锁频”获取 Root。"

        val appContext = applicationContext
        io.execute {
            val reading = TelephonyReader.read(appContext, sim)
            val match = CarrierResolver.resolve(appContext, tables, sim, Prefs.manualCarrierId(appContext))
            val result = Modem.state(appContext, sim)
            main.post {
                if (isFinishing || isDestroyed) return@post
                loading = false
                carrierMatch = match
                applyTelephony(reading)
                applyState(result)
            }
        }
    }

    private fun applyTelephony(reading: TelephonyReading) {
        lastReading = reading
        val match = carrierMatch
        tvOperator.text = (match?.carrier?.name ?: reading.operatorName) + " ›"
        tvNetType.text = reading.networkType
        tvDiagCarrier.text = buildString {
            append(match?.label() ?: reading.operatorName)
            match?.let { m ->
                append(" · ")
                append(m.fullBasis())
                if (!m.plmn.isNullOrBlank()) append(" · PLMN ${m.plmn}")
            }
            append(" · 点击运营商可切换")
        }

        renderRecommendation(reading)

        val primary = reading.nr ?: reading.lte
        if (primary == null) {
            tvBand.text = "—"
            tvArfcn.text = "—"
            tvBandwidth.text = "—"
            tvPci.text = "—"
            setMetricTiles(null, null, null)
            tvServingNote.text = reading.note ?: "未读取到服务小区"
            tvServingNote.visibility = View.VISIBLE
            return
        }

        val band = BandAdvisor.cellBand(primary, tables)
        tvBand.text = if (primary.bands.isEmpty()) {
            if (band > 0) (if (primary.kind == "NR") "5G n$band" else "4G B$band")
            else if (primary.kind == "NR") "5G" else "4G"
        } else if (primary.kind == "NR") {
            "5G " + primary.bands.joinToString("、") { BandInfo.nrLabel(it) }
        } else {
            "4G " + primary.bands.joinToString("、") { BandInfo.lteLabel(it) }
        }
        val freq = cellFreqText(primary, band)
        tvArfcn.text = primary.arfcn?.let {
            val base = if (primary.kind == "NR") "NR-ARFCN $it" else "EARFCN $it"
            if (freq != null) "$base · $freq" else base
        } ?: "—"
        tvBandwidth.text = CellAnalyzer.bandwidthText(primary)
        tvPci.text = primary.pci?.toString() ?: "—"
        setMetricTiles(primary.rsrp, primary.sinr, primary.rsrq)

        val notes = ArrayList<String>()
        if (primary.kind == "NR") {
            reading.lte?.let { anchor ->
                notes.add("LTE 锚点：${CellAnalyzer.bandListLabel(anchor)} · PCI ${anchor.pci ?: "—"} · ${CellAnalyzer.metricsText(anchor)}")
            }
        }
        reading.note?.let { notes.add(it) }
        tvServingNote.text = notes.joinToString("\n")
        tvServingNote.visibility = if (notes.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun cellFreqText(c: CellReading, band: Int): String? {
        val arfcn = c.arfcn ?: return null
        val mhz = if (c.kind == "NR") {
            Arfcn.nrToMhz(arfcn.toInt())
        } else {
            tables.lteBand(band)?.let { Arfcn.lteToMhz(arfcn.toInt(), it) }
        }
        return mhz?.let { Arfcn.freqText(it) }
    }

    private fun setMetricTiles(rsrp: Int?, sinr: Int?, rsrq: Int?) {
        tvRsrpValue.text = rsrp?.toString() ?: "—"
        tvRsrpValue.setTextColor(ContextCompat.getColor(this, when {
            rsrp == null -> R.color.text_primary
            rsrp >= -90 -> R.color.success
            rsrp >= -105 -> R.color.warning
            else -> R.color.danger
        }))
        tvSinrValue.text = sinr?.toString() ?: "—"
        tvSinrValue.setTextColor(ContextCompat.getColor(this, when {
            sinr == null -> R.color.text_primary
            sinr >= 10 -> R.color.success
            sinr >= 0 -> R.color.warning
            else -> R.color.danger
        }))
        tvRsrqValue.text = rsrq?.toString() ?: "—"
        tvRsrqValue.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
    }

    // ---------- 频段推荐 / 排行 / 小区明细 ----------

    private fun makeChip(label: String, textColor: Int, bgColor: Int, marginLeftPx: Int = 0): TextView {
        val tv = makeText(label, 10.5f, textColor, true)
        tv.setBackgroundResource(R.drawable.bg_badge)
        tv.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, bgColor))
        tv.setPadding(dp(7), dp(3), dp(7), dp(3))
        tv.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { leftMargin = marginLeftPx }
        return tv
    }

    private fun scoreColorRes(score: Int): Int = when {
        score >= 75 -> R.color.mint_text
        score >= 55 -> R.color.primary
        else -> R.color.amber_text
    }

    private fun renderRecommendation(reading: TelephonyReading) {
        val measured = Prefs.loadMeasured(this)
        val prefKey = Prefs.strategyKey(this)
        val carrier = carrierMatch?.carrier
        val strategy = if (prefKey == "auto") {
            BandAdvisor.autoStrategy(tables, carrier, reading.cells, measured)
        } else {
            LockStrategy.of(prefKey)
        }
        paintStrategyButtons(prefKey)
        tvStrategyDesc.text = buildString {
            if (prefKey == "auto") append("自动识别：") else append("手动策略：")
            append("「${strategy.label}」· ${strategy.desc}")
        }

        val plan = BandAdvisor.plan(tables, carrier, reading.cells, strategy, measured)
        lastPlan = plan
        recBox.removeAllViews()
        val primary = plan.primary
        btnUseRecommend.isEnabled = primary != null
        btnUseRecommend.alpha = if (primary != null) 1f else 0.45f

        if (primary == null) {
            val tv = makeText("暂无可用频段数据\n" + plan.reason, 13f, R.color.text_primary)
            tv.setBackgroundResource(R.drawable.bg_recommend)
            tv.setPadding(dp(13), dp(12), dp(13), dp(12))
            recBox.addView(tv)
        } else {
            val hero = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_recommend)
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }

            val badge = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_brand)
            }
            badge.addView(makeText(primary.bandLabel, 25f, R.color.white, true))
            badge.addView(makeText("${primary.kindName} · ${primary.bw}MHz", 10f, R.color.white).apply { alpha = 0.92f })
            hero.addView(badge, LinearLayout.LayoutParams(dp(86), dp(86)))

            val mid = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                ).apply { leftMargin = dp(12) }
            }
            val chipRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            chipRow.addView(makeChip("★ 推荐", R.color.primary, R.color.primary_soft))
            if (primary.role.isNotBlank()) {
                chipRow.addView(makeChip(primary.role, R.color.mint_text, R.color.mint_soft, dp(6)))
            }
            mid.addView(chipRow)

            val why = when {
                primary.measuredMbps != null -> String.format(Locale.US, "本机测速 %.1f Mbps", primary.measuredMbps)
                primary.localCell?.rsrp != null -> "本机实测 ${primary.localCell.rsrp} dBm"
                primary.isCurrent -> "当前驻留频段"
                else -> "运营商部署先验"
            }
            mid.addView(makeText(why, 12f, R.color.text_secondary).apply {
                setPadding(0, dp(6), 0, 0)
            })
            mid.addView(makeText("优先锁定 ${primary.fullLabel}", 16f, R.color.text_primary, true).apply {
                setPadding(0, dp(2), 0, 0)
            })
            mid.addView(makeText(
                "容量 ${primary.score} · 覆盖 ${primary.cov} · ${primary.bw}MHz",
                12f, R.color.text_secondary,
            ).apply { setPadding(0, dp(3), 0, 0) })
            hero.addView(mid)

            val sc = primary.finalScore.roundToInt()
            val right = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            right.addView(makeText(sc.toString(), 26f, scoreColorRes(sc), true))
            right.addView(makeText("综合分", 10f, R.color.text_secondary))
            hero.addView(right, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { leftMargin = dp(8) })
            recBox.addView(hero)

            if (plan.nrBands.isNotEmpty() || plan.lteBands.isNotEmpty()) {
                val setTv = makeText("建议锁定：${plan.targetLine()}", 12f, R.color.primary, true)
                setTv.setBackgroundResource(R.drawable.bg_pill)
                setTv.setPadding(dp(12), dp(6), dp(12), dp(6))
                recBox.addView(setTv, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(10) })
            }

            val detailText = buildString {
                append(plan.reason)
                if (primary.note.isNotBlank()) append("\n").append(primary.note)
                primary.localCell?.let { append("\n本机实测：").append(CellAnalyzer.metricsText(it)) }
            }
            recBox.addView(makeText(detailText, 12f, R.color.text_secondary).apply { setLineSpacing(0f, 1.25f) },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(10) })
        }

        renderBandRanking(plan.advices, primary)
        renderCellList(reading.cells)

        val notes = ArrayList<String>()
        reading.note?.let { notes.add(it) }
        if (reading.cells.isNotEmpty()) {
            notes.add("共扫描到 ${reading.cells.size} 个 4G / 5G 小区；邻区数量取决于系统与厂商上报，部分机型只返回服务小区。")
            if (reading.cells.any { it.kind == "NR" }) {
                notes.add("带宽说明：4G 为系统上报的实测信道带宽；5G 信道带宽系统未直接提供，显示的是频段常见配置参考值，实际以运营商网络为准。")
            }
        }
        notes.add("推荐算法：运营商部署先验 + 本机实测（小区信号或测速）按 42% / 58% 加权；「自动」策略根据当前驻留与信号强度在峰值 / 均衡 / 覆盖之间切换。")
        notes.add("评分口径：运营商容量分 / 覆盖分来自内置部署表；4G / 5G 频段及 ARFCN 区间遵循 3GPP TS 36.101 / 38.104。")
        tvCellNote.text = notes.joinToString("\n")
    }

    private fun renderBandRanking(advices: List<BandAdvice>, primary: BandAdvice?) {
        bandStatBox.removeAllViews()
        if (advices.isEmpty()) {
            bandStatBox.addView(makeText("暂无频段数据", 13f, R.color.text_secondary).apply {
                setPadding(0, dp(8), 0, 0)
            })
            return
        }
        val list = advices.take(10)
        list.forEachIndexed { idx, a ->
            val box = blockBox()
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val rank = TextView(this).apply {
                text = (idx + 1).toString()
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_badge)
                backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this@MainActivity, if (idx == 0) R.color.blue_soft else R.color.surface_soft)
                )
                setTextColor(ContextCompat.getColor(this@MainActivity, if (idx == 0) R.color.primary else R.color.text_secondary))
            }
            top.addView(rank, LinearLayout.LayoutParams(dp(28), dp(28)))

            val mid = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                ).apply { leftMargin = dp(10) }
            }
            val titleRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(makeText(a.bandLabel, 16f, R.color.text_primary, true))
            if (a.rat == "NR") {
                titleRow.addView(makeChip("NR", R.color.mint_text, R.color.mint_soft, dp(6)))
            } else {
                titleRow.addView(makeChip("LTE", R.color.primary, R.color.blue_soft, dp(6)))
            }
            if (a.isCurrent) titleRow.addView(makeChip("当前驻留", R.color.mint_text, R.color.mint_soft, dp(5)))
            if (primary != null && primary.rat == a.rat && primary.band == a.band) {
                titleRow.addView(makeChip("★ 推荐", R.color.primary, R.color.primary_soft, dp(5)))
            }
            if (a.role.isNotBlank()) {
                titleRow.addView(makeText(a.role, 11.5f, R.color.text_secondary).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { leftMargin = dp(6) }
                })
            }
            mid.addView(titleRow)

            val parts = ArrayList<String>()
            parts.add("${a.bw}MHz 带宽")
            parts.add("容量 ${a.score} · 覆盖 ${a.cov}")
            a.localCell?.rsrp?.let { parts.add("实测 $it dBm") }
            a.measuredMbps?.let { parts.add(String.format(Locale.US, "测速 %.1f Mbps", it)) }
            mid.addView(makeText(parts.joinToString(" · "), 12f, R.color.text_secondary).apply {
                setPadding(0, dp(3), 0, 0)
            })
            if (a.note.isNotBlank()) {
                mid.addView(makeText(a.note, 11.5f, R.color.text_secondary).apply {
                    setPadding(0, dp(2), 0, 0)
                    maxLines = 3
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
            }
            top.addView(mid)

            val sc = a.finalScore.roundToInt()
            val scoreCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
            }
            scoreCol.addView(makeText(sc.toString(), 19f, scoreColorRes(sc), true))
            scoreCol.addView(makeText("综合分", 10f, R.color.text_secondary))
            top.addView(scoreCol, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { leftMargin = dp(8) })
            box.addView(top)

            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = a.finalScore.roundToInt().coerceIn(0, 100)
                progressTintList = ColorStateList.valueOf(ContextCompat.getColor(this@MainActivity, R.color.primary))
                progressBackgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this@MainActivity, R.color.divider))
                minimumHeight = 0
            }
            box.addView(bar, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(6),
            ).apply { topMargin = dp(9) })

            bandStatBox.addView(box)
        }
    }

    private fun renderCellList(cells: List<CellReading>) {
        cellListBox.removeAllViews()
        if (cells.isEmpty()) {
            cellListBox.addView(makeText("暂无小区明细", 13f, R.color.text_secondary).apply {
                setPadding(0, dp(8), 0, 0)
            })
            return
        }
        cells.forEachIndexed { idx, c ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(11), 0, dp(11))
            }

            val band = BandAdvisor.cellBand(c, tables)
            val code = if (band > 0) (if (c.kind == "NR") "n$band" else "B$band") else "—"
            val badge = TextView(this).apply {
                text = code
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_badge)
                backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this@MainActivity, if (c.kind == "NR") R.color.mint_soft else R.color.blue_soft)
                )
                setTextColor(ContextCompat.getColor(
                    this@MainActivity,
                    if (c.kind == "NR") R.color.mint_text else R.color.primary,
                ))
            }
            row.addView(badge, LinearLayout.LayoutParams(dp(44), dp(44)))

            val mid = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                ).apply {
                    leftMargin = dp(10)
                    rightMargin = dp(6)
                }
            }
            val kindName = if (c.kind == "NR") "5G NR" else "4G LTE"
            mid.addView(makeText("$kindName · PCI ${c.pci ?: "—"}", 14.5f, R.color.text_primary, true))
            val freq = cellFreqText(c, band)
            val l1 = buildString {
                append(if (c.kind == "NR") "NR-ARFCN " else "EARFCN ")
                append(c.arfcn?.toString() ?: "—")
                if (freq != null) append(" · ").append(freq)
                append(" · ").append(CellAnalyzer.bandwidthText(c))
            }
            mid.addView(makeText(l1, 11.5f, R.color.text_secondary).apply {
                setPadding(0, dp(2), 0, 0)
            })
            val l2 = buildString {
                append(if (c.registered) "服务小区" else "邻区")
                c.sinr?.let { append(" · SINR $it dB") }
                c.rsrq?.let { append(" · RSRQ $it dB") }
            }
            mid.addView(makeText(l2, 11.5f, R.color.text_secondary).apply {
                setPadding(0, dp(2), 0, 0)
            })
            row.addView(mid)

            val right = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
            }
            val rsrp = c.rsrp
            if (rsrp != null) {
                val valRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.BOTTOM
                }
                val colorRes = when {
                    rsrp >= -90 -> R.color.mint_text
                    rsrp >= -105 -> R.color.amber_text
                    else -> R.color.danger
                }
                valRow.addView(makeText(rsrp.toString(), 19f, colorRes, true))
                valRow.addView(makeText(" dBm", 10f, R.color.text_secondary).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { gravity = Gravity.BOTTOM }
                })
                right.addView(valRow)
            } else {
                right.addView(makeText("—", 19f, R.color.text_secondary, true))
            }
            right.addView(makeText("评分 ${CellAnalyzer.score(c).roundToInt()} 分", 10f, R.color.text_secondary))
            row.addView(right)
            cellListBox.addView(row)

            if (idx < cells.lastIndex) {
                val divider = View(this)
                divider.setBackgroundColor(ContextCompat.getColor(this, R.color.divider))
                cellListBox.addView(divider, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(1),
                ).apply {
                    leftMargin = dp(4)
                    rightMargin = dp(4)
                })
            }
        }
    }

    private fun useRecommendation() {
        val plan = lastPlan
        val primary = plan?.primary
        if (plan == null || primary == null) {
            Toast.makeText(this, "暂无推荐，请先刷新小区数据", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, BandLockActivity::class.java)
        intent.putExtra("rec_tab", if (primary.rat == "NR") "nr" else "lte")
        if (plan.lteBands.isNotEmpty()) intent.putExtra("rec_lte", plan.lteBands.joinToString(","))
        if (plan.nrBands.isNotEmpty()) intent.putExtra("rec_nr", plan.nrBands.joinToString(","))
        val note = "已按「${plan.strategy.label}」方案勾选：${plan.targetLine()}\n${plan.reason}\n" +
            "可调整后点击“应用频段锁定”（仅本次生效，重启手机自动恢复）。"
        intent.putExtra("rec_note", note)
        startActivity(intent)
    }

    // ---------- 测速 / 导出报告 ----------

    private fun runSpeedTest() {
        if (speedTesting) return
        speedTesting = true
        Toast.makeText(this, "开始测速：请保持当前网络，约需 5–15 秒…", Toast.LENGTH_SHORT).show()
        val appContext = applicationContext
        io.execute {
            val res = SpeedTest.run()
            main.post {
                if (isFinishing || isDestroyed) return@post
                speedTesting = false
                val primary = lastPlan?.primary
                if (res.ok && primary != null) {
                    Prefs.putMeasured(appContext, "${primary.rat}:${primary.band}", res.downMbps)
                }
                val title = if (res.ok) "测速结果" else "测速失败"
                val msg = if (res.ok) {
                    val bandNote = if (primary != null) "\n记为 ${primary.fullLabel} 实测，按 42% 先验 + 58% 实测参与推荐。" else ""
                    "${res.summary()}\n下载 ${res.bytes / 1024 / 1024} MB$bandNote"
                } else res.summary()
                AlertDialog.Builder(this)
                    .setTitle(title)
                    .setMessage(msg)
                    .setPositiveButton("好", null)
                    .show()
                lastReading?.let { renderRecommendation(it) }
            }
        }
    }

    private fun exportReport() {
        val diag = DeviceInfo.describe()
        val reading = lastReading
        val plan = lastPlan
        val version = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: "?"

        val report = buildString {
            appendLine("SignalLock 诊断报告 v$version")
            appendLine("时间：${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(java.util.Date())}")
            appendLine()
            appendLine("【设备】")
            appendLine("机型：${diag.model}")
            appendLine("系统：${diag.android}")
            appendLine("芯片：${diag.socLine()}")
            appendLine("平台代号：${diag.platform}")
            appendLine("锁频通道：${DeviceInfo.qmiChannel()}")
            appendLine("Root 状态：${tvDiagRoot.text}")
            appendLine()
            appendLine("【运营商】")
            val match = carrierMatch
            if (match != null) {
                appendLine("运营商：${match.label()}")
                appendLine("识别依据：${match.fullBasis()}")
                appendLine("PLMN：${match.plmn ?: "—"}")
            } else {
                appendLine("运营商：未解析")
            }
            appendLine()
            if (plan != null) {
                appendLine("【推荐方案】")
                appendLine("策略：${plan.strategy.label}（${plan.strategy.desc}）")
                appendLine("锁定组合：${plan.targetLine()}")
                appendLine("依据：${plan.reason}")
                plan.primary?.let { p ->
                    appendLine("主频段：${p.fullLabel} · 综合 ${p.finalScore.roundToInt()} 分 · 容量 ${p.score} / 覆盖 ${p.cov}")
                    if (p.note.isNotBlank()) appendLine("说明：${p.note}")
                }
                appendLine("排行：")
                for ((i, a) in plan.advices.take(10).withIndex()) {
                    appendLine(
                        "  ${i + 1}. ${a.fullLabel} 综合 ${a.finalScore.roundToInt()} 分" +
                            "（容量 ${a.score} / 覆盖 ${a.cov} / ${a.bw}MHz）" +
                            (a.localCell?.rsrp?.let { " 实测 $it dBm" } ?: "") +
                            (a.measuredMbps?.let { String.format(Locale.US, " 测速 %.1f Mbps", it) } ?: "")
                    )
                }
                appendLine()
            }
            if (reading != null) {
                appendLine("【小区实测】")
                appendLine("运营商名：${reading.operatorName} · 网络：${reading.networkType}")
                reading.note?.let { appendLine("备注：$it") }
                for (c in reading.cells) {
                    val b = BandAdvisor.cellBand(c, tables)
                    val bandStr = if (b > 0) (if (c.kind == "NR") "n$b" else "B$b") else "未知"
                    appendLine(
                        "- ${c.kind} $bandStr · PCI ${c.pci ?: "—"} · ARFCN ${c.arfcn ?: "—"}" +
                            (cellFreqText(c, b)?.let { " · $it" } ?: "") +
                            " · 带宽 ${CellAnalyzer.bandwidthText(c)}" +
                            " · RSRP ${c.rsrp ?: "—"} dBm · RSRQ ${c.rsrq ?: "—"} dB · SINR ${c.sinr ?: "—"} dB" +
                            " · ${if (c.registered) "服务小区" else "邻区"}"
                    )
                }
                appendLine()
            }
            lastStateJson?.let {
                appendLine("【基带状态 JSON】")
                appendLine(it)
                appendLine()
            }
            appendLine("【运行日志】")
            appendLine(LogStore.dump())
        }

        val fileName = "SignalLock-report-${ReportExporter.stamp()}.txt"
        val appContext = applicationContext
        io.execute {
            val path = ReportExporter.export(appContext, fileName, report)
            main.post {
                if (isFinishing || isDestroyed) return@post
                Toast.makeText(
                    this,
                    if (path != null) "报告已导出：$path" else "导出失败，请重试",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    // ---------- 基带状态 ----------

    private fun applyState(result: CmdResult) {
        if (!result.ok) {
            rootOkUi(false)
            tvRootStatus.visibility = View.VISIBLE
            tvRootStatus.setBackgroundResource(R.drawable.bg_banner_error)
            tvRootStatus.setTextColor(ContextCompat.getColor(this, R.color.danger))
            val extra = when {
                result.stage == "timeout" || result.stage == "transport" ->
                    "\n请确认已在 KernelSU 的超级用户列表中允许“信号锁频”。"
                result.stage == "qrtr" ->
                    "\n需要 KernelSU Root 权限；若已授权仍失败，可能是机型固件不支持 QMI over QRTR。"
                else -> ""
            }
            tvRootStatus.text = "无法读取基带状态：${result.error}$extra"
            val failed = "读取失败"
            tvSspLte.text = failed
            tvSspNrSa.text = failed
            tvSspNrNsa.text = failed
            tvSspMode.text = failed
            tvSspRat.text = failed
            tvLteLock.text = failed
            tvNrLock.text = failed
            return
        }
        rootOkUi(true)
        tvRootStatus.visibility = View.GONE
        lastStateJson = result.json?.toString(2)

        val state = result.json?.let { parseModemState(it) } ?: return
        val ssp = state.ssp
        tvSspLte.text = ssp?.lteText() ?: "—"
        tvSspNrSa.text = ssp?.nrSaText() ?: "—"
        tvSspNrNsa.text = ssp?.nrNsaText() ?: "—"
        tvSspMode.text = ssp?.nrModeText() ?: "—"
        tvSspRat.text = ssp?.ratText() ?: "—"
        tvLteLock.text = state.lteLock?.summary() ?: "读取失败"
        tvNrLock.text = state.nrLock?.summary() ?: "读取失败"
    }

    private fun rootOkUi(ok: Boolean) {
        tvDiagRoot.text = if (ok) "已获取（su / KernelSU 可用）" else "未就绪（检查 KernelSU 授权）"
        tvDiagRoot.setTextColor(ContextCompat.getColor(this, if (ok) R.color.success else R.color.danger))
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setTitle("恢复默认频段")
            .setMessage("将把 4G / 5G 频段恢复为基带硬件支持的全部频段（不限制频段），并恢复 SA + NSA 模式（同时清除旧版本可能写入基带的持久频段限制）。\n\n不会解除频点（小区）锁定。")
            .setPositiveButton("恢复") { _, _ -> doReset() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doReset() {
        val sim = Prefs.simSlot(this)
        Toast.makeText(this, "正在恢复默认频段…", Toast.LENGTH_SHORT).show()
        val appContext = applicationContext
        io.execute {
            val r = Modem.reset(appContext, sim)
            main.post {
                if (isFinishing || isDestroyed) return@post
                if (r.ok) {
                    Prefs.setLastLock(appContext, "${timeNow()} 已恢复默认频段（SIM $sim）")
                    tvLastLock.text = Prefs.lastLock(this)
                }
                Toast.makeText(
                    this,
                    if (r.ok) "已恢复默认频段" else "恢复失败：${r.error}",
                    Toast.LENGTH_LONG,
                ).show()
                refreshAll()
            }
        }
    }

    private fun timeNow(): String = java.text.SimpleDateFormat("HH:mm", Locale.US).format(java.util.Date())
}
