package com.signallock.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class LogActivity : AppCompatActivity() {
    private lateinit var tvLog: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_log)
        BottomNav.bind(this, "log")

        tvLog = findViewById(R.id.tvLog)
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnRefreshLog).setOnClickListener { render() }
        findViewById<View>(R.id.btnCopy).setOnClickListener { copyLog() }
        findViewById<View>(R.id.btnRadioInfo).setOnClickListener { openRadioInfo() }
        findViewById<View>(R.id.btnClear).setOnClickListener {
            LogStore.clear()
            render()
            Toast.makeText(this, "日志已清空", Toast.LENGTH_SHORT).show()
        }
        render()
    }

    private fun openRadioInfo() {
        val candidates = listOf(
            "com.android.settings" to "com.android.settings.RadioInfo",
            "com.android.phone" to "com.android.phone.settings.RadioInfo",
        )
        for ((pkg, cls) in candidates) {
            val ok = runCatching {
                startActivity(Intent().setClassName(pkg, cls))
                true
            }.getOrDefault(false)
            if (ok) return
        }
        Toast.makeText(this, "当前系统未开放 RadioInfo 入口", Toast.LENGTH_SHORT).show()
    }

    private fun render() {
        tvLog.text = LogStore.dump()
    }

    private fun copyLog() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = LogStore.dump()
        cm.setPrimaryClip(ClipData.newPlainText("signallock-log", text))
        Toast.makeText(this, "已复制全部日志", Toast.LENGTH_SHORT).show()
    }
}
