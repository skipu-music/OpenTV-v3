package com.opentv.app.cloud

/** Finds a Cloudflare API token in copied or typed text. */
object TokenText {
    // Cloudflare's tokens start with "cfut_" (a person's) or "cfat_" (an account's).
    private val PREFIXED = Regex("cf(?:ut|at)_[A-Za-z0-9_-]{40,80}")
    private val OLD = Regex("[A-Za-z0-9_-]{40}")

    /** What the clipboard holds: only something that is clearly a token (never an arbitrary copied word). */
    fun fromClipboard(text: String?): String? = text?.let { PREFIXED.find(it)?.value }

    /** What the viewer typed or pasted into the box; also accepts a token of the older form (40 characters). */
    fun fromInput(text: String): String? = fromClipboard(text) ?: text.trim().takeIf { OLD.matches(it) }

    /** The "Global API Key" opens the whole account: the app does not take it. */
    fun isGlobalKey(text: String?): Boolean = text?.trim()?.startsWith("cfk_") == true

    /** Cloudflare's page for a new token, with the two permissions the app needs already chosen. */
    const val CREATE_URL = "https://dash.cloudflare.com/profile/api-tokens" +
        "?permissionGroupKeys=%5B%7B%22key%22%3A%22workers_scripts%22%2C%22type%22%3A%22edit%22%7D%2C" +
        "%7B%22key%22%3A%22account_settings%22%2C%22type%22%3A%22read%22%7D%5D&accountId=%2A&zoneId=all&name=OpenTV"
}
