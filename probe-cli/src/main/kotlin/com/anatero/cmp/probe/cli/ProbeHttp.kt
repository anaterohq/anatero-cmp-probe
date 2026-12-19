package com.anatero.cmp.probe.cli

import com.anatero.cmp.probe.model.PROBE_REFUSED_STATUS
import com.anatero.cmp.probe.model.PROBE_TOKEN_HEADER
import com.anatero.cmp.probe.model.probeRefusal
import com.anatero.cmp.probe.model.ProbeException
import com.anatero.cmp.probe.model.Tool
import com.anatero.cmp.probe.model.UnsupportedTool
import com.anatero.cmp.probe.model.parseJson
import com.anatero.cmp.probe.model.parseJsonObject
import com.anatero.cmp.probe.model.writeJson
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.Executors

/**
 * Probe's HTTP API for the web, in front of a [WebDriver] ([run] is its [WebDriver.run]): one path per [Tool], the
 * same ones a desktop app's own probe server answers. GET reads, POST acts, and failures are `{"error": …}` with a 4xx, or 501 for a tool the
 * platform doesn't have. It listens on 127.0.0.1 only, one call at a time, because a browser page isn't thread-safe,
 * and answers only calls [probeRefusal] lets through: from the CLI, with [token].
 */
class ProbeServer(private val run: (Tool, Map<String, Any?>) -> Any?, port: Int, private val token: String) : AutoCloseable {
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0)

    val port: Int get() = server.address.port

    private val executor = Executors.newSingleThreadExecutor()

    init {
        Tool.entries.forEach { tool -> server.createContext(tool.path) { ex -> handle(tool, ex) } }
        server.executor = executor
    }

    fun start() = server.start()

    private fun handle(tool: Tool, ex: HttpExchange) {
        try {
            val headers = ex.requestHeaders
            probeRefusal(port, headers.getFirst("Host"), headers.getFirst("Origin"), headers.getFirst(PROBE_TOKEN_HEADER), token)
                ?.let { return respond(ex, PROBE_REFUSED_STATUS, mapOf("error" to it)) }
            if (ex.requestMethod != tool.method) return respond(ex, 405, mapOf("error" to "Use ${tool.method} for ${tool.path}"))
            val body = parseJsonObject(ex.requestBody.readAllBytes().decodeToString())
            when (val result = run(tool, body)) {
                is ByteArray -> {
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, result.size.toLong())
                    ex.responseBody.use { it.write(result) }
                }
                else -> respond(ex, 200, result ?: mapOf("ok" to true))
            }
        } catch (e: ProbeException) {
            respond(ex, 404, mapOf("error" to e.message))
        } catch (e: UnsupportedTool) {
            respond(ex, 501, mapOf("error" to e.message))
        } catch (e: Exception) {
            respond(ex, 500, mapOf("error" to (e.message ?: e.toString())))
        } finally {
            ex.close()
        }
    }

    private fun respond(ex: HttpExchange, status: Int, value: Any?) {
        val bytes = writeJson(value).encodeToByteArray()
        ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }
}

/**
 * Lets [ProbeClient] name the server's own port in `Host` when it calls through an `adb forward`. Java's HTTP client
 * reads this once, before its first call, so `main` sets it first thing (and the start script and tests set it too).
 */
fun allowHostHeader() {
    System.setProperty("jdk.httpclient.allowRestrictedHeaders", "host")
}

/**
 * Talks to a probe server on 127.0.0.1:[port]: `probe web`, the iOS runner, or the one inside a desktop app's debug
 * build, sending [token]. [serverPort] is the port the server itself listens on, for its `Host` check: another one
 * when [port] is an `adb forward` to it.
 */
class ProbeClient(private val port: Int, private val token: String, private val serverPort: Int = port) : ProbeCalls {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    /** Calls [tool]. Returns the parsed JSON, or PNG bytes for a screenshot. */
    override fun call(tool: Tool, body: Map<String, Any?>): Any? {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port${tool.path}")).timeout(Duration.ofSeconds(90))
            .header(PROBE_TOKEN_HEADER, token)
            .let { if (serverPort != port) it.header("Host", "127.0.0.1:$serverPort") else it }
            .let { if (tool.read) it.GET() else it.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(writeJson(body.filterValues { v -> v != null }))) }
            .build()
        val response = try {
            http.send(request, HttpResponse.BodyHandlers.ofByteArray())
        } catch (e: ConnectException) {
            throw ProbeException("Nothing answers on 127.0.0.1:$port. Start the web driver with `probe web --url <address>`, run the app's debug build (desktop listens on 4251: use --port 4251), or start the iOS runner with `probe ios --app <bundle id>`.")
        }
        val type = response.headers().firstValue("Content-Type").orElse("")
        if (response.statusCode() >= 400) {
            val text = response.body().decodeToString()
            val error = runCatching { (parseJson(text) as Map<*, *>)["error"] as String? }.getOrNull()
            throw ProbeException(error ?: text)
        }
        return if (type.startsWith("image/")) response.body() else parseJson(response.body().decodeToString())
    }
}

/** The test server's seed route: `POST <server>/test/seed {"fixture": …}` answers the storage and cookies to set and where to open. */
class SeedServer(private val server: String) {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    /** What a seed hands the app: storage pairs, cookies, and an address to open, when the server names one. */
    data class Seeded(val storage: Map<String, String>, val cookies: List<SeedCookie>, val open: String?) {
        companion object {
            /** Reads the seed route's answer. A missing `storage` or `cookies` is none. */
            fun parse(text: String): Seeded {
                val body = parseJsonObject(text)
                val storage = (body["storage"] as? Map<*, *>).orEmpty().entries.associate { (k, v) -> k.toString() to v.toString() }
                val cookies = (body["cookies"] as? List<*>).orEmpty().map {
                    SeedCookie.of(it as? Map<*, *> ?: throw ProbeException("The seed route's cookies must be objects: $it"))
                }
                return Seeded(storage, cookies, body["open"] as String?)
            }
        }
    }

    /** A cookie the app's own host gets before it opens; [expires] is in epoch seconds, null for a session cookie. */
    data class SeedCookie(
        val name: String,
        val value: String,
        val path: String = "/",
        val httpOnly: Boolean = false,
        val secure: Boolean = false,
        val sameSite: String = "Lax",
        val expires: Double? = null,
    ) {
        companion object {
            private val SAME_SITE = listOf("Strict", "Lax", "None")

            fun of(map: Map<*, *>): SeedCookie {
                val name = map["name"] as? String ?: throw ProbeException("A seeded cookie needs a name: $map")
                val sameSite = (map["sameSite"] as String?)?.let { given ->
                    SAME_SITE.firstOrNull { it.equals(given, ignoreCase = true) }
                        ?: throw ProbeException("Cookie $name: sameSite is Strict, Lax or None, not $given")
                } ?: "Lax"
                return SeedCookie(
                    name = name,
                    value = map["value"]?.toString().orEmpty(),
                    path = map["path"] as String? ?: "/",
                    httpOnly = map["httpOnly"] as Boolean? ?: false,
                    secure = map["secure"] as Boolean? ?: false,
                    sameSite = sameSite,
                    expires = (map["expires"] as Number?)?.toDouble(),
                )
            }
        }
    }

    fun seed(fixture: String): Seeded {
        val request = HttpRequest.newBuilder(URI.create(server.trimEnd('/') + "/test/seed")).timeout(Duration.ofSeconds(60))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(writeJson(mapOf("fixture" to fixture))))
            .build()
        val response = try {
            http.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (e: ConnectException) {
            throw ProbeException("Nothing answers at $server. Start the test server first, with its seed route on")
        }
        if (response.statusCode() >= 400) throw ProbeException("The seed route answered ${response.statusCode()} for `$fixture`: ${response.body().take(300)}")
        return Seeded.parse(response.body())
    }
}
