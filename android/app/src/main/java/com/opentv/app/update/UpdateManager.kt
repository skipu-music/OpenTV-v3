package com.opentv.app.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import com.opentv.app.BuildConfig
import com.opentv.app.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * In-app updater. On start it reads update.json from the project's latest GitHub release;
 * if that release is newer than this build, [shouldShow] turns true and the app shows the
 * update screen instead of its normal UI.
 *
 * A mandatory update installs itself: as soon as it is found, the APK is downloaded and handed to
 * Android's installer (see [ApkInstaller] for when Android does that without any dialog). An optional
 * update waits for the user to tap "Install". The very first time, Android asks the user once to allow
 * installs from this app; after that, no more taps are needed.
 */
class UpdateManager(
    context: Context,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext
    private val installedCode = BuildConfig.APP_VERSION_CODE

    /** Newest release we know about: the last one seen online, so a pending update still blocks offline. */
    var info by mutableStateOf<UpdateInfo?>(prefs.updateJson?.let { parseUpdateInfo(it) }); private set

    /** True only during the first moments of a launch while we wait for the check (max ~4 s). */
    var isChecking by mutableStateOf(true); private set

    var downloading by mutableStateOf(false); private set
    var installing by mutableStateOf(false); private set     // APK handed to Android, waiting for it to finish
    var progress by mutableIntStateOf(-1); private set      // 0..100, -1 = unknown
    var error by mutableStateOf<String?>(null); private set
    var needsInstallPermission by mutableStateOf(false); private set
    private var dismissed by mutableStateOf(false)
    private var lastCheck = 0L
    private var autoTried = false

    val shouldShow: Boolean get() = UpdatePolicy.shouldShow(installedCode, info, dismissed)

    init {
        InstallEvents.listener = ::onInstallResult
        check()
    }

    /** Stop listening for installer results (the ViewModel is being destroyed). */
    fun release() {
        InstallEvents.listener = null
    }

    /** Re-check at most every 30 minutes unless [force]. */
    fun check(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && lastCheck != 0L && now - lastCheck < STALE_MS) return
        lastCheck = now
        scope.launch {
            // Never keep the user on the splash longer than a few seconds, whatever the network does.
            launch {
                delay(SPLASH_MAX_MS)
                isChecking = false
            }
            val body = UpdateChecker.fetch(BuildConfig.UPDATE_URL)
            val parsed = body?.let { parseUpdateInfo(it) }
            if (parsed != null) {
                info = parsed
                prefs.updateJson = body
            }
            isChecking = false
            if (parsed != null) installAutomaticallyIfMandatory()
        }
    }

    /** The app came to the foreground: continue an update that was waiting for the "allow installs" permission. */
    fun onAppForeground() {
        if (needsInstallPermission && appContext.packageManager.canRequestPackageInstalls()) {
            needsInstallPermission = false
            install()
        }
    }

    /** "Later" on an optional update. Mandatory updates ignore this. */
    fun dismiss() {
        dismissed = true
    }

    /** A mandatory update starts by itself (once per launch; after a failure the user taps "Try again"). */
    private fun installAutomaticallyIfMandatory() {
        val target = info ?: return
        if (autoTried || downloading || installing) return
        if (!target.force || !shouldShow) return
        if (!appContext.packageManager.canRequestPackageInstalls()) return // needs the one-time permission first
        autoTried = true
        install()
    }

    /** Download (if needed) and install. */
    fun install() {
        val target = info ?: return
        if (downloading || installing) return
        if (!appContext.packageManager.canRequestPackageInstalls()) {
            // Android requires the user to allow installs from this app once.
            needsInstallPermission = true
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${appContext.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                appContext.startActivity(intent)
            } catch (e: ActivityNotFoundException) {
                error = "Open Settings > Apps > OpenTV > Install unknown apps and allow it, then come back to this app."
            }
            return
        }
        needsInstallPermission = false
        error = null
        scope.launch {
            downloading = true
            progress = 0
            try {
                val apk = withContext(Dispatchers.IO) {
                    ApkDownloader.download(appContext, target) { progress = it }
                }
                downloading = false
                installing = true
                try {
                    withContext(Dispatchers.IO) { ApkInstaller.install(appContext, apk) }
                    expireInstallingLater()
                } catch (e: IOException) {
                    // The session installer is not usable on this phone: use the classic installer screen instead.
                    installing = false
                    launchViewInstaller(apk)
                }
            } catch (e: Exception) {
                installing = false
                error = e.message ?: "Update failed. Please try again."
            } finally {
                downloading = false
            }
        }
    }

    /** If Android never reports back (e.g. its dialog was swiped away), let the user try again after a while. */
    private fun expireInstallingLater() {
        scope.launch {
            delay(INSTALL_TIMEOUT_MS)
            installing = false
        }
    }

    private fun onInstallResult(status: Int, message: String?) {
        installing = false
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> Unit // the app is being replaced; nothing to show
            PackageInstaller.STATUS_FAILURE_ABORTED -> error = "The update was cancelled. Tap \"Try again\" when you are ready."
            PackageInstaller.STATUS_FAILURE_STORAGE -> error = "Not enough free storage to install the update."
            else -> error = "Android could not install the update" + (message?.let { ": $it" } ?: ".")
        }
    }

    private fun launchViewInstaller(apk: File) {
        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            appContext.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            error = "This device has no app installer available."
        }
    }

    private companion object {
        const val STALE_MS = 30 * 60 * 1000L
        const val SPLASH_MAX_MS = 4_000L
        const val INSTALL_TIMEOUT_MS = 90_000L
    }
}
