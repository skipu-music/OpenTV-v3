package com.opentv.app.update

/** What the published update.json says about the newest release. */
data class UpdateInfo(
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    /** Lower-case hex SHA-256 of the APK; verified after download when present. */
    val sha256: String?,
    val notes: String,
    /**
     * Only kept so that older update.json files still parse. Every newer release blocks the app now
     * (see [UpdatePolicy]), whatever this says: there is no "Later" any more.
     */
    val force: Boolean,
)

/** What the app shows right now: its normal screens, the update screen, or the "connect to the internet once" screen. */
enum class Gate { OPEN, UPDATE, CONNECT }

/** Pure decision logic (no Android types) so it can be unit-tested. */
object UpdatePolicy {
    fun isAvailable(installedCode: Long, remote: UpdateInfo?): Boolean =
        remote != null && remote.versionCode > installedCode

    /** A newer release than the installed one always blocks the app until it is installed. */
    fun shouldShow(installedCode: Long, remote: UpdateInfo?): Boolean = isAvailable(installedCode, remote)

    /**
     * [verified] = this install has received update.json from GitHub at least once (or GitHub answered that no
     * release exists yet). A brand-new install, or one whose data was cleared, has nothing saved, so it cannot
     * know whether it is out of date: it waits for the internet once instead of starting blindly.
     */
    fun gate(installedCode: Long, remote: UpdateInfo?, verified: Boolean): Gate = when {
        shouldShow(installedCode, remote) -> Gate.UPDATE
        !verified -> Gate.CONNECT
        else -> Gate.OPEN
    }
}
