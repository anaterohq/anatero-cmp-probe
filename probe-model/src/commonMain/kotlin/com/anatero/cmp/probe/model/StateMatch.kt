package com.anatero.cmp.probe.model

import kotlin.time.TimeSource

/**
 * What `getState` checks and `waitForState` waits for: some fields of one ViewModel's state, each by its dotted path
 * (`projects.refreshing`), compared as text with what `getState` reports. `@state` is the whole state.
 *
 * In a call or a flow step: `fields: { busy: false, error: null }`, or one `field` with `is`, or `is` alone for the
 * whole state.
 *
 * The path for the whole state, as `getState` reports it in `state`.
 */
public const val WHOLE_STATE: String = "@state"

/** The fields a call or flow step expects, from its `fields`, or its `field` and `is`. Empty when it expects none. */
public fun expectedFields(body: Map<String, Any?>): Map<String, String> = buildMap {
    (body["fields"] as? Map<*, *>)?.forEach { (k, v) -> put(k.toString(), fieldText(v)) }
    if (body.containsKey("is")) put(body["field"] as String? ?: WHOLE_STATE, fieldText(body["is"]))
}

/** What doesn't match in [state], a `getState` answer, one line per field. Empty when everything matches. */
@Suppress("UNCHECKED_CAST")
public fun stateMismatches(state: Map<String, Any?>, expected: Map<String, String>): List<String> {
    val fields = state["fields"] as Map<String, Any?>? ?: emptyMap()
    return expected.mapNotNull { (path, want) ->
        val actual = if (path == WHOLE_STATE) state["state"]?.toString() else fields[path]?.toString()
        when {
            actual == null -> "$path: no such field. It has: ${fields.keys.joinToString()}"
            actual != want -> "$path is $actual, not $want"
            else -> null
        }
    }
}

/**
 * Reads the state with [read] until [expected] matches, every [intervalMs], and returns that `getState` answer.
 * A ViewModel that isn't alive yet is waited for too. After [timeoutMs] it fails with what still doesn't match.
 */
public fun waitForState(
    expected: Map<String, String>,
    timeoutMs: Long,
    sleep: (Long) -> Unit,
    intervalMs: Long = 100,
    read: () -> Map<String, Any?>,
): Map<String, Any?> {
    if (expected.isEmpty()) throw ProbeException("waitForState needs fields, or field and is")
    val start = TimeSource.Monotonic.markNow()
    while (true) {
        val why = try {
            val state = read()
            val wrong = stateMismatches(state, expected)
            if (wrong.isEmpty()) return state
            "${state["id"]}: ${wrong.joinToString("; ")}"
        } catch (e: ProbeException) {
            e.message ?: "No such ViewModel"
        }
        if (start.elapsedNow().inWholeMilliseconds >= timeoutMs) throw ProbeException("After $timeoutMs ms, $why")
        sleep(intervalMs)
    }
}

private fun fieldText(v: Any?): String = when (v) {
    null -> "null"
    is Double -> if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
    else -> v.toString()
}
