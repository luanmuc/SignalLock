package com.signallock.app

import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class BandLockActivity : AppCompatActivity() {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private lateinit var tvStatus: TextView
    private lateinit var btnSim1: TextView
    private lateinit var btnSim2: TextView
    private lateinit var tvCurrentBands: TextView
    private lateinit var tabLte: TextView
    private lateinit var tabNr: TextView
    private lateinit var tvSelectHint: TextView
    private lateinit var bandGrid: GridLayout
    private lateinit var btnApply: Button
    private lateinit var btnReset: Button

    private var sim = 1
    private var tab = "lte"

    private var hwLte: List<Int> = BandInfo.FALLBACK_LTE
    private var hwNr: List<Int> = BandInfo.FALLBACK_NR
    private var curLte: List<Int>? = null
    private var curNr: List<Int>? = null
    private val selected = HashMap<String, MutableSet<Int>>()
    private var loadedOnce = false
    private var busy = false

    private var pendingRecTab: String? = null
    private var pendingRecLte: List<Int> = emptyList()
    private var pendingRecNr: List<Int> = emptyList()
    private var pendingRecNote: String? = null
    private var recApplied = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_band_lock)
        BottomNav.bind(this, "band")

        tvStatus = findViewById(R.id.tvStatus)
        btnSim1 = findViewById(R.id.btnSim1)
        btnSim2 = findViewById(R.id.btnSim2)
        tvCurrentBands = findViewById(R.id.tvCurrentBands)
        tabLte = findViewById(R.id.tabLte)
        tabNr = findViewById(R.id.tabNr)
        tvSelectHint = findViewById(R.id.tvSelectHint)
        bandGrid = findViewById(R.id.bandGrid)
        btnApply = findViewById(R.id.btnApply)
        btnReset = findViewById(R.id.btnReset)

        sim = Prefs.simSlot(this)
        pendingRecTab = intent.getStringExtra("rec_tab")
        pendingRecLte = parseBandsExtra(intent.getStringExtra("rec_lte"))
        pendingRecNr = parseBandsExtra(intent.getStringExtra("rec_nr"))
        pendingRecNote = intent.getStringExtra("rec_note")

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnRecommendBands).setOnClickListener { recommendForCurrentTab() }
        btnSim1.setOnClickListener { switchSim(1) }
        btnSim2.setOnClickListener { switchSim(2) }
        tabLte.setOnClickListener { switchTab("lte") }
        tabNr.setOnClickListener { switchTab("nr") }

        findViewById<View>(R.id.btnSelectAll).setOnClickListener {
            selected[tab] = allBands(tab).toMutableSet()
            renderGrid()
        }
        findViewById<View>(R.id.btnSelectNone).setOnClickListener {
            selected[tab] = mutableSetOf()
            renderGrid()
        }
        findViewById<View>(R.id.btnSelectCurrent).setOnClickListener {
            val cur = if (tab == "lte") curLte else curNr
            if (cur == null) {
                Toast.makeText(this, "未读取到当前频段值", Toast.LENGTH_SHORT).show()
            } else {
                selected[tab] = cur.toMutableSet()
                renderGrid()
            }
        }
        btnApply.setOnClickListener { confirmApply() }
        btnReset.setOnClickListener { confirmReset() }

        updateSimButtons()
        updateTabButtons()
        refreshState()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun parseBandsExtra(raw: String?): List<Int> =
        raw?.split(",")?.mapNotNull { it.trim().toIntOrNull() }?.filter { it > 0 } ?: emptyList()

    private fun nowTime(): String = SimpleDateFormat("HH:mm", Locale.US).format(Date())

    private fun allBands(t: String): List<Int> = if (t == "lte") hwLte else hwNr

    private fun switchSim(s: Int) {
        if (s == sim || busy) return
        sim = s
        Prefs.setSimSlot(this, s)
        loadedOnce = false
        updateSimButtons()
        refreshState()
    }

    private fun switchTab(t: String) {
        if (t == tab) return
        tab = t
        updateTabButtons()
        renderGrid()
    }

    private fun updateSimButtons() {
        styleSegment(btnSim1, sim == 1)
        styleSegment(btnSim2, sim == 2)
    }

    private fun styleSegment(view: TextView, active: Boolean) {
        view.setBackgroundResource(if (active) R.drawable.bg_tab_selected else R.drawable.bg_tab_unselected)
        view.setTextColor(ContextCompat.getColor(this, if (active) R.color.white else R.color.text_secondary))
    }

    private fun updateTabButtons() {
        styleSegment(tabLte, tab == "lte")
        styleSegment(tabNr, tab == "nr")
        tvSelectHint.text = if (tab == "lte") {
            "勾选后点击“应用频段锁定”，基带将只在所选 4G LTE 频段上搜网，未勾选的频段会被屏蔽；仅本次生效，重启手机后自动恢复默认。"
        } else {
            "勾选后点击“应用频段锁定”，基带将只在所选 5G NR 频段上搜网（SA 与 NSA 同时生效）；仅本次生效，重启手机后自动恢复默认。"
        }
    }

    private fun showBanner(text: String, error: Boolean) {
        tvStatus.visibility = View.VISIBLE
        tvStatus.setBackgroundResource(if (error) R.drawable.bg_banner_error else R.drawable.bg_banner_info)
        tvStatus.setTextColor(ContextCompat.getColor(this, if (error) R.color.danger else R.color.primary))
        tvStatus.text = text
    }

    private fun renderGrid() {
        bandGrid.removeAllViews()
        val sel = selected.getOrPut(tab) { mutableSetOf() }
        val bands = allBands(tab)
        for (b in bands) {
            val chip = LinearLayout(this)
            chip.orientation = LinearLayout.VERTICAL
            chip.gravity = Gravity.CENTER
            chip.isClickable = true
            chip.isFocusable = true
            chip.setBackgroundResource(R.drawable.bg_band_chip)
            chip.setPadding(dp(4), dp(9), dp(4), dp(8))

            val title = TextView(this)
            title.text = if (tab == "lte") "B$b" else "n$b"
            title.textSize = 15f
            title.setTypeface(null, Typeface.BOLD)
            title.gravity = Gravity.CENTER
            chip.addView(title)

            val sub = TextView(this)
            sub.text = if (tab == "lte") BandInfo.lteFreqShort(b) else BandInfo.nrFreqShort(b)
            sub.textSize = 10f
            sub.gravity = Gravity.CENTER
            sub.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2) }
            chip.addView(sub)

            val paint = { selectedNow: Boolean ->
                chip.isSelected = selectedNow
                val white = ContextCompat.getColor(this, R.color.white)
                val normal = ContextCompat.getColor(this, R.color.text_primary)
                val normalSub = ContextCompat.getColor(this, R.color.text_secondary)
                title.setTextColor(if (selectedNow) white else normal)
                sub.setTextColor(if (selectedNow) white else normalSub)
                sub.alpha = if (selectedNow) 0.85f else 1f
            }
            paint(sel.contains(b))
            chip.setOnClickListener {
                val set = selected.getOrPut(tab) { mutableSetOf() }
                if (set.contains(b)) set.remove(b) else set.add(b)
                paint(set.contains(b))
            }
            val lp = GridLayout.LayoutParams()
            lp.width = 0
            lp.height = GridLayout.LayoutParams.WRAP_CONTENT
            lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
            lp.setMargins(dp(3), dp(3), dp(3), dp(3))
            bandGrid.addView(chip, lp)
        }
    }

    private fun refreshState(successMessage: String? = null) {
        tvCurrentBands.text = "读取中…"
        val appCtx = applicationContext
        val simNow = sim
        io.execute {
            val res = Modem.state(appCtx, simNow)
            main.post {
                if (isFinishing || isDestroyed) return@post
                if (simNow != sim) return@post
                applyState(res, successMessage)
            }
        }
    }

    private fun applyState(res: CmdResult, successMessage: String?) {
        if (!res.ok) {
            showBanner("读取基带状态失败：${res.error}\n请确认已在 KernelSU 中允许“信号锁频”获取 Root。", true)
            tvCurrentBands.text = "读取失败"
            if (!loadedOnce) {
                loadedOnce = true
                selected["lte"] = hwLte.toMutableSet()
                selected["nr"] = hwNr.toMutableSet()
                renderGrid()
                applyPendingRecommendationFromIntent()
            }
            return
        }
        val state = res.json?.let { parseModemState(it) } ?: return
        hwLte = state.hw?.lte?.takeIf { it.isNotEmpty() } ?: BandInfo.FALLBACK_LTE
        hwNr = state.hw?.nr?.takeIf { it.isNotEmpty() } ?: BandInfo.FALLBACK_NR
        curLte = state.ssp?.lte
        curNr = state.ssp?.nrSa ?: state.ssp?.nr

        val lteText = curLte?.joinToString("、") { "B$it" }?.ifEmpty { "无" } ?: "—"
        val saText = state.ssp?.nrSaText() ?: "—"
        val nsaText = state.ssp?.nrNsaText() ?: "—"
        tvCurrentBands.text = "4G LTE：$lteText\n5G NR SA：$saText\n5G NR NSA：$nsaText"

        loadedOnce = true
        selected["lte"] = (curLte ?: hwLte).toMutableSet()
        selected["nr"] = (curNr ?: hwNr).toMutableSet()
        renderGrid()

        if (successMessage != null) showBanner(successMessage, false) else tvStatus.visibility = View.GONE
        applyPendingRecommendationFromIntent()
    }

    /** 应用首页“按推荐去锁定频段”传入的推荐勾选（只应用一次）。 */
    private fun applyPendingRecommendationFromIntent() {
        if (recApplied || pendingRecTab == null) return
        recApplied = true
        val ltePick = pendingRecLte.filter { it in hwLte }
        val nrPick = pendingRecNr.filter { it in hwNr }
        if (ltePick.isNotEmpty()) selected["lte"] = ltePick.toMutableSet()
        if (nrPick.isNotEmpty()) selected["nr"] = nrPick.toMutableSet()
        pendingRecTab?.let { t -> if (t == "lte" || t == "nr") tab = t }
        updateTabButtons()
        renderGrid()
        showBanner(pendingRecNote ?: "已按首页推荐勾选频段，可调整后点击“应用频段锁定”。", false)
    }

    /** 按当前页签制式，用「运营商部署 + 本机实测 + 策略」推荐并勾选频段组合。 */
    private fun recommendForCurrentTab() {
        if (busy) return
        val t = tab
        val appCtx = applicationContext
        val simNow = sim
        Toast.makeText(this, "正在读取实测信号并计算推荐…", Toast.LENGTH_SHORT).show()
        io.execute {
            val reading = TelephonyReader.read(appCtx, simNow)
            val tables = BandTables.get(appCtx)
            val carrier = CarrierResolver.resolve(appCtx, tables, simNow, Prefs.manualCarrierId(appCtx)).carrier
            val pref = Prefs.strategyKey(appCtx)
            val measured = Prefs.loadMeasured(appCtx)
            val strategy = if (pref == "auto") {
                BandAdvisor.autoStrategy(tables, carrier, reading.cells, measured)
            } else {
                LockStrategy.of(pref)
            }
            val plan = BandAdvisor.plan(tables, carrier, reading.cells, strategy, measured)
            main.post {
                if (isFinishing || isDestroyed) return@post
                if (simNow != sim) return@post
                val kind = if (t == "lte") "LTE" else "NR"
                val label = if (t == "lte") "4G LTE" else "5G NR"
                val wanted = if (t == "lte") plan.lteBands else plan.nrBands
                val hw = allBands(t)
                val picked = wanted.filter { it in hw }
                if (picked.isEmpty()) {
                    val stats = CellAnalyzer.bandStats(reading.cells).filter { it.kind == kind }
                    val local = stats.map { it.band }.filter { it in hw }
                    if (local.isEmpty()) {
                        showBanner(
                            "未扫描到 $label 小区，且推荐方案中没有可用的 $label 频段。\n请确认已授予位置权限并开启系统定位；若另一页签有小区，可切换过去再点“推荐”。",
                            true,
                        )
                        return@post
                    }
                    selected[t] = local.toMutableSet()
                    renderGrid()
                    val localNames = local.joinToString(" / ") { if (t == "lte") "B$it" else "n$it" }
                    showBanner(
                        "「${strategy.label}」方案未命中本机 $label 小区，已改选实测信号最佳的 $label 频段：$localNames。\n可调整后点击“应用频段锁定”。",
                        false,
                    )
                    return@post
                }
                selected[t] = picked.toMutableSet()
                renderGrid()
                val names = picked.joinToString(" / ") { if (t == "lte") "B$it" else "n$it" }
                showBanner(
                    "策略「${strategy.label}」· ${plan.reason}\n已勾选 $label：$names\n完整建议组合：${plan.targetLine()}\n可调整后点击“应用频段锁定”（仅本次生效）。",
                    false,
                )
            }
        }
    }

    private fun setBusy(value: Boolean) {
        busy = value
        btnApply.isEnabled = !value
        btnReset.isEnabled = !value
        btnApply.alpha = if (value) 0.5f else 1f
        btnReset.alpha = if (value) 0.5f else 1f
    }

    private fun confirmApply() {
        if (busy) return
        val list = selected[tab].orEmpty().sorted()
        if (list.isEmpty()) {
            Toast.makeText(this, "请至少勾选一个频段", Toast.LENGTH_SHORT).show()
            return
        }
        val label = if (tab == "lte") "4G LTE" else "5G NR"
        val names = list.joinToString("、") { if (tab == "lte") "B$it" else "n$it" }
        val extra = if (tab == "nr") "\n\nSA 与 NSA 的 5G 频段白名单会同时更新。" else ""
        AlertDialog.Builder(this)
            .setTitle("确认应用频段锁定")
            .setMessage("将只允许 $label 使用以下频段：\n$names$extra\n\n未勾选的频段会被基带屏蔽，若当前所在区域没有这些频段，手机可能无服务。本锁定仅本次生效，重启手机后自动恢复默认。是否继续？")
            .setPositiveButton("应用") { _, _ -> doApply(list) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doApply(bands: List<Int>) {
        setBusy(true)
        val isLte = tab == "lte"
        val simNow = sim
        val appCtx = applicationContext
        val names = bands.joinToString("、") { if (isLte) "B$it" else "n$it" }
        io.execute {
            val r = if (isLte) Modem.setLteBands(appCtx, simNow, bands)
            else Modem.setNrBands(appCtx, simNow, bands)
            main.post {
                if (isFinishing || isDestroyed) return@post
                setBusy(false)
                if (r.ok) {
                    var msg = "已锁定 ${if (isLte) "4G LTE" else "5G NR"} 频段：$names（仅本次生效，重启手机后恢复）"
                    if (!isLte) {
                        val acc = r.json?.optJSONObject("accepted")
                        if (acc != null) {
                            val rejected = ArrayList<String>()
                            if (!acc.optBoolean("combined", true)) rejected.add("合并频段")
                            if (!acc.optBoolean("sa", true)) rejected.add("SA")
                            if (!acc.optBoolean("nsa", true)) rejected.add("NSA")
                            if (rejected.isNotEmpty()) {
                                msg += "\n注意：基带未接受 ${rejected.joinToString("、")} 的写入，该部分可能未生效（其余已生效）。"
                            }
                        }
                    }
                    Prefs.setLastLock(
                        appCtx,
                        "${nowTime()} 已锁定 ${if (isLte) "LTE" else "NR"} $names",
                    )
                    refreshState(msg)
                } else {
                    showBanner("应用失败（SIM $simNow）：${r.error}", true)
                }
            }
        }
    }

    private fun confirmReset() {
        if (busy) return
        AlertDialog.Builder(this)
            .setTitle("恢复默认频段")
            .setMessage("将把 SIM $sim 的 4G / 5G 频段恢复为基带硬件支持的全部频段（不限制频段），并恢复 SA + NSA 模式（同时清除旧版本可能写入基带的持久频段限制）。\n\n不会解除频点（小区）锁定。")
            .setPositiveButton("恢复") { _, _ -> doReset() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doReset() {
        setBusy(true)
        val simNow = sim
        val appCtx = applicationContext
        // 恢复默认始终以持久方式写入（persist=1），也能清掉旧版本“重启后保留”留下的持久化限制。
        io.execute {
            val r = Modem.reset(appCtx, simNow)
            main.post {
                if (isFinishing || isDestroyed) return@post
                setBusy(false)
                if (r.ok) {
                    Prefs.setLastLock(appCtx, "${nowTime()} 已恢复默认频段（SIM $simNow）")
                    refreshState("已恢复默认频段（SIM $simNow）")
                } else {
                    showBanner("恢复失败（SIM $simNow）：${r.error}", true)
                }
            }
        }
    }
}