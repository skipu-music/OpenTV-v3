package com.opentv.app.record

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.Collections
import kotlin.concurrent.thread

/**
 * A very small web server on the loopback address, for the tests. Android unit tests are compiled against the Android
 * class library, which has no com.sun.net.httpserver, so the tests bring their own. One request per connection.
 */
class LoopbackWebServer {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val open = Collections.synchronizedList(ArrayList<Pair<Socket, Thread>>())
    private var handler: (LoopbackExchange) -> Unit = {}

    val port: Int get() = socket.localPort

    fun handle(block: (LoopbackExchange) -> Unit) {
        handler = block
    }

    fun start() {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (e: IOException) {
                    break
                }
                val worker = thread(isDaemon = true, start = false) { serve(client) }
                open.add(client to worker)
                worker.start()
            }
        }
    }

    fun stop() {
        socket.close()
        synchronized(open) {
            for ((client, worker) in open) {
                try {
                    client.close()
                } catch (e: IOException) {
                    // already closed
                }
                worker.interrupt()
            }
        }
    }

    private fun serve(client: Socket) {
        try {
            val input = client.getInputStream().buffered()
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            val headers = LoopbackHeaders()
            while (true) {
                val line = readLine(input) ?: return
                if (line.isEmpty()) break
                headers.add(line.substringBefore(':').trim(), line.substringAfter(':').trim())
            }
            val length = headers.getFirst("Content-Length")?.toInt() ?: 0
            val body = ByteArray(length)
            var got = 0
            while (got < length) {
                val n = input.read(body, got, length - got)
                if (n < 0) break
                got += n
            }
            handler(LoopbackExchange(parts[0], URI(parts[1]), headers, ByteArrayInputStream(body, 0, got), client.getOutputStream()))
        } catch (e: Exception) {
            // the client went away, or the server was stopped
        } finally {
            try {
                client.close()
            } catch (e: IOException) {
                // already closed
            }
        }
    }

    private fun readLine(input: InputStream): String? {
        val line = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (line.isEmpty()) null else line.toString()
            if (c == '\n'.code) return line.toString().trimEnd('\r')
            line.append(c.toChar())
        }
    }
}

class LoopbackHeaders {
    private val entries = ArrayList<Pair<String, String>>()

    fun add(name: String, value: String) {
        entries += name to value
    }

    fun getFirst(name: String): String? = entries.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

    fun asText(): String = entries.joinToString("") { "${it.first}: ${it.second}\r\n" }
}

class LoopbackExchange(
    val requestMethod: String,
    val requestURI: URI,
    val requestHeaders: LoopbackHeaders,
    val requestBody: InputStream,
    val responseBody: OutputStream,
) {
    val responseHeaders = LoopbackHeaders()

    /** [length] above 0: that many bytes follow; 0: unknown, the body ends when the connection closes; -1: no body. */
    fun sendResponseHeaders(code: Int, length: Long) {
        val head = StringBuilder("HTTP/1.1 $code Status\r\n").append(responseHeaders.asText())
        if (length != 0L) head.append("Content-Length: ${maxOf(length, 0L)}\r\n")
        head.append("Connection: close\r\n\r\n")
        responseBody.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        responseBody.flush()
    }

    fun close() {
        responseBody.close()
    }
}
