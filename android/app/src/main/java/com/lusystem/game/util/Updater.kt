package com.lusystem.game.util

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.content.FileProvider
import com.lusystem.game.BuildConfig
import com.lusystem.game.net.Http
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Self-update from GitHub Releases (repo: mythos0/lusystem).
 *
 * Checks the latest release, compares versions, downloads the APK with progress
 * and installs — but ONLY after explicit user approval (system install prompt).
 */
object Updater {

    const val REPO = "mythos0/lusystem"
    private const val RELEASES_API = "https://api.github.com/repos/$REPO/releases/latest"

    data class Release(
        val tag: String,
        val name: String,
        val notes: String,
        val apkUrl: String,
        val sizeBytes: Long
    )

    @Volatile var onReleaseFound: ((Release) -> Unit)? = null
    @Volatile private var lastCheckMs = 0L

    /** Returns a Release when a newer version exists, else null. Thread-safe. */
    fun check(force: Boolean = false): Release? {
        val now = System.currentTimeMillis()
        if (!force && now - lastCheckMs < 6 * 3600_000L) return null
        lastCheckMs = now
        return try {
            val r = Http.request(
                RELEASES_API, "GET", null,
                mapOf(
                    "User-Agent" to "LuSystem-Android-Updater",
                    "Accept" to "application/vnd.github+json"
                ), 15000
            )
            if (r.status != 200) return null
            val o = JSONObject(r.text())
            val tag = o.optString("tag_name", "")
            if (!tag.startsWith("v")) return null
            if (!versionNewer(tag.removePrefix("v"), BuildConfig.VERSION_NAME)) return null
            var apkUrl = ""
            var size = 0L
            val assets = o.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name", "").endsWith(".apk")) {
                    apkUrl = a.getString("browser_download_url")
                    size = a.optLong("size", 0)
                    break
                }
            }
            if (apkUrl.isBlank()) null
            else Release(tag, o.optString("name", tag), o.optString("body", ""), apkUrl, size)
        } catch (_: Exception) {
            null
        }
    }

    /** Downloads the release APK into filesDir/updates with progress callback (0-100). */
    fun downloadTo(ctx: Context, rel: Release, progress: (Int) -> Unit): File? {
        return try {
            val dir = File(ctx.filesDir, "updates")
            dir.mkdirs()
            // clear old apks
            dir.listFiles()?.forEach { if (it.name.endsWith(".apk") && it.name != "lusystem-${rel.tag}.apk") it.delete() }
            val dest = File(dir, "lusystem-${rel.tag}.apk")
            val tmp = File(dir, "lusystem-${rel.tag}.apk.part")
            val conn = URL(rel.apkUrl).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 20000
                conn.readTimeout = 120000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "LuSystem-Android-Updater")
                if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
                val total = conn.contentLengthLong
                val input: InputStream = conn.inputStream
                val out: OutputStream = tmp.outputStream()
                input.use { i ->
                    out.use { o ->
                        val buf = ByteArray(32768)
                        var done = 0L
                        while (true) {
                            val n = i.read(buf)
                            if (n < 0) break
                            o.write(buf, 0, n)
                            done += n
                            if (total > 0) progress(((done * 100) / total).toInt().coerceIn(0, 100))
                        }
                    }
                }
                if (!tmp.renameTo(dest)) {
                    dest.outputStream().use { fos -> tmp.inputStream().use { it.copyTo(fos) } }
                    tmp.delete()
                }
                progress(100)
                dest
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Prompts the user, downloads with a progress dialog, then starts the system installer. */
    fun promptAndInstall(activity: Activity, rel: Release) {
        val body = buildString {
            if (rel.name.isNotBlank() && rel.name != rel.tag) append(rel.name).append("\n\n")
            append(rel.notes.take(500).replace("#", "").replace("*", ""))
        }
        AlertDialog.Builder(activity)
            .setTitle("Update available — ${rel.tag.removePrefix("v")}")
            .setMessage(body.ifBlank { "A new version of LuSystem is ready. Install it now?" })
            .setPositiveButton("Download & Install") { _, _ ->
                val dlg = AlertDialog.Builder(activity)
                    .setTitle("Downloading update…")
                    .setMessage("0%")
                    .setCancelable(false)
                    .show()
                Thread {
                    val f = downloadTo(activity, rel) { p ->
                        activity.runOnUiThread { try { dlg.setMessage("$p%") } catch (_: Exception) {} }
                    }
                    activity.runOnUiThread {
                        try { dlg.dismiss() } catch (_: Exception) {}
                        if (f == null) {
                            Toast.makeText(activity, "Download failed — try again later", Toast.LENGTH_SHORT).show()
                        } else {
                            install(activity, f)
                        }
                    }
                }.start()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Launches the Android package installer (needs REQUEST_INSTALL_PACKAGES grant). */
    fun install(activity: Activity, apk: File) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(activity, "Allow 'Install unknown apps' for LuSystem once, then tap Update again", Toast.LENGTH_LONG).show()
            try {
                activity.startActivity(
                    Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.packageName)))
            } catch (_: Exception) {}
            return
        }
        try {
            val uri = FileProvider.getUriForFile(activity, activity.packageName + ".fileprovider", apk)
            val i = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            activity.startActivity(i)
        } catch (e: Exception) {
            Toast.makeText(activity, "Could not start installer: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    /** "1.2.10" vs "1.2.9" -> is a newer than b */
    fun versionNewer(candidate: String, current: String): Boolean {
        val a = candidate.split('.').map { it.toIntOrNull() ?: 0 }
        val b = current.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrNull(i) ?: 0
            val y = b.getOrNull(i) ?: 0
            if (x != y) return x > y
        }
        return false
    }
}
