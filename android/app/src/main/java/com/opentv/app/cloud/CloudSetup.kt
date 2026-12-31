package com.opentv.app.cloud

import com.opentv.app.record.MiniJson
import com.opentv.app.record.ServerException
import com.opentv.app.record.jsonLong
import com.opentv.app.record.jsonString
import java.io.IOException

/** The recorder server in the viewer's own Cloudflare account. */
class CloudServer(
    val url: String,
    val code: String,
    val accountId: String,
    val accountName: String,
    /** The app build that installed the server's files, and what those files were. */
    val build: Long,
    val bundleHash: String,
) {
    fun toJson(): String = MiniJson.write(
        linkedMapOf(
            "url" to url, "code" to code, "accountId" to accountId, "accountName" to accountName,
            "build" to build, "bundleHash" to bundleHash,
        ),
    )

    companion object {
        fun fromJson(text: String?): CloudServer? {
            val m = try {
                MiniJson.parse(text ?: return null) as? Map<*, *>
            } catch (e: MiniJson.ParseException) {
                null
            } ?: return null
            val url = m.jsonString("url")?.takeIf { it.isNotEmpty() } ?: return null
            val code = m.jsonString("code")?.takeIf { it.isNotEmpty() } ?: return null
            return CloudServer(
                url, code, m.jsonString("accountId") ?: "", m.jsonString("accountName") ?: "",
                m.jsonLong("build") ?: 0L, m.jsonString("bundleHash") ?: "",
            )
        }
    }
}

enum class CloudStep(val label: String) {
    TOKEN("Checking the token"),
    ADDRESS("Preparing your address"),
    INSTALL("Installing your server"),
    START("Waiting for it to start"),
}

/** [server] is installed; [ready] is false when it did not answer yet (a brand new address can take some minutes). */
class CloudResult(val server: CloudServer, val ready: Boolean)

/** Something that can be said to the viewer as it is. */
class CloudProblem(message: String) : Exception(message)

/**
 * Puts the recorder server into the viewer's Cloudflare account. Safe to run again: it finds what an earlier run (or
 * another phone of the same person) made and keeps its access code, so that both see the same recordings.
 */
class CloudSetup(
    private val api: CloudflareApi,
    private val bundle: ServerBundle,
    /** This app's version number: files installed by a newer app are left as they are. */
    private val build: Long,
    /** Asks the server something that needs the access code; throws while that does not work. */
    private val probe: (url: String, code: String) -> Unit,
    private val randomText: (length: Int) -> String,
    private val pause: (ms: Long) -> Unit = { Thread.sleep(it) },
    private val urlOf: (script: String, subdomain: String) -> String = { script, sub -> "https://$script.$sub.workers.dev" },
) {
    fun run(knownAccountId: String? = null, progress: (CloudStep) -> Unit = {}): CloudResult = try {
        install(knownAccountId, progress)
    } catch (e: CloudflareException) {
        throw CloudProblem(sentence(e))
    } catch (e: IOException) {
        throw CloudProblem("Could not reach Cloudflare. Check the internet and try again")
    } catch (e: IllegalStateException) {
        throw CloudProblem(e.message ?: "The server could not be installed")
    }

    private fun install(knownAccountId: String?, progress: (CloudStep) -> Unit): CloudResult {
        progress(CloudStep.TOKEN)
        val accounts = api.accounts()
        if (accounts.isEmpty()) {
            throw CloudProblem("This token cannot see your account. Make a new one with the button and change nothing on that page")
        }
        val account = accounts.firstOrNull { it.id == knownAccountId }
            ?: accounts.takeIf { it.size > 1 }?.firstOrNull { SCRIPT in api.scripts(it.id) }
            ?: accounts.first()

        progress(CloudStep.ADDRESS)
        val subdomain = api.subdomain(account.id) ?: newSubdomain(account.id)

        progress(CloudStep.INSTALL)
        val scripts = api.scripts(account.id)
        val exists = SCRIPT in scripts
        val settings = if (exists) api.textSettings(account.id, SCRIPT) else emptyMap()
        val installedBuild = settings[BUILD_NAME]?.toLongOrNull()
        if (exists && installedBuild == null) {
            throw CloudProblem("Your account already has something called \"$SCRIPT\". Rename or delete it in Cloudflare, then try again")
        }
        val code = settings[CODE_NAME]?.takeIf { it.length >= 16 } ?: randomText(32)
        val installedTag = if (exists) scripts[SCRIPT] ?: api.migrationTag(account.id, SCRIPT) else null
        val known = installedTag == null || bundle.migrations.any { it.tag == installedTag }
        // A newer app (on another phone) may have installed newer files: leave those alone.
        val keep = exists && (installedBuild!! > build || !known) && settings[CODE_NAME] == code
        if (!keep) upload(account.id, metadata(code, installedTag))
        api.publish(account.id, SCRIPT)

        progress(CloudStep.START)
        val url = urlOf(SCRIPT, subdomain)
        val server = CloudServer(
            url, code, account.id, account.name,
            if (keep) installedBuild!! else build, if (keep) "" else bundle.hash,
        )
        return CloudResult(server, waitFor(url, code))
    }

    private fun upload(accountId: String, metadata: Map<String, Any?>) {
        try {
            api.upload(accountId, SCRIPT, metadata, bundle.modules)
        } catch (e: CloudflareException) {
            // Cloudflare says the storage classes are further on than we thought: they exist, so only send the files.
            if (e.code != CloudflareApi.MIGRATION_CONFLICT || "migrations" !in metadata) throw e
            api.upload(accountId, SCRIPT, metadata - "migrations", bundle.modules)
        }
    }

    private fun newSubdomain(accountId: String): String {
        repeat(5) {
            val name = "opentv-" + randomText(8).lowercase().filter { it.isLetterOrDigit() }.padEnd(6, '0')
            if (api.createSubdomain(accountId, name)) return name
        }
        throw CloudProblem("Could not get an address for your server. Try again")
    }

    internal fun metadata(code: String, installedTag: String?): Map<String, Any?> {
        val bindings = bundle.bindings.map {
            linkedMapOf("type" to "durable_object_namespace", "name" to it.name, "class_name" to it.className)
        } + listOf(
            // Plain text on purpose: only the account's owner can read it, and their other phone needs it.
            linkedMapOf("type" to "plain_text", "name" to CODE_NAME, "text" to code),
            linkedMapOf("type" to "plain_text", "name" to BUILD_NAME, "text" to build.toString()),
        )
        val fields = linkedMapOf<String, Any?>(
            "main_module" to bundle.mainModule,
            "compatibility_date" to bundle.compatibilityDate,
            "bindings" to bindings,
        )
        // The storage classes are created once; later only the ones added since.
        val done = bundle.migrations.indexOfFirst { it.tag == installedTag }
        // A tag this app does not know was made by a newer one: its classes are there already.
        val steps = if (installedTag != null && done < 0) emptyList() else bundle.migrations.drop(done + 1)
        if (steps.isNotEmpty()) {
            val migrations = linkedMapOf<String, Any?>()
            if (installedTag != null) migrations["old_tag"] = installedTag
            migrations["new_tag"] = steps.last().tag
            migrations["steps"] = steps.map { linkedMapOf("new_sqlite_classes" to it.newSqliteClasses) }
            fields["migrations"] = migrations
        }
        return fields
    }

    private fun waitFor(url: String, code: String): Boolean {
        var last: Exception? = null
        repeat(TRIES) { attempt ->
            try {
                probe(url, code)
                return true
            } catch (e: ServerException) {
                last = e
            } catch (e: IOException) {
                last = e
            }
            if (attempt < TRIES - 1) pause(TRY_EVERY_MS)
        }
        val refused = last as? ServerException
        if (refused != null && (refused.status == 401 || refused.error == "not_configured")) {
            throw CloudProblem("Your server did not accept its own access code. Try again")
        }
        return false
    }

    private fun sentence(e: CloudflareException): String {
        val text = e.message.orEmpty()
        return when {
            e.code == 10034L || (text.contains("verify", true) && text.contains("email", true)) ->
                "Cloudflare wants your email confirmed first. Open the email from Cloudflare, tap the link, then try again"
            e.status == 401 || e.status == 403 || e.code == 10000L ->
                "Cloudflare did not accept the token. Make a new one with the button and copy all of it"
            e.status >= 500 -> "Cloudflare has a problem right now. Try again in a little while"
            else -> "Cloudflare refused: $text"
        }
    }

    companion object {
        /** Not "opentv-recorder": a server installed by hand in the same account must not be overwritten. */
        const val SCRIPT = "opentv-app"
        const val CODE_NAME = "ACCESS_CODE"
        const val BUILD_NAME = "APP_BUILD"
        private const val TRIES = 30
        private const val TRY_EVERY_MS = 4000L
    }
}
