package com.opentv.app.cloud

import com.opentv.app.record.MiniJson
import com.opentv.app.record.jsonString
import java.security.MessageDigest

class DurableBinding(val name: String, val className: String)

class Migration(val tag: String, val newSqliteClasses: List<String>)

/**
 * The recorder server as it is packed into the app: the files of cloudflare/src and what cloudflare/wrangler.jsonc
 * says about them, so that the app installs exactly what `wrangler deploy` would.
 */
class ServerBundle(
    val mainModule: String,
    val compatibilityDate: String,
    val bindings: List<DurableBinding>,
    val migrations: List<Migration>,
    val modules: List<ServerModule>,
) {
    /** Changes when anything about the server changes. */
    val hash: String by lazy {
        val digest = MessageDigest.getInstance("SHA-256")
        fun add(s: String) = digest.update((s + "\u0000").toByteArray(Charsets.UTF_8))
        add(mainModule)
        add(compatibilityDate)
        bindings.forEach { add(it.name); add(it.className) }
        migrations.forEach { add(it.tag); it.newSqliteClasses.forEach(::add) }
        modules.forEach { add(it.name); digest.update(it.bytes) }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        fun parse(config: String, files: Map<String, ByteArray>): ServerBundle {
            val root = MiniJson.parse(withoutComments(config)) as? Map<*, *> ?: broken()
            val main = (root.jsonString("main") ?: broken()).substringAfterLast('/')
            val bindings = maps((root["durable_objects"] as? Map<*, *>)?.get("bindings")).map {
                DurableBinding(it.jsonString("name") ?: broken(), it.jsonString("class_name") ?: broken())
            }
            val migrations = maps(root["migrations"]).map { m ->
                // only what the app knows how to carry out; anything else must be added here first
                if (m.keys.any { it != "tag" && it != "new_sqlite_classes" }) broken()
                Migration(m.jsonString("tag") ?: broken(), (m["new_sqlite_classes"] as? List<*>).orEmpty().map { it.toString() })
            }
            if (main !in files || bindings.isEmpty() || migrations.isEmpty()) broken()
            return ServerBundle(
                main, root.jsonString("compatibility_date") ?: broken(), bindings, migrations,
                files.entries.sortedBy { it.key }.map { ServerModule(it.key, it.value) },
            )
        }

        /** wrangler.jsonc is JSON with comments: takes the comments out (but leaves "//" inside a text alone). */
        fun withoutComments(text: String): String {
            val out = StringBuilder(text.length)
            var i = 0
            var quoted = false
            while (i < text.length) {
                val c = text[i]
                if (quoted) {
                    out.append(c)
                    if (c == '\\' && i + 1 < text.length) {
                        out.append(text[i + 1])
                        i++
                    } else if (c == '"') {
                        quoted = false
                    }
                    i++
                } else if (c == '/' && text.getOrNull(i + 1) == '/') {
                    while (i < text.length && text[i] != '\n') i++
                } else if (c == '/' && text.getOrNull(i + 1) == '*') {
                    val end = text.indexOf("*/", i + 2)
                    i = if (end < 0) text.length else end + 2
                } else {
                    if (c == '"') quoted = true
                    out.append(c)
                    i++
                }
            }
            return out.toString()
        }

        private fun maps(value: Any?): List<Map<*, *>> = (value as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()

        private fun broken(): Nothing = throw IllegalStateException("The server files in this app are not complete")
    }
}
