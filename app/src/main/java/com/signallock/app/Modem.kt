package com.signallock.app

import android.content.Context
import org.json.JSONObject

data class CmdResult(
    val ok: Boolean,
    val json: JSONObject?,
    val error: String?,
    val stage: String?,
    val code: Int,
    val raw: String,
)

object Modem {
    private fun extractJson(text: String): JSONObject? {
        val line = text.lineSequence().map { it.trim() }
            .lastOrNull { it.startsWith("{") && it.endsWith("}") } ?: return null
        return runCatching { JSONObject(line) }.getOrNull()
    }

    private fun hintFor(json: JSONObject): String {
        val stage = json.optString("stage")
        val code = json.optInt("code", -1)
        return when {
            stage == "qrtr" && (code == 13 || code == 1) -> "。请确认已在 KernelSU 中授予本应用 Root 权限"
            stage == "qrtr" && code == 2 -> "。基带未提供该 QMI 服务（机型或固件可能不支持）"
            stage == "qrtr" && code == 110 -> "。请确认基带已就绪并重试"
            else -> ""
        }
    }

    private fun exec(ctx: Context, vararg args: String, timeoutSec: Long = 30): CmdResult {
        val r = RootShell.run(ctx, *args, timeoutSec = timeoutSec)
        LogStore.add("QMI", "> ${args.joinToString(" ")}")
        if (r.stdout.isNotBlank()) LogStore.add("QMI", "< ${r.stdout}")
        if (r.stderr.isNotBlank()) LogStore.add("QMI", "! ${r.stderr.take(600)}")

        val json = extractJson(r.stdout)
        if (json == null) {
            val msg = when {
                r.timedOut -> "等待 Root 授权或基带响应超时（请在 KernelSU 中允许本应用获取 Root）"
                r.code == -1 -> r.stderr.ifBlank { "无法执行 su" }
                else -> "命令执行失败(code=${r.code})：${(r.stderr.ifBlank { r.stdout }).take(300)}"
            }
            return CmdResult(false, null, msg, if (r.timedOut) "timeout" else "transport", r.code, r.stdout)
        }
        val ok = json.optBoolean("ok", false)
        if (ok) return CmdResult(true, json, null, null, 0, r.stdout)

        val msg = json.optString("error").ifBlank { "基带返回错误" } + hintFor(json)
        return CmdResult(false, json, msg, json.optString("stage"), json.optInt("code", -1), r.stdout)
    }

    fun state(ctx: Context, sim: Int): CmdResult =
        exec(ctx, "state", "--sim", sim.toString(), timeoutSec = 35)

    /** 频段锁定一律仅本次生效（Change Duration = 0），重启手机后由基带自动恢复默认。 */
    fun setLteBands(ctx: Context, sim: Int, bands: List<Int>): CmdResult =
        exec(
            ctx, "set-lte", "--sim", sim.toString(),
            "--bands", bands.joinToString(","),
            "--persist", "0",
        )

    fun setNrBands(ctx: Context, sim: Int, bands: List<Int>): CmdResult =
        exec(
            ctx, "set-nr", "--sim", sim.toString(),
            "--bands", bands.joinToString(","),
            "--scope", "all",
            "--persist", "0",
        )

    /** 恢复默认始终持久写入（--persist 1），用于清除历史版本可能写入基带的持久频段限制。 */
    fun reset(ctx: Context, sim: Int): CmdResult =
        exec(ctx, "reset", "--sim", sim.toString(), "--persist", "1", timeoutSec = 35)

    fun lteLock(ctx: Context, sim: Int, earfcn: Long, pcis: List<Int>): CmdResult =
        exec(
            ctx, "lte-lock", "--sim", sim.toString(),
            "--earfcn", earfcn.toString(), "--pcis", pcis.joinToString(","),
            timeoutSec = 35,
        )

    fun lteUnlock(ctx: Context, sim: Int): CmdResult =
        exec(ctx, "lte-unlock", "--sim", sim.toString(), timeoutSec = 35)

    fun nrLock(ctx: Context, sim: Int, type: String, arfcn: Long, pci: Int?, scs: Int, band: Int?): CmdResult {
        val args = mutableListOf(
            "nr-lock", "--sim", sim.toString(), "--type", type,
            "--arfcn", arfcn.toString(), "--scs", scs.toString(),
        )
        if (pci != null) {
            args.add("--pci")
            args.add(pci.toString())
        }
        if (band != null) {
            args.add("--band")
            args.add(band.toString())
        }
        return exec(ctx, *args.toTypedArray(), timeoutSec = 35)
    }

    fun nrUnlock(ctx: Context, sim: Int): CmdResult =
        exec(ctx, "nr-unlock", "--sim", sim.toString(), timeoutSec = 35)
}
