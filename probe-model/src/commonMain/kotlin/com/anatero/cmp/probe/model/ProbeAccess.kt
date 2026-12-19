package com.anatero.cmp.probe.model

/** The header that carries the run's token ([probeRefusal]). */
public const val PROBE_TOKEN_HEADER: String = "X-Anatero-Probe-Token"

/** The environment variable that sets the run's token, on the CLI and in the app; it wins over the token file. */
public const val PROBE_TOKEN_VARIABLE: String = "ANATERO_PROBE_TOKEN"

/** The Android system property the CLI sets through adb (`debug.` ones are the shell's to set) and the app reads. */
public const val PROBE_TOKEN_PROPERTY: String = "debug.anatero.probe.token"

/** The status a call [probeRefusal] refuses gets. */
public const val PROBE_REFUSED_STATUS: Int = 403

/** Where the token for the server on [port] is kept on a computer, under the user's [home]: `~/.anatero/probe/<port>.token`. */
public fun probeTokenFile(home: String, port: Int): String = "${home.trimEnd('/', '\\')}/.anatero/probe/$port.token"

/**
 * Why a call to a probe server must be refused, or null when it may be answered. Every server (desktop, Android,
 * `probe web`, the iOS runner and the iOS app) listens on 127.0.0.1 only and answers a call only when:
 *
 * - its `Host` is `127.0.0.1:<port>` or `localhost:<port>`, the server's own [port], so a page that rebinds its own
 *   name to 127.0.0.1 is refused;
 * - it carries no `Origin`, which browsers add to the calls pages make and the CLI never sends;
 * - its [PROBE_TOKEN_HEADER] is the run's token, [expected], a random one the CLI makes, so a program that guesses
 *   the port gets nothing either. A server with no token (null) refuses every call.
 *
 * The CLI hands the token to the app through [PROBE_TOKEN_VARIABLE] (iOS, or any platform where it's set), a file
 * only the user can read (desktop, [probeTokenFile]), or a debug property on the device (Android,
 * [PROBE_TOKEN_PROPERTY]). [host], [origin] and [token] are the call's `Host`, `Origin` and [PROBE_TOKEN_HEADER]
 * headers, null when missing.
 */
public fun probeRefusal(port: Int, host: String?, origin: String?, token: String?, expected: String?): String? = when {
    host == null || host.trim().lowercase() !in setOf("127.0.0.1:$port", "localhost:$port") ->
        "probe answers only calls to 127.0.0.1:$port or localhost:$port, not to ${host ?: "no host"}"
    origin != null -> "probe answers no call from a web page (this one came from $origin)"
    expected.isNullOrEmpty() ->
        "probe has no token for this run, so it answers nothing: start the app or the driver again, through the probe command"
    token == null || !sameToken(token, expected) -> "probe answers only calls with this run's token. Call it with the probe command, which sends it"
    else -> null
}

private fun sameToken(given: String, expected: String): Boolean {
    var difference = given.length xor expected.length
    for (i in expected.indices) difference = difference or (expected[i].code xor (given.getOrNull(i)?.code ?: 0))
    return difference == 0
}
