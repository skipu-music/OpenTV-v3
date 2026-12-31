package com.opentv.app.cloud

import com.opentv.app.record.LoopbackExchange
import com.opentv.app.record.LoopbackWebServer
import com.opentv.app.record.MiniJson
import com.opentv.app.record.ServerException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException

private val TOKEN = "cfut_" + "t".repeat(48) // made up

/** A stand-in for api.cloudflare.com, holding what one account would hold. */
private class FakeCloudflare {
    private val web = LoopbackWebServer()
    var subdomain: String? = null
    val takenNames = HashSet<String>()
    var accounts = listOf("acc1" to "My account")
    var scriptExists = false
    var migrationTag: String? = null
    var tagInList = true
    var settings = LinkedHashMap<String, String>()
    var published = false
    var refuse: Pair<Int, Pair<Int, String>>? = null
    var migrationConflictOnce = false
    val uploads = ArrayList<Map<*, *>>()
    var lastModules = LinkedHashMap<String, String>()
    val seenAuth = HashSet<String>()

    val base: String get() = "http://127.0.0.1:${web.port}"

    fun start() {
        web.handle { serve(it) }
        web.start()
    }

    fun stop() = web.stop()

    private fun send(e: LoopbackExchange, status: Int, body: Any) {
        val bytes = MiniJson.write(body).toByteArray()
        e.sendResponseHeaders(status, bytes.size.toLong())
        e.responseBody.write(bytes)
        e.close()
    }

    private fun ok(e: LoopbackExchange, result: Any?) = send(e, 200, mapOf("success" to true, "errors" to emptyList<Any>(), "result" to result))

    private fun no(e: LoopbackExchange, status: Int, code: Int, message: String) =
        send(e, status, mapOf("success" to false, "errors" to listOf(mapOf("code" to code, "message" to message)), "result" to null))

    private fun serve(e: LoopbackExchange) {
        seenAuth.add(e.requestHeaders.getFirst("Authorization") ?: "")
        val path = e.requestURI.path
        val method = e.requestMethod
        refuse?.let { return no(e, it.first, it.second.first, it.second.second) }
        val account = "/accounts/acc1/workers"
        when {
            path == "/accounts" -> ok(e, accounts.map { mapOf("id" to it.first, "name" to it.second) })
            path == "$account/subdomain" && method == "GET" ->
                if (subdomain == null) no(e, 404, 10007, "You do not have a workers.dev subdomain.") else ok(e, mapOf("subdomain" to subdomain))
            path == "$account/subdomain" && method == "PUT" -> {
                val name = (MiniJson.parse(String(e.requestBody.readBytes())) as Map<*, *>)["subdomain"] as String
                if (takenNames.isNotEmpty()) {
                    takenNames.clear()
                    no(e, 409, 10031, "unavailable")
                } else {
                    subdomain = name
                    ok(e, mapOf("subdomain" to name))
                }
            }
            path == "$account/scripts" -> ok(
                e,
                listOf(mapOf("id" to "something-else")) +
                    if (scriptExists) listOf(mapOf("id" to "opentv-app", "migration_tag" to migrationTag.takeIf { tagInList })) else emptyList(),
            )
            path == "$account/services/opentv-app" -> ok(e, mapOf("default_environment" to mapOf("script" to mapOf("migration_tag" to migrationTag))))
            path == "$account/scripts/opentv-app/settings" -> ok(
                e,
                mapOf("bindings" to settings.map { mapOf("type" to "plain_text", "name" to it.key, "text" to it.value) }),
            )
            path == "$account/scripts/opentv-app" && method == "PUT" -> upload(e)
            path == "$account/scripts/opentv-app/subdomain" && method == "POST" -> {
                published = true
                ok(e, mapOf("enabled" to true))
            }
            else -> no(e, 404, 7003, "no route $method $path")
        }
    }

    private fun upload(e: LoopbackExchange) {
        val boundary = "--" + e.requestHeaders.getFirst("Content-Type")!!.substringAfter("boundary=")
        val text = String(e.requestBody.readBytes(), Charsets.ISO_8859_1)
        assertTrue(text.endsWith("$boundary--\r\n"))
        var metadata: Map<*, *>? = null
        val modules = LinkedHashMap<String, String>()
        for (part in text.split(boundary).drop(1).dropLast(1)) {
            val head = part.substringBefore("\r\n\r\n")
            val body = part.substringAfter("\r\n\r\n").removeSuffix("\r\n")
            val decoded = String(body.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
            val name = head.substringAfter("name=\"").substringBefore('"')
            if (name == "metadata") {
                metadata = MiniJson.parse(decoded) as Map<*, *>
            } else {
                assertTrue(head.contains("application/javascript+module"))
                assertTrue(head.contains("filename=\"$name\""))
                modules[name] = decoded
            }
        }
        val meta = metadata!!
        if (migrationConflictOnce && "migrations" in meta) {
            migrationConflictOnce = false
            return no(e, 412, 10079, "migration tag precondition failed")
        }
        uploads.add(meta)
        lastModules = modules
        scriptExists = true
        (meta["migrations"] as? Map<*, *>)?.let { migrationTag = it["new_tag"] as String }
        settings = LinkedHashMap()
        for (b in meta["bindings"] as List<*>) {
            val m = b as Map<*, *>
            if (m["type"] == "plain_text") settings[m["name"] as String] = m["text"] as String
        }
        ok(e, mapOf("id" to "opentv-app"))
    }
}

class CloudSetupTest {
    private val cloud = FakeCloudflare()
    private val bundle = ServerBundle(
        "index.js", "2026-09-01",
        listOf(DurableBinding("HUB", "Hub"), DurableBinding("SHARD", "Shard")),
        listOf(Migration("v1", listOf("Hub", "Shard"))),
        listOf(ServerModule("index.js", "// বাংলা\nexport default {}".toByteArray()), ServerModule("hub.js", "x".toByteArray())),
    )
    private var counter = 0
    private val probed = ArrayList<Pair<String, String>>()
    private var probeFailures = 0
    private var probeError: () -> Exception = { IOException("not yet") }

    @Before fun start() = cloud.start()
    @After fun stop() = cloud.stop()

    private fun setup(build: Long = 100, files: ServerBundle = bundle) = CloudSetup(
        CloudflareApi(TOKEN, cloud.base), files, build,
        probe = { url, code ->
            probed.add(url to code)
            if (probeFailures > 0) {
                probeFailures--
                throw probeError()
            }
        },
        randomText = { n -> "Ab" + (counter++).toString().padStart(n - 2, 'x') },
        pause = {},
    )

    private fun problem(block: () -> Unit): String {
        try {
            block()
        } catch (e: CloudProblem) {
            return e.message!!
        }
        fail("expected a problem")
        return ""
    }

    @Test fun `a brand new account gets an address, the files and the classes`() {
        val steps = ArrayList<CloudStep>()
        val result = setup().run(progress = { steps.add(it) })
        assertEquals(CloudStep.values().toList(), steps)
        assertTrue(result.ready)
        assertTrue(cloud.published)
        val server = result.server
        assertEquals("https://opentv-app.${cloud.subdomain}.workers.dev", server.url)
        assertTrue(cloud.subdomain!!.startsWith("opentv-ab"))
        assertEquals(32, server.code.length)
        assertEquals("acc1", server.accountId)
        assertEquals(100L, server.build)
        assertEquals(bundle.hash, server.bundleHash)
        assertEquals(listOf(server.url to server.code), probed)
        assertEquals(setOf("Bearer $TOKEN"), cloud.seenAuth)

        val meta = cloud.uploads.single()
        assertEquals("index.js", meta["main_module"])
        assertEquals("2026-09-01", meta["compatibility_date"])
        assertEquals(
            mapOf("new_tag" to "v1", "steps" to listOf(mapOf("new_sqlite_classes" to listOf("Hub", "Shard")))),
            meta["migrations"],
        )
        val bindings = (meta["bindings"] as List<*>).map { it as Map<*, *> }
        assertEquals(listOf("HUB", "SHARD", "ACCESS_CODE", "APP_BUILD"), bindings.map { it["name"] })
        assertEquals("Hub", bindings[0]["class_name"])
        assertEquals("// বাংলা\nexport default {}", cloud.lastModules["index.js"])
        assertEquals("x", cloud.lastModules["hub.js"])
    }

    @Test fun `a second phone finds the server and keeps its code and classes`() {
        val first = setup().run().server
        val second = setup().run().server
        assertEquals(first.code, second.code)
        assertEquals(first.url, second.url)
        assertFalse("migrations" in cloud.uploads.last())
    }

    @Test fun `an older app leaves newer files alone`() {
        setup(build = 200).run()
        val old = setup(build = 100).run().server
        assertEquals(1, cloud.uploads.size)
        assertEquals(200L, old.build)
    }

    @Test fun `a newer app sends the files again and only the new classes`() {
        val first = setup(build = 100).run().server
        val newer = ServerBundle(
            "index.js", "2026-09-01", bundle.bindings,
            bundle.migrations + Migration("v2", listOf("Extra")), bundle.modules,
        )
        cloud.tagInList = false // the list does not say: the app asks the way wrangler does
        val second = setup(build = 101, files = newer).run().server
        assertEquals(first.code, second.code)
        assertEquals(
            mapOf("old_tag" to "v1", "new_tag" to "v2", "steps" to listOf(mapOf("new_sqlite_classes" to listOf("Extra")))),
            cloud.uploads.last()["migrations"],
        )
    }

    @Test fun `a migration conflict is sent again without the migration`() {
        cloud.migrationConflictOnce = true
        assertTrue(setup().run().ready)
        assertFalse("migrations" in cloud.uploads.single())
    }

    @Test fun `something of the same name that this app did not make is not overwritten`() {
        cloud.subdomain = "me"
        cloud.scriptExists = true
        assertTrue(problem { setup().run() }.contains("opentv-app"))
        assertTrue(cloud.uploads.isEmpty())
    }

    @Test fun `a taken address name is tried again`() {
        cloud.takenNames.add("any")
        setup().run()
        assertTrue(cloud.subdomain!!.startsWith("opentv-"))
    }

    @Test fun `a slow new address is waited for, and reported when still silent`() {
        probeFailures = 3
        assertTrue(setup().run().ready)
        assertEquals(4, probed.size)
        probeFailures = 1000
        assertFalse(setup().run().ready)
    }

    @Test fun `a server that keeps refusing the code is an error`() {
        probeFailures = 1000
        probeError = { ServerException(401, "unauthorized", null) }
        assertTrue(problem { setup().run() }.contains("access code"))
    }

    @Test fun `refusals are told in words a viewer understands`() {
        cloud.refuse = 403 to (9109 to "Invalid access token")
        assertTrue(problem { setup().run() }.startsWith("Cloudflare did not accept the token"))
        cloud.refuse = 403 to (10034 to "You need to verify your email address to use Workers.")
        assertTrue(problem { setup().run() }.contains("email"))
        cloud.refuse = 400 to (1 to "Something odd")
        assertEquals("Cloudflare refused: Something odd", problem { setup().run() })
    }

    @Test fun `a token without an account and no internet are explained`() {
        cloud.accounts = emptyList()
        assertTrue(problem { setup().run() }.contains("cannot see your account"))
        val offline = CloudSetup(CloudflareApi(TOKEN, "http://127.0.0.1:1"), bundle, 1, { _, _ -> }, { "x".repeat(it) }, {})
        assertTrue(problem { offline.run() }.startsWith("Could not reach Cloudflare"))
    }

    @Test fun `the saved server reads back`() {
        val server = setup().run().server
        val again = CloudServer.fromJson(server.toJson())!!
        assertEquals(server.url, again.url)
        assertEquals(server.code, again.code)
        assertEquals(server.build, again.build)
        assertEquals(server.bundleHash, again.bundleHash)
        assertNull(CloudServer.fromJson(null))
        assertNull(CloudServer.fromJson("{}"))
        assertNull(CloudServer.fromJson("not json"))
    }
}
