package com.opentv.app.update

/** What the published update.json says about the newest release. */
data class UpdateInfo(
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    /** Lower-case hex SHA-256 of the APK; verified after download when present. */
    val sha256: String?,
    val notes: String,
    /** true = the app is unusable until the user updates; false = the user may tap "Later". */
    val force: Boolean,
)

/** Pure decision logic (no Android types) so it can be unit-tested. */
object UpdatePolicy {
    fun isAvailable(installedCode: Long, remote: UpdateInfo?): Boolean =
        remote != null && remote.versionCode > installedCode

    /** Mandatory updates always show; optional ones only until the user taps "Later". */
    fun shouldShow(installedCode: Long, remote: UpdateInfo?, dismissed: Boolean): Boolean =
        remote != null && remote.versionCode > installedCode && (remote.force || !dismissed)
}
