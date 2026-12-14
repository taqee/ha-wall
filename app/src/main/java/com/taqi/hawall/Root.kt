package com.taqi.hawall

import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Optional root helpers (Magisk / KernelSU `su`). Everything here fails soft:
 * without root the caller gets false and falls back or tells the user.
 * The first call makes the root manager ask for permission on the tablet.
 */
object Root {
    private const val TAG = "Root"

    /** Runs [cmd] as root. Optionally streams [stdin] into it. Returns true on exit code 0. */
    fun run(cmd: String, stdin: File? = null, timeoutS: Long = 120): Boolean = try {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        if (stdin != null) {
            p.outputStream.use { out -> stdin.inputStream().use { it.copyTo(out) } }
        } else {
            p.outputStream.close()
        }
        val out = p.inputStream.bufferedReader().readText()
        val done = p.waitFor(timeoutS, TimeUnit.SECONDS)
        val ok = done && p.exitValue() == 0
        Log.i(TAG, "su '$cmd' -> ${if (done) p.exitValue() else "timeout"} ${out.take(300)}")
        if (!done) p.destroy()
        ok
    } catch (e: Exception) {
        Log.w(TAG, "su failed: ${e.message}")
        false
    }
}
