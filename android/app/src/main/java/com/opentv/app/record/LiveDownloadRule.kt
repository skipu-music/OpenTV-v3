package com.opentv.app.record

/** Why what the server is recording is not being brought to the phone right now. */
enum class DownloadBlock { PAUSED, WAITING_FOR_WIFI }

/**
 * Only about the download that runs WHILE the server records. A recording that has ended (Stop, the stop time, the end
 * of the programme) is always saved to the phone, on any network: nothing here applies to it.
 */
object LiveDownloadRule {
    /** null = fetch. [paused]: the viewer paused this recording's download; [wifiOnly]: the setting. */
    fun block(paused: Boolean, wifiOnly: Boolean, onWifi: () -> Boolean): DownloadBlock? = when {
        paused -> DownloadBlock.PAUSED
        wifiOnly && !onWifi() -> DownloadBlock.WAITING_FOR_WIFI
        else -> null
    }
}
