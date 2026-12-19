package com.anatero.cmp.probe.cli

import com.anatero.cmp.probe.model.PROBE_TOKEN_HEADER
import com.anatero.cmp.probe.model.ProbeException
import com.anatero.cmp.probe.model.Tool
import java.io.File
import java.net.Socket
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ProbeAccessTest {
    private val token = "0123456789abcdef"
    private val server = ProbeServer({ _, _ -> mapOf("answered" to true) }, 0, token).also { it.start() }

    @AfterTest
    fun stop() = server.close()

    /** Sends one raw request, so a test chooses every header, and returns the status and the body. */
    private fun call(path: String = "/appInfo", vararg headers: String): Pair<Int, String> = Socket("127.0.0.1", server.port).use { socket ->
        socket.getOutputStream().write(("GET $path HTTP/1.1\r\n" + headers.joinToString("") { "$it\r\n" } + "Connection: close\r\n\r\n").toByteArray())
        val answer = socket.getInputStream().readAllBytes().decodeToString()
        answer.lineSequence().first().split(' ')[1].toInt() to answer.substringAfter("\r\n\r\n")
    }

    private val host get() = "Host: 127.0.0.1:${server.port}"
    private val rightToken = "${PROBE_TOKEN_HEADER}: $token"

    @Test
    fun theCliWithTheTokenIsAnswered() {
        assertEquals(200, call("/appInfo", host, rightToken).first)
        assertEquals(200, call("/appInfo", "Host: localhost:${server.port}", rightToken).first)
        assertEquals(mapOf("answered" to true), ProbeClient(server.port, token).call(Tool.appInfo, emptyMap()))
    }

    @Test
    fun anotherHostIsRefused() {
        val (status, body) = call("/appInfo", "Host: attacker.example:${server.port}", rightToken)
        assertEquals(403, status)
        assertTrue("127.0.0.1" in body, body)
        assertEquals(403, call("/appInfo", "Host: 127.0.0.1:1", rightToken).first)
        assertNotEquals(200, call("/appInfo", rightToken).first)
    }

    @Test
    fun aCallFromAWebPageIsRefused() {
        assertEquals(403, call("/appInfo", host, rightToken, "Origin: https://attacker.example").first)
        assertEquals(403, call("/tap", host, rightToken, "Origin: null").first)
    }

    @Test
    fun aCallWithoutTheTokenIsRefused() {
        assertEquals(403, call("/appInfo", host).first)
        assertEquals(403, call("/getScreenshot", host, "${PROBE_TOKEN_HEADER}: guess").first)
        val e = assertFailsWith<ProbeException> { ProbeClient(server.port, "guess").call(Tool.appInfo, emptyMap()) }
        assertTrue("token" in e.message!!, e.message)
    }

    @Test
    fun theClientNamesTheServersOwnPortThroughAForward() {
        // A client told the server listens elsewhere says so in Host, which this server, on its own port, refuses.
        assertFailsWith<ProbeException> { ProbeClient(server.port, token, serverPort = server.port + 1).call(Tool.appInfo, emptyMap()) }
        assertEquals(mapOf("answered" to true), ProbeClient(server.port, token, serverPort = server.port).call(Tool.appInfo, emptyMap()))
    }
}

class ProbeTokenTest {
    private val home = Files.createTempDirectory("probe-home").toFile()

    @AfterTest
    fun clean() {
        home.deleteRecursively()
    }

    @Test
    fun aTokenIsMadeOnceAndKeptForItsPort() {
        val first = probeTokenForPort(4251, home = home.path)
        assertEquals(64, first.length)
        assertEquals(first, probeTokenForPort(4251, home = home.path))
        assertEquals(first, File(home, ".anatero/probe/4251.token").readText())
        assertNotEquals(first, probeTokenForPort(4250, home = home.path))
    }

    @Test
    fun aServerStartingTakesANewOne() {
        val first = probeTokenForPort(4250, home = home.path)
        val next = probeTokenForPort(4250, fresh = true, home = home.path)
        assertNotEquals(first, next)
        assertEquals(next, probeTokenForPort(4250, home = home.path))
    }

    @Test
    fun onlyTheUserCanReadIt() {
        probeTokenForPort(4251, home = home.path)
        val file = File(home, ".anatero/probe/4251.token").toPath()
        val permissions = runCatching { Files.getPosixFilePermissions(file) }.getOrNull() ?: return
        assertEquals(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), permissions)
    }
}

class WebAddressTest {
    private val app = "http://localhost:8080/#/home"

    @Test
    fun anAddressInTheAppOrOnTheWebOpens() {
        assertEquals("http://localhost:8080/#/projects", webAddress(app, "#/projects"))
        assertEquals("http://localhost:8080/projects/3", webAddress(app, "/projects/3"))
        assertEquals("https://example.com/a?b=1", webAddress(app, "https://example.com/a?b=1"))
        assertEquals("HTTP://example.com", webAddress(app, "HTTP://example.com"))
    }

    @Test
    fun anythingButHttpIsRefused() {
        listOf(
            "file:///etc/passwd", "FILE:///C:/Users", "javascript:alert(1)", "data:text/html,hi", "chrome://settings",
            "about:blank", "view-source:http://localhost:8080", "ftp://example.com", "http:///etc/passwd", "localhost:8080",
        ).forEach { address ->
            assertFailsWith<ProbeException>(address) { webAddress(app, address) }
        }
    }

    @Test
    fun aRelativeAddressNeedsAWebApp() {
        assertFailsWith<ProbeException> { webAddress("file:///app/index.html", "/projects") }
    }
}
