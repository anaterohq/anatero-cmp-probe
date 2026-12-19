package com.anatero.cmp.probe

import com.anatero.cmp.probe.model.PROBE_TOKEN_HEADER
import com.anatero.cmp.probe.model.probeTokenFile
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopServerTest {
    private val port = ServerSocket(0).use { it.localPort }
    private val token = "desktop-run-token"

    init {
        val home = Files.createTempDirectory("probe-home").toFile()
        System.setProperty("user.home", home.path)
        File(probeTokenFile(home.path, port)).apply { parentFile.mkdirs() }.writeText(token)
        Probe(ProbeApp("Desktop test", port = port))
    }

    private fun status(vararg headers: String): Int = Socket("127.0.0.1", port).use { socket ->
        socket.getOutputStream().write(("GET /logs HTTP/1.1\r\n" + headers.joinToString("") { "$it\r\n" } + "Connection: close\r\n\r\n").toByteArray())
        socket.getInputStream().readAllBytes().decodeToString().lineSequence().first().split(' ')[1].toInt()
    }

    @Test
    fun theAppAnswersOnlyTheCli() {
        val host = "Host: 127.0.0.1:$port"
        val right = "${PROBE_TOKEN_HEADER}: $token"
        assertEquals(200, status(host, right))
        assertEquals(200, status("Host: localhost:$port", right))
        assertEquals(403, status("Host: rebound.example:$port", right))
        assertEquals(403, status(host, right, "Origin: https://attacker.example"))
        assertEquals(403, status(host))
        assertEquals(403, status(host, "${PROBE_TOKEN_HEADER}: guess"))
    }
}
