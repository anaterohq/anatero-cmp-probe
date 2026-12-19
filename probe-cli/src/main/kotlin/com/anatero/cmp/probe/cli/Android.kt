package com.anatero.cmp.probe.cli

import com.anatero.cmp.probe.model.PROBE_TOKEN_PROPERTY
import com.anatero.cmp.probe.model.ProbeException
import com.anatero.cmp.probe.model.Tool
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * What every command talks to: the probe server on [port] (the web driver, the iOS runner, or a desktop app), with
 * the token kept for that port, or with [serial], an Android app's server on the device's [devicePort], through an
 * `adb forward` probe sets up or reuses, with the token the device keeps ([Adb.token]).
 */
fun connect(port: Int, serial: String?, devicePort: Int?): ProbeCalls {
    if (serial == null) return ProbeClient(port, probeTokenForPort(port))
    val adb = Adb(serial)
    val appPort = devicePort ?: AndroidDevice.APP_PORT
    val local = adb.forward(appPort)
    return AndroidDevice(ProbeClient(local, adb.token(), serverPort = appPort), adb)
}

/**
 * An Android app's probe, reached through adb. Arming and disarming system access write the secure setting that turns
 * probe's accessibility service on or off, which only adb may do, so they run here; every other call goes to the app.
 */
class AndroidDevice(private val app: ProbeCalls, private val adb: Adb) : ProbeCalls {

    override fun call(tool: Tool, body: Map<String, Any?>): Any? = when (tool) {
        Tool.armSystemAccess -> arm(true)
        Tool.disarmSystemAccess -> arm(false)
        else -> try {
            app.call(tool, body)
        } catch (e: java.io.IOException) {
            // adb accepts the connection and closes it when nothing listens on the device.
            throw ProbeException("Nothing answers on the device. Run the app's debug build (with com.anatero.cmp:probe: one Probe(ProbeApp(...)) and ProbeRoot(probe)) on it, or check its port in ProbeApp")
        }
    }

    /** Adds probe's service to the enabled ones, or takes it out, keeping every other (TalkBack, a password manager). */
    private fun arm(on: Boolean): Any? {
        val status = app.call(Tool.systemAccessStatus, emptyMap()) as Map<*, *>
        val mine = status["service"] as String? ?: throw ProbeException("The app didn't say which accessibility service is probe's: is it probe 0.1.2 or later?")
        val next = enabledServices(adb.shell("settings", "get", "secure", SETTING), mine, on)
        if (next.isEmpty()) adb.shell("settings", "delete", "secure", SETTING) else adb.shell("settings", "put", "secure", SETTING, next.joinToString(":"))
        if (on) adb.shell("settings", "put", "secure", "accessibility_enabled", "1")
        val end = System.currentTimeMillis() + ARM_TIMEOUT_MS
        while (true) {
            val armed = (app.call(Tool.systemAccessStatus, emptyMap()) as Map<*, *>)
            if (armed["armed"] == on) return armed
            if (System.currentTimeMillis() > end) throw ProbeException("Probe's accessibility service didn't turn ${if (on) "on" else "off"} in ${ARM_TIMEOUT_MS / 1000} s: ${armed}")
            Thread.sleep(200)
        }
    }

    companion object {
        /** Where an Android app's probe listens on the device, unless its `ProbeApp` says otherwise. */
        const val APP_PORT = 4251
        private const val SETTING = "enabled_accessibility_services"
        private const val ARM_TIMEOUT_MS = 10_000L
    }
}

/** adb, for one device. */
class Adb(private val serial: String) {
    private val adb: String = listOfNotNull(System.getenv("ANDROID_HOME"), System.getenv("ANDROID_SDK_ROOT"), "${System.getProperty("user.home")}/Library/Android/sdk")
        .map { File(it, "platform-tools/adb") }.firstOrNull { it.canExecute() }?.path ?: "adb"

    /** A local port forwarded to [devicePort] on the device: the one already there, or a new one on a free port. */
    fun forward(devicePort: Int): Int {
        forwardedPort(run("forward", "--list", global = true), serial, devicePort)?.let { return it }
        return run("forward", "tcp:0", "tcp:$devicePort").trim().toIntOrNull()
            ?: throw ProbeException("adb couldn't forward a port to $serial's tcp:$devicePort")
    }

    fun shell(vararg args: String): String = run("shell", *args)

    /**
     * The token the device's probe apps ask for, in [PROBE_TOKEN_PROPERTY], which only adb's shell may set: the
     * one there, or a new one when there is none ([probeTokenFromEnvironment] wins over both).
     */
    fun token(): String {
        val wanted = probeTokenFromEnvironment()
        val now = shell("getprop", PROBE_TOKEN_PROPERTY).trim()
        if (wanted == null && now.isNotEmpty()) return now
        val token = wanted ?: randomProbeToken()
        if (token != now) shell("setprop", PROBE_TOKEN_PROPERTY, token)
        return token
    }

    private fun run(vararg args: String, global: Boolean = false): String {
        val command = listOf(adb) + (if (global) emptyList() else listOf("-s", serial)) + args
        val process = try {
            ProcessBuilder(command).redirectErrorStream(true).start()
        } catch (e: java.io.IOException) {
            throw ProbeException("adb isn't there: set ANDROID_HOME, or put platform-tools on the PATH")
        }
        val out = process.inputStream.bufferedReader().readText()
        if (!process.waitFor(30, TimeUnit.SECONDS)) throw ProbeException("adb ${args.joinToString(" ")} took more than 30 s")
        if (process.exitValue() != 0) {
            val why = out.trim().ifEmpty { "exit ${process.exitValue()}" }
            throw ProbeException(if ("not found" in why) "No device $serial: `adb devices` lists the ones connected" else "adb ${args.joinToString(" ")}: $why")
        }
        return out
    }
}

/** The services enabled after turning [mine] on or off, from the setting as adb prints it (`null` when unset), keeping every other. */
internal fun enabledServices(setting: String, mine: String, on: Boolean): List<String> {
    val now = setting.trim().takeUnless { it == "null" }.orEmpty().split(':').filter { it.isNotBlank() }
    return if (on) (now + mine).distinct() else now - mine
}

/** The local port `adb forward --list` already forwards to [serial]'s [devicePort], if any. */
internal fun forwardedPort(list: String, serial: String, devicePort: Int): Int? = list.lineSequence()
    .map { it.trim().split(Regex("\\s+")) }
    .firstOrNull { it.size == 3 && it[0] == serial && it[2] == "tcp:$devicePort" && it[1].startsWith("tcp:") }
    ?.get(1)?.removePrefix("tcp:")?.toIntOrNull()
