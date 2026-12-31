package com.opentv.app.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.File

class ServerBundleTest {
    /** The real files that get packed into the app. */
    private val folder: File = generateSequence(File(System.getProperty("user.dir")!!).absoluteFile) { it.parentFile }
        .map { File(it, "cloudflare") }.first { File(it, "wrangler.jsonc").isFile }

    private fun files() = File(folder, "src").listFiles()!!.filter { it.name.endsWith(".js") }.associate { it.name to it.readBytes() }

    private fun config() = File(folder, "wrangler.jsonc").readText()

    @Test fun `the server of this repository can be installed by the app`() {
        val bundle = ServerBundle.parse(config(), files())
        assertEquals("index.js", bundle.mainModule)
        assertEquals(listOf("HUB" to "Hub", "SHARD" to "Shard"), bundle.bindings.map { it.name to it.className })
        assertEquals("v1", bundle.migrations.first().tag)
        assertEquals(files().keys.sorted(), bundle.modules.map { it.name })
    }

    @Test fun `comments go and addresses stay`() {
        val text = "// top\n{ /* a\n b */ \"url\": \"https://x.y/z\", // tail\n \"q\": \"a\\\"//b\" }"
        assertEquals("\n{  \"url\": \"https://x.y/z\", \n \"q\": \"a\\\"//b\" }", ServerBundle.withoutComments(text))
    }

    @Test fun `the hash follows the files`() {
        val one = ServerBundle.parse(config(), files())
        val two = ServerBundle.parse(config(), files() + ("index.js" to "changed".toByteArray()))
        assertEquals(one.hash, ServerBundle.parse(config(), files()).hash)
        assertNotEquals(one.hash, two.hash)
    }

    @Test(expected = IllegalStateException::class) fun `a kind of migration the app cannot do is refused`() {
        ServerBundle.parse(config().replace("\"new_sqlite_classes\"", "\"deleted_classes\""), files())
    }

    @Test(expected = IllegalStateException::class) fun `missing files are refused`() {
        ServerBundle.parse(config(), emptyMap())
    }
}
