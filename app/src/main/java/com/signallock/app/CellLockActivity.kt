package com.signallock.app

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

class CellLockActivity : AppCompatActivity() {
    companion object {
        private val SCS_VALUES = intArrayOf(15, 30, 60, 120, 240)
        private const val MAX_EARFCN = 262143L
        private const val MAX_NR_ARFCN = 3279165L
    }

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private lateinit var tvStatus: TextView
    private lateinit var tvLockState: TextView
    private lateinit var tabLte: TextView
    private lateinit var tabNr: TextView
    private lateinit var ltePanel: LinearLayout
    private lateinit var etLteEarfcn: EditText
    private lateinit var etLtePci: EditText
    private lateinit var btnLteLock: Button
    private lateinit var btnLteUnlock: Button
    private lateinit var nrPanel: LinearLayout
    private lateinit var rgNrMode: RadioGroup
    private lateinit var etNrArfcn: EditText
    private lateinit var rowNrPci: LinearLayout
    private lateinit var etNrPci: EditText
    private lateinit var rowNrBand: LinearLayout
    private lateinit var etNrBand: EditText
    private lateinit var spScs: Spinner
    private lateinit var btnNrLock: Button
    private lateinit var btnNrUnlock: Button

    private var sim = 1
    private var tab = "lte"
    private var busy = false
    private var prefillTried = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_cell_lock)
        BottomNav.bind(this, "cell")

        tvStatus = findViewById(R.id.tvStatus)
        tvLockState = findViewById(R.id.tvLockState)
        tabLte = findViewById(R.id.tabLte)
        tabNr = findViewById(R.id.tabNr)
        ltePanel = findViewById(R.id.ltePanel)
        etLteEarfcn = findViewById(R.id.etLteEarfcn)
        etLtePci = findViewById(R.id.etLtePci)
        btnLteLock = findViewById(R.id.btnLteLock)
        btnLteUnlock = findViewById(R.id.btnLteUnlock)
        nrPanel = findViewById(R.id.nrPanel)
        rgNrMode = findViewById(R.id.rgNrMode)
        etNrArfcn = findViewById(R.id.etNrArfcn)
        rowNrPci = findViewById(R.id.rowNrPci)
        etNrPci = findViewById(R.id.etNrPci)
        rowNrBand = findViewById(R.id.rowNrBand)
        etNrBand = findViewById(R.id.etNrBand)
        spScs = findViewById(R.id.spScs)
        btnNrLock = findViewById(R.id.btnNrLock)
        btnNrUnlock = findViewById(R.id.btnNrUnlock)

        sim = Prefs.simSlot(this)

        spScs.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            SCS_VALUES.map { "$it kHz" },
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spScs.setSelection(1) // 默认 30 kHz

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        tabLte.setOnClickListener { switchTab("lte") }
        tabNr.setOnClickListener { switchTab("nr") }
        rgNrMode.setOnCheckedChangeListener { _, id -> updateNrModeViews(id) }
        updateNrModeViews(rgNrMode.checkedRadioButtonId)
        updateTabButtons()

        btnLteLock.setOnClickListener { submitLteLock() }
        btnLteUnlock.setOnClickListener { confirmLteUnlock() }
        btnNrLock.setOnClickListener { submitNrLock() }
        btnNrUnlock.setOnClickListener { confirmNrUnlock() }
    }

    override fun onResume() {
        super.onResume()
        refreshState(prefill = !prefillTried)
    }

    private fun switchTab(t: String) {
        if (t == tab) return
        tab = t
        updateTabButtons()
    }

    private fun updateTabButtons() {
        val lteActive = tab == "lte"
        tabLte.setBackgroundResource(if (lteActive) R.drawable.bg_tab_selected else R.drawable.bg_tab_unselected)
        tabLte.setTextColor(ContextCompat.getColor(this, if (lteActive) R.color.white else R.color.text_secondary))
        tabNr.setBackgroundResource(if (!lteActive) R.drawable.bg_tab_selected else R.drawable.bg_tab_unselected)
        tabNr.setTextColor(ContextCompat.getColor(this, if (!lteActive) R.color.white else R.color.text_secondary))
        ltePanel.visibility = if (lteActive) View.VISIBLE else View.GONE
        nrPanel.visibility = if (lteActive) View.GONE else View.VISIBLE
    }

    private fun updateNrModeViews(checkedId: Int) {
        val pciMode = checkedId != R.id.rbNrArfcn
        rowNrPci.visibility = if (pciMode) View.VISIBLE else View.GONE
        rowNrBand.visibility = if (pciMode) View.VISIBLE else View.GONE
    }

    private fun showBanner(text: String, error: Boolean) {
        tvStatus.visibility = View.VISIBLE
        tvStatus.setBackgroundResource(if (error) R.drawable.bg_banner_error else R.drawable.bg_banner_info)
        tvStatus.setTextColor(ContextCompat.getColor(this, if (error) R.color.danger else R.color.primary))
        tvStatus.text = text
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private fun setBusy(value: Boolean) {
        busy = value
        btnLteLock.isEnabled = !value
        btnLteUnlock.isEnabled = !value
        btnNrLock.isEnabled = !value
        btnNrUnlock.isEnabled = !value
        val alpha = if (value) 0.5f else 1f
        btnLteLock.alpha = alpha
        btnLteUnlock.alpha = alpha
        btnNrLock.alpha = alpha
        btnNrUnlock.alpha = alpha
    }

    // ---------- 读取状态 ----------

    private fun refreshState(prefill: Boolean = false, successMessage: String? = null) {
        tvLockState.text = "读取中…"
        val appCtx = applicationContext
        val simNow = sim
        io.execute {
            val res = Modem.state(appCtx, simNow)
            val reading = if (prefill) TelephonyReader.read(appCtx, simNow) else null
            main.post {
                if (isFinishing || isDestroyed) return@post
                if (simNow != sim) return@post
                applyState(res, reading, prefill, successMessage)
            }
        }
    }

    private fun applyState(
        res: CmdResult,
        reading: TelephonyReading?,
        prefill: Boolean,
        successMessage: String?,
    ) {
        if (!res.ok) {
            showBanner("读取基带状态失败：${res.error}\n请确认已在 KernelSU 中允许“信号锁频”获取 Root。", true)
            tvLockState.text = "读取失败"
            return
        }
        val state = res.json?.let { parseModemState(it) } ?: return
        tvLockState.text = "4G LTE：${state.lteLock?.summary() ?: "读取失败"}\n5G NR：${state.nrLock?.summary() ?: "读取失败"}"

        if (prefill) {
            prefillTried = true
            prefillFromReading(reading)
        }
        if (successMessage != null) showBanner(successMessage, false) else tvStatus.visibility = View.GONE
    }

    private fun prefillFromReading(reading: TelephonyReading?) {
        if (reading == null) return
        val lte = reading.lte
        if (lte != null) {
            if (etLteEarfcn.text.isBlank()) lte.arfcn?.takeIf { it > 0 }?.let { etLteEarfcn.setText(it.toString()) }
            if (etLtePci.text.isBlank()) lte.pci?.takeIf { it >= 0 }?.let { etLtePci.setText(it.toString()) }
        }
        val nr = reading.nr
        if (nr != null) {
            if (etNrArfcn.text.isBlank()) nr.arfcn?.takeIf { it > 0 }?.let { etNrArfcn.setText(it.toString()) }
            if (etNrPci.text.isBlank()) nr.pci?.takeIf { it >= 0 }?.let { etNrPci.setText(it.toString()) }
            if (etNrBand.text.isBlank()) nr.bands.firstOrNull { it > 0 }?.let {
                etNrBand.setText(it.toString())
                val idx = scsIndexForBand(it)
                if (idx >= 0) spScs.setSelection(idx)
            }
        }
    }

    /** 按常见部署粗略选择 SCS：毫米波默认 120 kHz，Sub-6 默认 30 kHz。 */
    private fun scsIndexForBand(band: Int): Int = when (band) {
        in 257..261 -> 3 // 毫米波常用 120 kHz
        else -> 1         // Sub-6 常用 30 kHz
    }

    // ---------- LTE 频点锁定 ----------

    private fun parsePcis(raw: String): List<Int>? {
        val parts = raw.split(',', '，', ' ', '、', ';', '；', '\n')
            .map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val out = ArrayList<Int>()
        for (p in parts) {
            val v = p.toIntOrNull() ?: return null
            if (v !in 0..503) return null
            out.add(v)
        }
        return out.distinct()
    }

    private fun submitLteLock() {
        if (busy) return
        val earfcn = etLteEarfcn.text.toString().trim().toLongOrNull()
        if (earfcn == null || earfcn !in 0..MAX_EARFCN) {
            toast("请输入有效的 4G EARFCN（0 - $MAX_EARFCN）")
            return
        }
        val pcis = parsePcis(etLtePci.text.toString())
        if (pcis == null) {
            toast("请输入有效的 PCI（0 - 503，多个用逗号分隔）")
            return
        }
        if (pcis.size > 8) {
            toast("最多支持同时锁定 8 个 PCI")
            return
        }
        val pciText = pcis.joinToString("、")
        AlertDialog.Builder(this)
            .setTitle("确认锁定 LTE 频点")
            .setMessage("将把 4G LTE 锁定到：\nEARFCN $earfcn\nPCI $pciText\n\n锁定后手机只会驻留该 LTE 小区；若该小区信号弱，可能无法上网或通话。是否继续？")
            .setPositiveButton("锁定") { _, _ -> doLteLock(earfcn, pcis) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun isLteBusy(r: CmdResult): Boolean = r.code == 0x5A || r.stage == "lte-lock-busy"

    private fun setAirplane(enable: Boolean) {
        RootShell.execRaw("cmd connectivity airplane-mode ${if (enable) "enable" else "disable"}", 10)
        LogStore.add("CellLock", if (enable) "已开启飞行模式" else "已关闭飞行模式")
    }

    private fun doLteLock(earfcn: Long, pcis: List<Int>) {
        setBusy(true)
        val appCtx = applicationContext
        val simNow = sim
        io.execute {
            var r = Modem.lteLock(appCtx, simNow, earfcn, pcis)
            var usedAirplane = false
            if (!r.ok && isLteBusy(r)) {
                usedAirplane = true
                LogStore.add("CellLock", "基带提示 LTE 处于激活状态，自动开启飞行模式后重试")
                try {
                    setAirplane(true)
                    for (i in 0 until 4) {
                        Thread.sleep(1000)
                        r = Modem.lteLock(appCtx, simNow, earfcn, pcis)
                        if (r.ok || !isLteBusy(r)) break
                    }
                } finally {
                    setAirplane(false)
                    Thread.sleep(500)
                }
            }
            main.post {
                if (isFinishing || isDestroyed) return@post
                setBusy(false)
                if (r.ok) {
                    val extra = if (usedAirplane) "（已自动切换飞行模式）" else ""
                    Prefs.setLastLock(appCtx, "${clock()} 已锁定 LTE EARFCN $earfcn · PCI ${pcis.joinToString("/")}")
                    refreshState(successMessage = "已锁定 LTE 频点：EARFCN $earfcn · PCI ${pcis.joinToString("/")}$extra")
                } else {
                    var msg = "锁定 LTE 频点失败：${r.error}"
                    if (isLteBusy(r) && usedAirplane) msg += "\n已尝试自动开关飞行模式仍失败，请手动开启飞行模式后再试。"
                    showBanner(msg, true)
                }
            }
        }
    }

    private fun confirmLteUnlock() {
        if (busy) return
        AlertDialog.Builder(this)
            .setTitle("解除 LTE 频点锁定")
            .setMessage("将取消 4G LTE 的小区锁定，恢复由基带正常选择小区。")
            .setPositiveButton("解除") { _, _ -> doLteUnlock() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doLteUnlock() {
        setBusy(true)
        val appCtx = applicationContext
        val simNow = sim
        io.execute {
            val r = Modem.lteUnlock(appCtx, simNow)
            main.post {
                if (isFinishing || isDestroyed) return@post
                setBusy(false)
                if (r.ok) {
                    Prefs.setLastLock(appCtx, "${clock()} 已解除 LTE 频点锁定")
                    refreshState(successMessage = "已解除 LTE 频点锁定")
                }
                else showBanner("解除失败：${r.error}", true)
            }
        }
    }

    // ---------- NR 频点锁定 ----------

    private fun submitNrLock() {
        if (busy) return
        val arfcn = etNrArfcn.text.toString().trim().toLongOrNull()
        if (arfcn == null || arfcn !in 0..MAX_NR_ARFCN) {
            toast("请输入有效的 5G NR-ARFCN（0 - $MAX_NR_ARFCN）")
            return
        }
        val scs = SCS_VALUES[spScs.selectedItemPosition.coerceIn(0, SCS_VALUES.size - 1)]
        val pciMode = rbPciSelected()
        if (pciMode) {
            val pci = etNrPci.text.toString().trim().toIntOrNull()
            if (pci == null || pci !in 0..1007) {
                toast("请输入有效的 NR PCI（0 - 1007）")
                return
            }
            val band = etNrBand.text.toString().trim().toIntOrNull()
            if (band == null || band !in 1..512) {
                toast("请输入有效的 NR 频段号（例如 41、77、78、79）")
                return
            }
            AlertDialog.Builder(this)
                .setTitle("确认锁定 NR 频点")
                .setMessage("将把 5G NR 锁定到：\nPCI $pci\nARFCN $arfcn\n频段 n$band · ${scs} kHz\n\n锁定后手机只会驻留该 5G 小区。是否继续？")
                .setPositiveButton("锁定") { _, _ -> doNrLock("pci", arfcn, pci, scs, band) }
                .setNegativeButton("取消", null)
                .show()
        } else {
            AlertDialog.Builder(this)
                .setTitle("确认锁定 NR 频点")
                .setMessage("将把 5G NR 锁定到 ARFCN $arfcn（${scs} kHz），不限制 PCI。\n\n锁定后手机只会驻留在该频点上。是否继续？")
                .setPositiveButton("锁定") { _, _ -> doNrLock("arfcn", arfcn, null, scs, null) }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun rbPciSelected(): Boolean = rgNrMode.checkedRadioButtonId != R.id.rbNrArfcn

    private fun doNrLock(type: String, arfcn: Long, pci: Int?, scs: Int, band: Int?) {
        setBusy(true)
        val appCtx = applicationContext
        val simNow = sim
        io.execute {
            val r = Modem.nrLock(appCtx, simNow, type, arfcn, pci, scs, band)
            main.post {
                if (isFinishing || isDestroyed) return@post
                setBusy(false)
                if (r.ok) {
                    val desc = if (type == "pci") "PCI ${pci ?: "?"} · ARFCN $arfcn（n${band ?: "?"}）"
                    else "ARFCN $arfcn"
                    Prefs.setLastLock(appCtx, "${clock()} 已锁定 NR $desc")
                    refreshState(successMessage = "已锁定 NR 频点：$desc")
                } else {
                    showBanner("锁定 NR 频点失败：${r.error}", true)
                }
            }
        }
    }

    private fun confirmNrUnlock() {
        if (busy) return
        AlertDialog.Builder(this)
            .setTitle("解除 NR 频点锁定")
            .setMessage("将取消 5G NR 的小区锁定，恢复由基带正常选择小区。")
            .setPositiveButton("解除") { _, _ -> doNrUnlock() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doNrUnlock() {
        setBusy(true)
        val appCtx = applicationContext
        val simNow = sim
        io.execute {
            val r = Modem.nrUnlock(appCtx, simNow)
            main.post {
                if (isFinishing || isDestroyed) return@post
                setBusy(false)
                if (r.ok) {
                    Prefs.setLastLock(appCtx, "${clock()} 已解除 NR 频点锁定")
                    refreshState(successMessage = "已解除 NR 频点锁定")
                }
                else showBanner("解除失败：${r.error}", true)
            }
        }
    }

    private fun clock(): String = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date())
}
