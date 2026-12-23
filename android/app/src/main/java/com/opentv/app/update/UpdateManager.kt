package com.opentv.app.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * In-app updater. It reads update.json from the project's latest GitHub release and keeps the last copy
 * it got on the phone ([Prefs.updateJson]). If that release is newer than this build, [shouldShow] turns
 * true and the app shows the update screen instead of its normal UI: there is no "Later", and because the
 * saved copy is used at every launch it works without any internet too.
 *
 * It asks GitHub again
 *  - at every launch / return to the app,
 *  - the moment the phone gets internet (so "open the app offline, switch data on afterwards" does not help),
 *  - every few minutes while the app lives, and soon again after a failed attempt (see [CheckSchedule]).
 *
 * The update installs itself: as soon as a newer release is known, the APK is downloaded and handed to
 * Android's installer (see [ApkInstaller] for when Android does that without any dialog). The very first
 * time, Android asks the user once to allow installs from this app; after that, no more taps are needed.
 *
 * All of this is off when [BuildConfig.SELF_UPDATE] is false (the Google Play build, which Play updates, and the
 * preview build): nothing is fetched and no update is ever shown.
 */
class UpdateManager(
    context: Context,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext
    private val installedCode = BuildConfig.APP_VERSION_CODE

    /** Newest release we know about: the last one seen online, so a pending update still blocks offline. */
    var info by mutableStateOf<UpdateInfo?>(prefs.updateJson?.takeIf { BuildConfig.SELF_UPDATE }?.let { parseUpdateInfo(it) }); private set

    /**
     * This install has heard from GitHub at least once. A new install, or one whose data was cleared, has not:
     * it cannot know whether it is out of date, so [mustConnect] holds it back until the internet is there.
     * (An install updated from an older version already has a saved update.json, which counts.)
     */
    var verified by mutableStateOf(!BuildConfig.SELF_UPDATE || prefs.updateVerified || prefs.updateJson != null); private set

    /** True only during the first moments of a launch while we wait for the check (max ~4 s, 7 s on a first run). */
    var isChecking by mutableStateOf(BuildConfig.SELF_UPDATE); private set

    var downloading by mutableStateOf(false); private set
    var installing by mutableStateOf(false); private set     // APK handed to Android, waiting for it to finish
    var progress by mutableIntStateOf(-1); private set      // 0..100, -1 = unknown
    var error by mutableStateOf<String?>(null); private set
    var needsInstallPermission by mutableStateOf(false); private set
    private var lastAttempt = 0L
    private var lastFailed = false
    private var failures = 0
    private var fetching = false
    private var autoTriedFor = 0L
    private var loop: Job? = null
    private var wasValidated = false

    val shouldShow: Boolean get() = UpdatePolicy.shouldShow(installedCode, info)

    /** Nothing saved from GitHub yet and no internet to get it: the app waits (see [verified]). */
    val mustConnect: Boolean get() = UpdatePolicy.gate(installedCode, info, verified) == Gate.CONNECT

    /** Called by Android on its own thread whenever the phone's internet connection changes. */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scope.launch { this@UpdateManager.check(force = true) }
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            val validated = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (validated && !wasValidated) scope.launch { this@UpdateManager.check(force = true) }
            wasValidated = validated
        }

        override fun onLost(network: Network) {
            wasValidated = false
        }
    }

    init {
        if (BuildConfig.SELF_UPDATE) start()
    }

    private fun start() {
        InstallEvents.listener = ::onInstallResult
        check()
        try {
            appContext.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(networkCallback)
        } catch (e: RuntimeException) {
            // no network information on this phone: the periodic check below still works
        }
        loop = scope.launch {
            while (true) {
                // A short tick, so that a failure that happens after the wait began is still retried soon (15 s, 30 s ...).
                delay(LOOP_TICK_MS)
                if (SystemClock.elapsedRealtime() - lastAttempt >= CheckSchedule.nextDelayMs(failures)) check()
            }
        }
    }

    /** Stop listening (the ViewModel is being destroyed). */
    fun release() {
        InstallEvents.listener = null
        loop?.cancel()
        try {
            appContext.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(networkCallback)
        } catch (e: RuntimeException) {
            // was never registered
        }
    }

    /**
     * Ask GitHub for update.json now, unless that was done a moment ago ([CheckSchedule]).
     * [force] = the internet has just come back: ask even if the last attempt was only seconds ago.
     */
    fun check(force: Boolean = false) {
        if (!BuildConfig.SELF_UPDATE) return
        val now = SystemClock.elapsedRealtime()
        if (fetching || !CheckSchedule.due(now, lastAttempt, lastFailed, force)) return
        lastAttempt = now
        fetching = true
        scope.launch {
            // Never keep the user on the splash longer than a few seconds, whatever the network does.
            launch {
                delay(if (verified) SPLASH_MAX_MS else SPLASH_FIRST_RUN_MS)
                isChecking = false
            }
            val result = UpdateChecker.fetch(BuildConfig.UPDATE_URL)
            fetching = false
            var parsed: UpdateInfo? = null
            when (result) {
                is FetchResult.Body -> parsed = parseUpdateInfo(result.text)
                FetchResult.NoRelease -> Unit
                FetchResult.Failed -> Unit
            }
            if (result is FetchResult.Body && parsed != null) {
                lastFailed = false
                failures = 0
                info = parsed
                prefs.updateJson = result.text
                markVerified()
            } else if (result is FetchResult.NoRelease) {
                // GitHub answered: no release has been published yet, so nothing newer exists.
                lastFailed = false
                failures = 0
                markVerified()
            } else {
                // A failed check (offline) is NOT "done": it is tried again soon.
                lastFailed = true
                failures++
            }
            isChecking = false
            if (parsed != null) installAutomatically()
        }
    }

    private fun markVerified() {
        verified = true
        prefs.updateVerified = true
    }

    /** The app came to the foreground: continue an update that was waiting for the "allow installs" permission. */
    fun onAppForeground() {
        if (needsInstallPermission && appContext.packageManager.canRequestPackageInstalls()) {
            needsInstallPermission = false
            install()
        }
    }

    /** A newer release starts installing by itself (once for each release; after a failure the user taps "Try again"). */
    private fun installAutomatically() {
        val target = info ?: return
        if (downloading || installing || !shouldShow) return
        if (autoTriedFor == target.versionCode) return
        if (!appContext.packageManager.canRequestPackageInstalls()) return // needs the one-time permission first
        autoTriedFor = target.versionCode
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
        const val SPLASH_MAX_MS = 4_000L

        /** Nothing saved yet (new install): the user cannot do anything before the first answer, so wait longer on slow links. */
        const val SPLASH_FIRST_RUN_MS = 7_000L

        const val LOOP_TICK_MS = 5_000L
        const val INSTALL_TIMEOUT_MS = 90_000L
    }
}
