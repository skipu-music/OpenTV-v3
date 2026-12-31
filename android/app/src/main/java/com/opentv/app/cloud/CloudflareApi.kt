package com.opentv.app.cloud

import com.opentv.app.record.MiniJson
import com.opentv.app.record.jsonLong
import com.opentv.app.record.jsonString
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Cloudflare answered, but refused. [code] is Cloudflare's own error number (0 when it gave none). */
class CloudflareException(val status: Int, val code: Long, message: String) : Exception(message)

class CloudAccount(val id: String, val name: String)

/** One of the server's source files, as it is uploaded. */
class ServerModule(val name: String, val bytes: ByteArray)

/** The few calls of Cloudflare's API that are needed to put the recorder server into the viewer's own account. */
class CloudflareApi(private val token: String, private val base: String = BASE) {

    fun accounts(): List<CloudAccount> = list(call("GET", "/accounts?per_page=50")).mapNotNull {
        CloudAccount(it.jsonString("id") ?: return@mapNotNull null, it.jsonString("name") ?: "")
    }

    /** The account's workers.dev name, or null when it has none yet. */
    fun subdomain(accountId: String): String? = try {
        (call("GET", "/accounts/${enc(accountId)}/workers/subdomain") as? Map<*, *>)?.jsonString("subdomain")?.takeIf { it.isNotEmpty() }
    } catch (e: CloudflareException) {
        if (e.code == NO_SUBDOMAIN) null else throw e
    }

    /** False when somebody else has that name already. */
    fun createSubdomain(accountId: String, name: String): Boolean = try {
        call("PUT", "/accounts/${enc(accountId)}/workers/subdomain", json(linkedMapOf("subdomain" to name)))
        true
    } catch (e: CloudflareException) {
        if (e.code == SUBDOMAIN_TAKEN) false else throw e
    }

    /** The workers in the account: name to "migration tag" (null when it has none). */
    fun scripts(accountId: String): Map<String, String?> = list(call("GET", "/accounts/${enc(accountId)}/workers/scripts")).mapNotNull {
        (it.jsonString("id") ?: return@mapNotNull null) to it.jsonString("migration_tag")
    }.toMap()

    /** The migration tag as `wrangler` looks it up (the list of workers does not always carry it). */
    fun migrationTag(accountId: String, script: String): String? = try {
        val result = call("GET", "/accounts/${enc(accountId)}/workers/services/${enc(script)}") as? Map<*, *>
        val environment = result?.get("default_environment") as? Map<*, *>
        (environment?.get("script") as? Map<*, *>)?.jsonString("migration_tag")
    } catch (e: CloudflareException) {
        if (e.status == 404) null else throw e
    }

    /** The plain-text settings of a worker (secrets are never given out). */
    fun textSettings(accountId: String, script: String): Map<String, String> {
        val result = call("GET", "/accounts/${enc(accountId)}/workers/scripts/${enc(script)}/settings") as? Map<*, *>
        return list(result?.get("bindings")).filter { it.jsonString("type") == "plain_text" }.mapNotNull {
            (it.jsonString("name") ?: return@mapNotNull null) to (it.jsonString("text") ?: "")
        }.toMap()
    }

    fun upload(accountId: String, script: String, metadata: Map<String, Any?>, modules: List<ServerModule>) {
        val boundary = "----OpenTvServer" + System.nanoTime().toString(16)
        val out = ByteArrayOutputStream()
        fun part(disposition: String, type: String, bytes: ByteArray) {
            out.write("--$boundary\r\nContent-Disposition: form-data; $disposition\r\nContent-Type: $type\r\n\r\n".toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.write("\r\n".toByteArray(Charsets.UTF_8))
        }
        part("name=\"metadata\"", "application/json", MiniJson.write(metadata).toByteArray(Charsets.UTF_8))
        for (m in modules) part("name=\"${m.name}\"; filename=\"${m.name}\"", "application/javascript+module", m.bytes)
        out.write("--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        call("PUT", "/accounts/${enc(accountId)}/workers/scripts/${enc(script)}", out.toByteArray(), "multipart/form-data; boundary=$boundary")
    }

    /** Gives the worker its address on workers.dev. */
    fun publish(accountId: String, script: String) {
        call(
            "POST", "/accounts/${enc(accountId)}/workers/scripts/${enc(script)}/subdomain",
            json(linkedMapOf("enabled" to true, "previews_enabled" to false)),
        )
    }

    // ---- plumbing ------------------------------------------------------------------------------------------
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun json(value: Any) = MiniJson.write(value).toByteArray(Charsets.UTF_8)

    private fun list(value: Any?): List<Map<*, *>> = (value as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()

    /** One call; gives the "result" of Cloudflare's answer. */
    private fun call(method: String, path: String, body: ByteArray? = null, type: String = "application/json"): Any? {
        val conn = URL(base + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.instanceFollowRedirects = false // the token goes to Cloudflare's API and nowhere else
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Accept", "application/json")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", type)
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            val answer = try {
                MiniJson.parse(text) as? Map<*, *>
            } catch (e: MiniJson.ParseException) {
                null
            }
            if (status !in 200..299 || answer?.get("success") == false) {
                val first = list(answer?.get("errors")).firstOrNull()
                throw CloudflareException(status, first?.jsonLong("code") ?: 0L, first?.jsonString("message") ?: "HTTP $status")
            }
            return (answer ?: throw IOException("Cloudflare's answer was not understood"))["result"]
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val BASE = "https://api.cloudflare.com/client/v4"
        const val NO_SUBDOMAIN = 10007L
        const val SUBDOMAIN_TAKEN = 10031L
        const val MIGRATION_CONFLICT = 10079L
        private const val TIMEOUT_MS = 30_000
    }
}
