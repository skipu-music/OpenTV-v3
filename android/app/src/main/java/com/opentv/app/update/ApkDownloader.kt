package com.opentv.app.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Downloads the new APK into cacheDir/updates and checks it before the system installer sees it,
 * so the user gets a clear message instead of Android's generic "App not installed".
 * All methods block: call from Dispatchers.IO. Failures are reported as [IOException] with a readable message.
 */
object ApkDownloader {

    fun download(context: Context, info: UpdateInfo, onProgress: (Int) -> Unit): File {
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        val target = File(dir, "OpenTV-${info.versionCode}.apk")
        // Drop APKs of other versions left over from earlier attempts.
        dir.listFiles()?.forEach { if (it.name != target.name) it.delete() }

        // Already downloaded (e.g. the user cancelled the installer dialog): reuse it.
        if (target.exists()) {
            try {
                verify(context, target, info, sha256 = null)
                onProgress(100)
                return target
            } catch (e: IOException) {
                target.delete()
            }
        }

        val part = File(dir, target.name + ".part")
        val digest = MessageDigest.getInstance("SHA-256")
        val conn = URL(info.apkUrl).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = true
            if (conn.responseCode != 200) throw IOException("Server answered ${conn.responseCode}. Try again later.")
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastPercent = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val p = (done * 100 / total).toInt()
                            if (p != lastPercent) {
                                lastPercent = p
                                onProgress(p)
                            }
                        }
                    }
                }
            }
        } catch (e: IOException) {
            part.delete()
            throw IOException(e.message ?: "Download failed. Check your internet connection.")
        } finally {
            conn.disconnect()
        }

        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        try {
            verify(context, part, info, sha256 = hex)
        } catch (e: IOException) {
            part.delete()
            throw e
        }
        if (!part.renameTo(target)) throw IOException("Could not save the update file.")
        return target
    }

    /** [sha256] = hash computed while downloading, or null when re-checking an existing file. */
    private fun verify(context: Context, apk: File, info: UpdateInfo, sha256: String?) {
        if (sha256 != null && !info.sha256.isNullOrBlank() && !sha256.equals(info.sha256, ignoreCase = true)) {
            throw IOException("The downloaded file is damaged (checksum mismatch). Please try again.")
        }
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val archive = pm.getPackageArchiveInfo(apk.path, 0)
            ?: throw IOException("The downloaded file is not a valid APK.")
        if (archive.packageName != context.packageName) {
            throw IOException("The downloaded file belongs to a different app.")
        }
        if (PackageInfoCompat.getLongVersionCode(archive) != info.versionCode) {
            throw IOException("The downloaded version does not match the announced one.")
        }
        if (!sameSigner(context, apk)) {
            throw IOException(
                "This update is signed with a different key than the installed app, so Android will refuse it. " +
                    "Uninstall OpenTV once, then install the new APK manually."
            )
        }
    }

    /** True when the APK is signed by the same key as the installed app (or when that cannot be determined). */
    private fun sameSigner(context: Context, apk: File): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return true // Android's installer enforces it anyway
        return try {
            val pm = context.packageManager
            val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
            val archive = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)?.signingInfo
            if (installed == null || archive == null) {
                true
            } else {
                val a = installed.apkContentsSigners.map { it.toCharsString() }.toSet()
                val b = archive.apkContentsSigners.map { it.toCharsString() }.toSet()
                a == b
            }
        } catch (e: Exception) {
            true
        }
    }

    private const val DIR = "updates"
}
