package com.opentv.app.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import java.io.File
import java.io.IOException

/**
 * Installs the downloaded APK through Android's PackageInstaller (a "session").
 *
 * What Android allows, in plain words:
 *  - An app can never install silently on its own authority. The system always has the last word.
 *  - Android 12 and newer (API 31+): when an app updates ITSELF, holds the "install unknown apps"
 *    permission and declares UPDATE_PACKAGES_WITHOUT_USER_ACTION, the system installs it with NO
 *    confirmation dialog. That is what USER_ACTION_NOT_REQUIRED below asks for.
 *  - Android 11 and older, or phone makers that add their own installer screen: the system shows its
 *    normal "Do you want to update this app?" dialog. [InstallResultReceiver] opens it for the user.
 *
 * Blocking: call from Dispatchers.IO.
 */
object ApkInstaller {
    const val ACTION_RESULT = "com.opentv.app.INSTALL_RESULT"

    @Throws(IOException::class)
    fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller

        // Sessions left behind by an earlier cancelled attempt would only pile up.
        installer.mySessions.forEach { info ->
            try {
                installer.abandonSession(info.sessionId)
            } catch (e: Exception) {
                // already finished or not ours any more: nothing to clean
            }
        }

        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }

        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("opentv.apk", 0, apk.length()).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                val intent = Intent(context, InstallResultReceiver::class.java).setAction(ACTION_RESULT)
                // The system fills the result (status, confirm intent) into this PendingIntent, so it must be mutable.
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                val result = PendingIntent.getBroadcast(context, sessionId, intent, flags)
                session.commit(result.intentSender)
            }
        } catch (e: Exception) {
            try {
                installer.abandonSession(sessionId)
            } catch (ignored: Exception) {
                // nothing to abandon
            }
            throw if (e is IOException) e else IOException(e.message ?: "The installer could not be started.", e)
        }
    }
}
