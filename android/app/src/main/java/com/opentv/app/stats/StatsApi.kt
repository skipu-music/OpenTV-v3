package com.opentv.app.stats

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** One POST to the owner's Google Apps Script web app (see deploy/apps-script/Code.gs). Blocking: call off the main thread. */
object StatsApi {
    fun post(url: String, body: JSONObject): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 25_000
            // Apps Script answers a POST with a redirect to the page that holds the reply: follow it.
            conn.instanceFollowRedirects = true
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return try {
                JSONObject(text)
            } catch (e: JSONException) {
                throw IOException("Unexpected reply (is the web app shared with \"Anyone\"?)")
            }
        } finally {
            conn.disconnect()
        }
    }
}
