package com.anatero.cmp.probe

import android.content.Intent
import android.net.Uri
import android.os.Build
import com.anatero.cmp.probe.model.PROBE_TOKEN_HEADER
import com.anatero.cmp.probe.model.PROBE_TOKEN_PROPERTY
import com.anatero.cmp.probe.model.probeRefusal
import com.anatero.cmp.probe.model.ProbeException
import com.anatero.cmp.probe.model.Tool
import com.anatero.cmp.probe.model.UnsupportedTool
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.BindException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * On Android the app answers probe's HTTP calls itself, on the device's 127.0.0.1 only, and only the CLI's
 * ([probeRefusal]). The CLI reaches it through `adb forward` (`probe --serial <device>` sets one up), so nothing listens
 * beyond the device, and hands it the token through [PROBE_TOKEN_PROPERTY], which [AndroidToken] reads.
 */
internal actual fun startPlatform(app: ProbeApp, state: ProbeState) {
    val socket = try {
        ServerSocket(app.port, 16, InetAddress.getByName("127.0.0.1"))
    } catch (e: BindException) {
        // Another debug app with probe holds the port: never take this one down, and never move silently.
        state.addLog("probe: port ${app.port} is taken on this device, so probe is off for this run. Close the other app, or pick another port in ProbeApp.")
        android.util.Log.w("probe", "port ${app.port} is taken on this device, so probe is off for this run")
        return
    }
    val tools = AndroidTools(state, AndroidDriver(state.host))
    val token = AndroidToken()
    // One call at a time: input and reading both go through the UI thread.
    Thread({ serve(socket, tools, token) }, "probe").apply { isDaemon = true }.start()
    state.addLog("probe: listening on http://127.0.0.1:${app.port} on the device")
    android.util.Log.i("probe", "listening on http://127.0.0.1:${app.port}: adb forward tcp:${app.port} tcp:${app.port}, or probe --serial <device>")
}

internal actual fun published(state: ProbeState) {}

/** Test tags carry the ids here, read from the semantics tree: no listener needed. */
internal actual fun platformIdListener(): com.anatero.cmp.automationcontext.AutomationIdListener? = null

private val toolsByPath = Tool.entries.associateBy { it.path }

/**
 * This run's token, from [PROBE_TOKEN_PROPERTY]: kept, and read again when a call brings another, so a new one
 * the CLI sets takes effect at once.
 */
private class AndroidToken {
    @Volatile
    private var known: String? = null

    fun matching(given: String?): String? {
        val now = known
        if (now != null && now == given) return now
        return read().also { known = it }
    }

    private fun read(): String? = runCatching {
        val process = ProcessBuilder("getprop", PROBE_TOKEN_PROPERTY).redirectErrorStream(true).start()
        process.inputStream.bufferedReader().readText().trim().also { process.waitFor() }
    }.getOrNull()?.takeIf { it.isNotEmpty() }
}

private fun serve(server: ServerSocket, tools: AndroidTools, token: AndroidToken) {
    while (true) {
        val client = try {
            server.accept()
        } catch (e: IOException) {
            return
        }
        client.use { runCatching { exchange(it, tools, token) }.onFailure { e -> android.util.Log.w("probe", "a call failed", e) } }
    }
}

/**
 * One HTTP/1.1 exchange: the request line, headers, a `Content-Length` body, and one answer, then the connection
 * closes. A call [probeRefusal] refuses gets 403, whatever its path.
 */
private fun exchange(client: Socket, tools: AndroidTools, token: AndroidToken) {
    client.soTimeout = 120_000
    val input = BufferedInputStream(client.getInputStream())
    val requestLine = input.line() ?: return
    val (method, target) = requestLine.split(' ').let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "/") }
    val headers = mutableMapOf<String, String>()
    while (true) {
        val header = input.line() ?: return
        if (header.isEmpty()) break
        val colon = header.indexOf(':')
        if (colon > 0) headers.putIfAbsent(header.substring(0, colon).trim().lowercase(), header.substring(colon + 1).trim())
    }
    val length = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY) ?: 0
    val body = ByteArray(length)
    var read = 0
    while (read < length) {
        val n = input.read(body, read, length - read)
        if (n < 0) break
        read += n
    }
    val tool = toolsByPath[target.substringBefore('?')]
    val refusal = tools.refusal({ headers[it.lowercase()] }, token.matching(headers[PROBE_TOKEN_HEADER.lowercase()]))
    val answer = if (refusal != null) {
        refusal
    } else if (tool == null) {
        ToolAnswer(404, """{"error":"No tool at $target. Run `probe help`."}""".encodeToByteArray(), "application/json; charset=utf-8")
    } else {
        tools.answer(tool, method, body.decodeToString())
    }
    val out = client.getOutputStream()
    val reason = when (answer.status) { 200 -> "OK"; 403 -> "Forbidden"; 404 -> "Not Found"; 405 -> "Method Not Allowed"; 501 -> "Not Implemented"; else -> "Error" }
    out.write("HTTP/1.1 ${answer.status} $reason\r\nContent-Type: ${answer.contentType}\r\nContent-Length: ${answer.body.size}\r\nConnection: close\r\n\r\n".encodeToByteArray())
    out.write(answer.body)
    out.flush()
}

/** The largest body a call may send; none comes near it. */
private const val MAX_BODY = 16 shl 20

private fun InputStream.line(): String? {
    val bytes = java.io.ByteArrayOutputStream()
    while (true) {
        val b = read()
        if (b < 0) return if (bytes.size() == 0) null else bytes.toString(Charsets.UTF_8.name())
        if (b == '\n'.code) return bytes.toString(Charsets.UTF_8.name()).trimEnd('\r')
        bytes.write(b)
    }
}

private class AndroidTools(state: ProbeState, private val android: AndroidDriver) : ComposeTools(state, android) {

    private val systemAccess = SystemAccess()


    override fun platformTool(tool: Tool, body: Map<String, Any?>): Any? = when (tool) {
        Tool.appInfo -> {
            val context = android.context
            mapOf(
                "name" to app.name, "version" to app.version, "platform" to "android", "port" to app.port, "homeAddress" to app.homeAddress,
                "package" to context.packageName, "sdk" to Build.VERSION.SDK_INT, "device" to "${Build.MANUFACTURER} ${Build.MODEL}",
                "composeRoots" to android.composeViewCount(), "accessibilityService" to systemAccess.component(context),
            )
        }
        Tool.showSoftKeyboard -> mapOf("softKeyboard" to android.showSoftKeyboard(android.reach(target(tool, body))), "focused" to true)
        Tool.hideSoftKeyboard -> mapOf("softKeyboard" to android.hideSoftKeyboard())
        Tool.navigate -> {
            val address = body["address"] as String? ?: throw ProbeException("navigate needs an address")
            if (!address.contains("://")) throw ProbeException("On Android, navigate opens a deep link, with its scheme: `myapp://lanterns/3`, not `$address`")
            val context = android.context
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(address)).setPackage(context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(context.packageManager) == null) throw ProbeException("No activity in ${context.packageName} opens $address: add an intent filter for its scheme")
            context.startActivity(intent)
            settle()
            null
        }
        Tool.pressBack -> android.systemBack().let { settle(); null }
        Tool.pressHome -> {
            // The app's own home, as on desktop and iOS, so one flow runs everywhere; with none, the launcher.
            if (app.onHome != null) {
                appAction(app.onHome, "onHome")
            } else {
                android.context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                settle()
            }
            null
        }

        Tool.systemAccessStatus -> systemAccess.status(android.context)
        Tool.armSystemAccess -> systemAccess.arm(android.context, on = true)
        Tool.disarmSystemAccess -> systemAccess.arm(android.context, on = false)
        Tool.systemDumpTree -> mapOf("windows" to systemAccess.service().dump())
        Tool.systemTap -> systemAccess.service().tap(target(tool, body)).let { settle(); null }
        Tool.systemSetText -> systemAccess.service().setText(target(tool, body), body["text"] as String? ?: throw ProbeException("systemSetText needs text")).let { settle(); null }
        Tool.systemWaitFor, Tool.systemAssertVisible ->
            mapOf("element" to systemAccess.service().waitFor(target(tool, body), if (tool == Tool.systemWaitFor) timeout(body, 10_000) else 0).toMap())
        Tool.systemBack -> {
            val service = systemAccess.connected()
            if (service != null) service.back() else android.systemBack()
            settle()
            null
        }
        Tool.systemAcceptDialog, Tool.systemDismissDialog -> systemAccess.service().answerDialog(accept = tool == Tool.systemAcceptDialog).let { settle(); mapOf("pressed" to it) }
        else -> throw UnsupportedTool(tool, "android", "not built")
    }
}
