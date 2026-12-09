package com.opentv.app.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

/** Receives the outcome of [ApkInstaller]'s install session from the system. */
class InstallResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // The system wants a confirmation (older Android, or the one-time permission case): show its dialog.
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                }
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(confirm)
                    } catch (e: Exception) {
                        InstallEvents.report(status, "Android would not open its install dialog. Open the app again and retry.")
                    }
                }
            }
            // On success the app is replaced and its process ends, so this rarely reaches the UI. Harmless if it does.
            else -> InstallEvents.report(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        }
    }
}

/** Hands the installer's result to whoever is listening (the [UpdateManager], while the app is alive). */
object InstallEvents {
    @Volatile
    var listener: ((status: Int, message: String?) -> Unit)? = null

    fun report(status: Int, message: String?) {
        listener?.invoke(status, message)
    }
}
