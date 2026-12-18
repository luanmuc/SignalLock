package com.signallock.app

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 通过 KernelSU 的 su 运行原生 signallock 组件。
 *
 * Android 10+ 对应用数据目录有 W^X 限制，优先执行 nativeLibraryDir 中只读的
 * libsignallock.so；如果该路径被 SELinux 拒绝，则把副本放到 /data/local/tmp 再执行。
 */
object RootShell {
    data class ExecResult(val code: Int, val stdout: String, val stderr: String, val timedOut: Boolean)

    private const val FALLBACK_DIR = "/data/local/tmp/signallock"
    private const val FALLBACK_BIN = "$FALLBACK_DIR/signallock"

    private fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    fun run(ctx: Context, vararg args: String, timeoutSec: Long = 30): ExecResult {
        val libBin = File(ctx.applicationInfo.nativeLibraryDir, "libsignallock.so")
        if (!libBin.exists()) {
            return ExecResult(-1, "", "找不到原生组件：${libBin.absolutePath}", false)
        }
        val argLine = args.joinToString(" ") { quote(it) }
        val direct = execSu("${quote(libBin.absolutePath)} $argLine", timeoutSec)
        if (!needsFallback(direct)) return direct

        LogStore.add("RootShell", "直接执行失败(code=${direct.code})：${(direct.stderr.ifBlank { direct.stdout }).take(200)}")
        val copy = execSu("mkdir -p $FALLBACK_DIR && cp ${quote(libBin.absolutePath)} $FALLBACK_BIN && chmod 755 $FALLBACK_BIN", 15)
        if (copy.code != 0) {
            LogStore.add("RootShell", "复制到 $FALLBACK_BIN 失败(code=${copy.code})：${(copy.stderr.ifBlank { copy.stdout }).take(200)}")
            return direct
        }
        val fallback = execSu("$FALLBACK_BIN $argLine", timeoutSec)
        LogStore.add("RootShell", "使用 /data/local/tmp 副本执行，code=${fallback.code}")
        return fallback
    }

    /** 执行一条普通 shell 命令（仍通过 su）。 */
    fun execRaw(command: String, timeoutSec: Long = 10): ExecResult = execSu(command, timeoutSec)

    private fun needsFallback(r: ExecResult): Boolean {
        if (r.code == 126 || r.code == 127) return true
        val text = (r.stderr + "\n" + r.stdout).lowercase()
        return text.contains("permission denied") || text.contains("can't execute") ||
            text.contains("exec format error") || text.contains("not executable")
    }

    private fun execSu(cmd: String, timeoutSec: Long): ExecResult {
        val process = try {
            ProcessBuilder("su", "-c", cmd).start()
        } catch (e: Exception) {
            return ExecResult(-1, "", "无法执行 su：${e.message ?: e.javaClass.simpleName}", false)
        }
        val out = StringBuilder()
        val err = StringBuilder()
        val tOut = Thread {
            try {
                process.inputStream.bufferedReader().use { reader -> reader.forEachLine { out.appendLine(it) } }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }
        val tErr = Thread {
            try {
                process.errorStream.bufferedReader().use { reader -> reader.forEachLine { err.appendLine(it) } }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }

        val finished = try {
            process.waitFor(timeoutSec, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            false
        }
        if (!finished) {
            process.destroyForcibly()
            tOut.join(500)
            tErr.join(500)
            return ExecResult(-1, out.toString().trim(), err.toString().trim(), true)
        }
        tOut.join(1500)
        tErr.join(1500)
        return ExecResult(process.exitValue(), out.toString().trim(), err.toString().trim(), false)
    }
}
