package com.anatero.cmp.probe.cli

import com.anatero.cmp.probe.model.PROBE_TOKEN_HEADER
import com.anatero.cmp.probe.model.ProbeException
import com.anatero.cmp.probe.model.parseJsonObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * The app to drive on iOS: its bundle id, and the built `.app` when probe was given one, so every case starts from
 * a fresh install (permissions asked again, nothing saved).
 */
data class IosApp(val bundleId: String, val path: File?) {
    companion object {
        /** `--ios com.example.lantern` or `--ios build/Lantern.app`. */
        fun of(value: String, readBundleId: (File) -> String = ::bundleIdOf): IosApp {
            val file = File(value)
            return if (value.endsWith(".app") || value.endsWith(".app/")) {
                if (!file.isDirectory) throw ProbeException("No app at $value: give a built .app (a simulator build), or the app's bundle id")
                IosApp(readBundleId(file), file)
            } else {
                IosApp(value, null)
            }
        }

        private fun bundleIdOf(app: File): String =
            run("plutil", "-extract", "CFBundleIdentifier", "raw", File(app, "Info.plist").path).trim()
                .ifEmpty { throw ProbeException("$app has no CFBundleIdentifier in its Info.plist") }
    }
}

/** A simulator, as `xcrun simctl list devices -j` lists it. */
data class Simulator(val udid: String, val name: String, val runtime: String, val booted: Boolean)

/**
 * Probe's iOS runner (`ios/Runner` in anatero-cmp-probe): an XCUITest bundle that serves probe's tools on
 * 127.0.0.1:[port] from the simulator, which shares the Mac's loopback. This builds it once per Xcode (incremental
 * after that), starts it with `xcodebuild test-without-building`, and stops it on [close]. Each start gives the
 * runner a new [token] ([probeTokenForPort]), which it hands the app when it launches it.
 */
class IosRunner(
    private val app: IosApp,
    private val device: String?,
    val port: Int,
    private val appPort: Int = DEFAULT_APP_PORT,
    private val project: File = findRunnerProject(),
    private val log: (String) -> Unit = ::println,
) : AutoCloseable {
    private var process: Process? = null
    lateinit var simulator: Simulator
        private set

    /** The token the runner asks for: the one this port had until [start] makes a new one. */
    var token: String = probeTokenForPort(port)
        private set

    /** Picks and boots the simulator, installs the app, builds the runner and waits until it answers. */
    fun start(): IosRunner {
        simulator = pickSimulator(parseJsonObject(run("xcrun", "simctl", "list", "devices", "available", "-j")), device)
        if (!simulator.booted) {
            log("probe: booting ${simulator.name} (${simulator.udid})")
            run("xcrun", "simctl", "boot", simulator.udid)
        }
        run("xcrun", "simctl", "bootstatus", simulator.udid, "-b")
        install()
        if (answers()) stopStale()
        token = probeTokenForPort(port, fresh = true)
        val xctestrun = build()
        log("probe: starting the iOS runner for ${app.bundleId} on ${simulator.name}")
        val logFile = File(cacheDir(), "runner-$port.log")
        // A run that is killed still stops its runner.
        Runtime.getRuntime().addShutdownHook(Thread { runCatching { close() } })
        process = ProcessBuilder(testCommand(xctestrun, simulator.udid))
            .redirectErrorStream(true).redirectOutput(logFile)
            .also { it.environment().putAll(runnerEnvironment(app.bundleId, port, appPort, token)) }
            .start()
        val until = System.currentTimeMillis() + START_TIMEOUT_MS
        while (!answers()) {
            if (process?.isAlive != true) throw ProbeException("The iOS runner stopped before it answered. Its log: ${logFile.path}")
            if (System.currentTimeMillis() > until) throw ProbeException("The iOS runner didn't answer within ${START_TIMEOUT_MS / 1000} s. Its log: ${logFile.path}")
            Thread.sleep(500)
        }
        return this
    }

    /**
     * Something answers on the port already: a runner a killed run left behind stops, since two runners for the same
     * app take it from each other. Anything else is in the way.
     */
    private fun stopStale() {
        val info = runCatching { get("/appInfo") }.getOrNull().orEmpty()
        if (!info.contains("\"runner\"")) throw ProbeException("Something already answers on 127.0.0.1:$port. Stop it, or pick another --port")
        log("probe: stopping the iOS runner an earlier run left on port $port")
        runCatching { post("/shutdown", "{}") }
        val until = System.currentTimeMillis() + 15_000
        while (answers() && System.currentTimeMillis() < until) Thread.sleep(300)
        if (answers()) throw ProbeException("An earlier iOS runner still answers on 127.0.0.1:$port")
    }

    private fun get(path: String): String =
        (URI.create("http://127.0.0.1:$port$path").toURL().openConnection() as HttpURLConnection).run {
            setRequestProperty(PROBE_TOKEN_HEADER, token)
            connectTimeout = 1000
            readTimeout = 5000
            inputStream.readAllBytes().decodeToString()
        }

    /** A fresh start for a case: the app installed again when probe has its .app, then launched. */
    fun relaunch() {
        install()
        post("/launchApp", "{}")
    }

    private fun install() {
        val path = app.path ?: return
        runCatching { run("xcrun", "simctl", "terminate", simulator.udid, app.bundleId) }
        runCatching { run("xcrun", "simctl", "uninstall", simulator.udid, app.bundleId) }
        run("xcrun", "simctl", "install", simulator.udid, path.path)
    }

    /** Builds the runner for the simulator; returns its `.xctestrun`. Nothing to do when nothing changed. */
    private fun build(): File {
        val derived = File(cacheDir(), "derived")
        log("probe: building the iOS runner (once; later runs reuse it)")
        val out = File(cacheDir(), "build.log")
        val code = ProcessBuilder(buildCommand(project, derived)).redirectErrorStream(true).redirectOutput(out).start().waitFor()
        if (code != 0) throw ProbeException("Building the iOS runner failed. Its log: ${out.path}")
        return File(derived, "Build/Products").listFiles { f -> f.name.endsWith(".xctestrun") && f.name.contains("iphonesimulator") }
            ?.maxByOrNull { it.lastModified() }
            ?: throw ProbeException("The iOS runner built, but left no .xctestrun in $derived")
    }

    private fun answers(): Boolean = runCatching {
        (URI.create("http://127.0.0.1:$port/appInfo").toURL().openConnection() as HttpURLConnection).run {
            connectTimeout = 1000
            readTimeout = 5000
            responseCode
        }
    }.isSuccess

    private fun post(path: String, body: String) {
        val c = URI.create("http://127.0.0.1:$port$path").toURL().openConnection() as HttpURLConnection
        c.setRequestProperty(PROBE_TOKEN_HEADER, token)
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 2000
        c.readTimeout = 120_000
        c.outputStream.use { it.write(body.toByteArray()) }
        if (c.responseCode >= 400) throw ProbeException("The iOS runner answered ${c.responseCode} to $path: ${c.errorStream?.readAllBytes()?.decodeToString()}")
        c.inputStream.readAllBytes()
    }

    @Synchronized
    override fun close() {
        val p = process ?: return
        runCatching { post("/shutdown", "{}") }
        if (!p.waitFor(10, TimeUnit.SECONDS)) p.destroy()
        process = null
    }

    companion object {
        const val DEFAULT_APP_PORT = 4252
        private const val START_TIMEOUT_MS = 180_000L

        /** The simulator [wanted] names (a UDID or a name), else a booted iPhone, else the newest iPhone. */
        @Suppress("UNCHECKED_CAST")
        fun pickSimulator(list: Map<String, Any?>, wanted: String?): Simulator {
            val all = (list["devices"] as Map<String, Any?>).flatMap { (runtime, devices) ->
                (devices as List<Map<String, Any?>>).filter { it["isAvailable"] != false }.map {
                    Simulator(it["udid"] as String, it["name"] as String, runtime.substringAfterLast('.'), it["state"] == "Booted")
                }
            }.filter { it.runtime.startsWith("iOS") }
            if (wanted != null) {
                return all.firstOrNull { it.udid == wanted } ?: all.filter { it.name == wanted }.let { named ->
                    named.firstOrNull { it.booted } ?: named.maxByOrNull { it.runtime }
                } ?: throw ProbeException("No iOS simulator called $wanted. Available: ${all.map { it.name }.distinct().joinToString()}")
            }
            val phones = all.filter { it.name.startsWith("iPhone") }
            return phones.firstOrNull { it.booted } ?: phones.maxByOrNull { it.runtime }
                ?: throw ProbeException("No iPhone simulator. Add one in Xcode (Window > Devices and Simulators)")
        }

        /** What the runner reads, passed through xcodebuild's `TEST_RUNNER_` prefix. */
        fun runnerEnvironment(bundleId: String, port: Int, appPort: Int, token: String): Map<String, String> = mapOf(
            "TEST_RUNNER_PROBE_BUNDLE_ID" to bundleId,
            "TEST_RUNNER_PROBE_PORT" to port.toString(),
            "TEST_RUNNER_PROBE_APP_PORT" to appPort.toString(),
            "TEST_RUNNER_PROBE_LAUNCH" to "1",
            "TEST_RUNNER_PROBE_TOKEN" to token,
        )

        fun buildCommand(project: File, derived: File): List<String> = listOf(
            "xcodebuild", "build-for-testing", "-project", project.path, "-scheme", "ProbeRunner",
            "-destination", "generic/platform=iOS Simulator", "-derivedDataPath", derived.path, "-quiet",
        )

        fun testCommand(xctestrun: File, udid: String): List<String> = listOf(
            "xcodebuild", "test-without-building", "-xctestrun", xctestrun.path, "-destination", "id=$udid",
        )

        /**
         * The runner's Xcode project: `$PROBE_IOS_RUNNER`, else `ios/` beside the probe command (its zip carries it),
         * else `ios/` in a anatero-cmp-probe checkout above the working directory.
         */
        fun findRunnerProject(): File {
            System.getenv("PROBE_IOS_RUNNER")?.let { return File(it) }
            val home = runCatching { File(IosRunner::class.java.protectionDomain.codeSource.location.toURI()).parentFile.parentFile }.getOrNull()
            val candidates = listOfNotNull(home?.let { File(it, "ios/Runner/ProbeRunner.xcodeproj") }) +
                generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "ios/Runner/ProbeRunner.xcodeproj") }
            return candidates.firstOrNull { it.isDirectory }
                ?: throw ProbeException("No iOS runner found: set PROBE_IOS_RUNNER to ios/Runner/ProbeRunner.xcodeproj in anatero-cmp-probe")
        }

        private fun cacheDir(): File = File(System.getProperty("user.home"), "Library/Caches/anatero-probe/ios-runner").apply { mkdirs() }
    }
}

/** Runs a command and returns what it printed; fails with its output when it fails. */
internal fun run(vararg command: String): String {
    val p = try {
        ProcessBuilder(*command).redirectErrorStream(true).start()
    } catch (e: java.io.IOException) {
        throw ProbeException("Can't run ${command.first()}: iOS needs a Mac with Xcode (${e.message})")
    }
    val out = p.inputStream.readAllBytes().decodeToString()
    if (p.waitFor() != 0) throw ProbeException("`${command.joinToString(" ")}` failed: ${out.trim().takeLast(500)}")
    return out
}
