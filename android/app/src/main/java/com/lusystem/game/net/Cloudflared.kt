package com.lusystem.game.net

import android.content.Context
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

/**
 * Runs the bundled official Cloudflare cloudflared binary (arm64) to create a
 * free quick tunnel: https://<random>.trycloudflare.com -> local port.
 *
 * The binary ships as jniLibs/arm64-v8a/libcloudflared.so and is extracted by
 * the package manager into nativeLibraryDir, where it is executable.
 */
class CloudflaredTunnel(private val context: Context) {

    @Volatile var url: String? = null
        private set
    val urlListeners = ArrayList<(String) -> Unit>()
    val log = ArrayList<String>()

    private var process: Process? = null
    @Volatile private var running = false

    private fun binary(): File? {
        val dir = context.applicationInfo.nativeLibraryDir ?: return null
        val f = File(dir, "libcloudflared.so")
        return if (f.exists() && f.canExecute()) f else null
    }

    fun available(): Boolean = binary() != null

    /** Starts a quick tunnel pointing at [targetPort]; calls listeners with the public URL. */
    fun start(targetPort: Int) {
        if (running) return
        val bin = binary() ?: run {
            log("cloudflared binary not found in nativeLibraryDir")
            return
        }
        running = true
        Thread({
            try {
                val pb = ProcessBuilder(bin.absolutePath, "tunnel", "--url", "http://127.0.0.1:$targetPort", "--no-autoupdate", "--edge-ip-version", "auto")
                pb.redirectErrorStream(true)
                val proc = pb.start()
                process = proc
                log("cloudflared started (pid ${proc.pid()})")
                val reader = BufferedReader(InputStreamReader(proc.inputStream))
                var line: String?
                while (running && reader.readLine().also { line = it } != null) {
                    val l = line ?: continue
                    log(l.take(300))
                    val m = TUNNEL_URL_REGEX.find(l)
                    if (m != null) {
                        val u = m.groupValues[1]
                        if (url != u) {
                            url = u
                            log("tunnel url: $u")
                            urlListeners.forEach { it(u) }
                        }
                    }
                }
                val code = proc.waitFor()
                log("cloudflared exited with code $code")
            } catch (e: Exception) {
                log("cloudflared error: ${e.message}")
            } finally {
                running = false
                url = null
            }
        }, "cloudflared").apply { isDaemon = true }.start()
    }

    fun stop() {
        running = false
        try { process?.destroy() } catch (_: Exception) {}
        process = null
        url = null
    }

    private fun log(s: String) {
        synchronized(log) {
            log.add(0, s)
            if (log.size > 200) log.removeAt(log.size - 1)
        }
    }

    companion object {
        private val TUNNEL_URL_REGEX = Regex("""https://[a-z0-9][a-z0-9-]*\.trycloudflare\.com""", RegexOption.IGNORE_CASE)
    }
}
