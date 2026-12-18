package com.signallock.app

import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class SpeedResult(
    val downMbps: Double,
    val latencyMs: Double,
    val bytes: Long,
    val ok: Boolean,
    val err: String? = null,
) {
    fun summary(): String = if (ok) {
        String.format(Locale.US, "下行 %.1f Mbps · 延迟 %.0f ms", downMbps, latencyMs)
    } else {
        "测速失败：${err ?: "网络不可用"}"
    }
}

/** 轻量实测吞吐：标准 HTTP 分块读取计算稳态下载速率，端点失败自动回退。 */
object SpeedTest {
    private val downEndpoints = listOf(
        "https://speed.cloudflare.com/__down?bytes=40000000",
        "https://cachefly.cachefly.net/100mb.test",
        "https://proof.ovh.net/files/100Mb.dat",
    )
    private val pingEndpoints = listOf(
        "https://speed.cloudflare.com/__down?bytes=0",
        "https://www.cloudflare.com/cdn-cgi/trace",
    )

    fun run(progress: (String) -> Unit = {}): SpeedResult {
        progress("测量延迟…")
        val latency = measureLatency()
        progress("测量下行速率…")
        var lastErr = "未知错误"
        for (url in downEndpoints) {
            val r = tryDownload(url)
            if (r != null) return SpeedResult(r.first, latency, r.second, true)
            lastErr = r?.toString() ?: "连接失败"
            // tryDownload 返回 null 时继续换下一个端点
            if (isInterrupted()) break
        }
        return SpeedResult(0.0, latency, 0, false, lastErr)
    }

    private fun isInterrupted(): Boolean = Thread.currentThread().isInterrupted

    private fun measureLatency(): Double {
        val samples = ArrayList<Double>()
        for (url in pingEndpoints) {
            repeat(3) {
                val ms = runCatching { timeToFirstByte(url) }.getOrNull() ?: return@repeat
                if (ms > 0) samples.add(ms)
            }
            if (samples.size >= 3) break
        }
        return if (samples.isEmpty()) 0.0 else samples.average()
    }

    private fun timeToFirstByte(url: String): Double {
        val start = System.nanoTime()
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 4000
            readTimeout = 5000
            requestMethod = "GET"
            instanceFollowRedirects = true
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            conn.connect()
            val code = conn.responseCode
            if (code !in 200..399) throw IllegalStateException("HTTP $code")
            conn.inputStream.use { it.read() }
            return (System.nanoTime() - start) / 1_000_000.0
        } finally {
            conn.disconnect()
        }
    }

    /** 成功返回 (Mbps, 字节数)，失败返回 null。 */
    private fun tryDownload(url: String): Pair<Double, Long>? {
        return runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 8000
                requestMethod = "GET"
                instanceFollowRedirects = true
                setRequestProperty("Cache-Control", "no-cache")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) return null
                val buf = ByteArray(64 * 1024)
                var total = 0L
                val start = System.nanoTime()
                val deadline = start + 10_000_000_000L
                conn.inputStream.use { input ->
                    while (true) {
                        if (isInterrupted()) return null
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (System.nanoTime() >= deadline) break
                    }
                }
                val elapsed = (System.nanoTime() - start) / 1e9
                if (total < 200_000 || elapsed <= 0.0) return null
                val mbps = total * 8.0 / elapsed / 1_000_000.0
                return mbps to total
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }
}
