package com.anatero.cmp.probe.model

/**
 * What the app's ViewModels did, for `dumpViewModels`, `getState` and `dumpTrace`: the ones alive now with their
 * state, and one numbered trace of their changes, mixed with the screens the app showed, so a trace reads in the
 * order things happened. The app reports through `Probe` (see `ProbeViewModels`); states are their `toString()`.
 *
 * Not thread-safe: the app's side guards it.
 */
public class ViewModelRecorder(private val capacity: Int = 1000) {
    private val live = linkedMapOf<Any, Live>()
    private val counters = mutableMapOf<String, Int>()
    private val trace = ArrayDeque<TraceEntry>()
    private var seq = 0L

    private class Live(val id: String, val name: String, var state: String, var loading: Boolean, val sinceMillis: Long)

    /** [owner] appeared, named after its class ([name]), with its first [state]. */
    public fun created(owner: Any, name: String, state: String, atMillis: Long) {
        val n = (counters[name] ?: 0) + 1
        counters[name] = n
        val entry = Live("$name#$n", name, state, loading = false, sinceMillis = atMillis)
        live[owner] = entry
        add(TraceEntry(0, atMillis, TraceKind.created, entry.id, state = state))
    }

    /** Whether [owner] was reported [created] and isn't [cleared] yet. */
    public fun knows(owner: Any): Boolean = owner in live

    /** [owner]'s state went from [old] to [new]. */
    public fun state(owner: Any, old: String, new: String, atMillis: Long) {
        val entry = live[owner] ?: return
        entry.state = new
        add(TraceEntry(0, atMillis, TraceKind.state, entry.id, state = new, changes = stateDiff(old, new)))
    }

    /** [owner]'s `load()` started. */
    public fun loadStarted(owner: Any, atMillis: Long) {
        val entry = live[owner] ?: return
        entry.loading = true
        add(TraceEntry(0, atMillis, TraceKind.loadStarted, entry.id))
    }

    /** [owner]'s `load()` stopped: [failure] is null when it completed or was cancelled, else why it failed. */
    public fun loadStopped(owner: Any, cancelled: Boolean, failure: String?, atMillis: Long) {
        val entry = live[owner] ?: return
        entry.loading = false
        val how = when {
            failure != null -> "failed: $failure"
            cancelled -> "cancelled"
            else -> "completed"
        }
        add(TraceEntry(0, atMillis, if (failure != null) TraceKind.loadFailed else TraceKind.loadStopped, entry.id, detail = how))
    }

    /** [owner] is gone. */
    public fun cleared(owner: Any, atMillis: Long) {
        val entry = live.remove(owner) ?: return
        add(TraceEntry(0, atMillis, TraceKind.cleared, entry.id))
    }

    /** The app showed [screen]: the top of its back stack changed. */
    public fun screen(screen: String, address: String?, atMillis: Long) {
        add(TraceEntry(0, atMillis, TraceKind.screen, screen, detail = address))
    }

    /** The ViewModels alive now, oldest first. */
    public fun viewModels(): List<Map<String, Any?>> = live.values.map {
        mapOf("id" to it.id, "name" to it.name, "loading" to it.loading, "sinceMillis" to it.sinceMillis, "state" to it.state)
    }

    /**
     * The state of the ViewModel [which] names: its id (`TaskViewModel#2`) or its class name, the newest when several
     * share it. Null picks the newest ViewModel, usually the screen on top.
     */
    public fun stateOf(which: String?): Map<String, Any?> {
        val all = live.values.toList()
        if (all.isEmpty()) throw ProbeException("No ViewModel is alive. Is the app reporting them (Probe.viewModels)?")
        val entry = if (which == null) all.last() else all.lastOrNull { it.id == which || it.name == which }
            ?: throw ProbeException("No ViewModel named $which. Alive: ${all.joinToString { it.id }}")
        return mapOf("id" to entry.id, "name" to entry.name, "loading" to entry.loading, "state" to entry.state, "fields" to stateFields(entry.state))
    }

    /**
     * The trace after [since] (a `seq`), at most the last [limit] entries, only [which]'s when it is set (an id or a
     * class name; screen changes always stay, for context). `next` is the `since` for the next call.
     */
    public fun trace(since: Long = -1, limit: Int = 200, which: String? = null): Map<String, Any?> {
        val picked = trace.filter { it.seq > since && (which == null || it.kind == TraceKind.screen || it.viewModel == which || it.viewModel.substringBefore('#') == which) }
        return mapOf("entries" to picked.takeLast(limit).map { it.toMap() }, "next" to seq - 1)
    }

    private fun add(entry: TraceEntry) {
        trace.addLast(entry.copy(seq = seq++))
        while (trace.size > capacity) trace.removeFirst()
    }
}

/** What a [TraceEntry] records. */
@Suppress("EnumEntryName")
public enum class TraceKind { created, state, loadStarted, loadStopped, loadFailed, cleared, screen }

/**
 * One line of the trace: [viewModel] is the ViewModel's id, or the screen's name for [TraceKind.screen]. A state
 * change carries the new [state] and its [changes], field by field.
 */
public data class TraceEntry(
    val seq: Long,
    val atMillis: Long,
    val kind: TraceKind,
    val viewModel: String,
    val state: String? = null,
    val changes: Map<String, Map<String, String?>>? = null,
    val detail: String? = null,
) {
    public fun toMap(): Map<String, Any?> = buildMap {
        put("seq", seq)
        put("atMillis", atMillis)
        put("kind", kind.name)
        put(if (kind == TraceKind.screen) "screen" else "viewModel", viewModel)
        changes?.let { put("changes", it) }
        if (changes == null) state?.let { put("state", it) }
        detail?.let { put(if (kind == TraceKind.screen) "address" else "detail", it) }
    }
}

/**
 * Field-by-field differences between two states, read from Kotlin's data class `toString()`:
 * `HomeUiState(projects=Content(data=[…], refreshing=true), query=)`. Nested data classes give dotted paths
 * (`projects.refreshing`); lists and other values compare whole. A state that isn't a data class compares whole too.
 *
 * `{ "projects.refreshing": { "from": "false", "to": "true" } }`. Two data classes of the same type compare field
 * by field; anything else that changed is one entry with both values whole, like `null` to `Unreachable(…)`.
 */
public fun stateDiff(old: String, new: String): Map<String, Map<String, String?>> =
    linkedMapOf<String, Map<String, String?>>().also { diffInto("", old, new, it) }

private fun diffInto(path: String, old: String, new: String, out: MutableMap<String, Map<String, String?>>) {
    if (old == new) return
    val a = dataClassFields(old)
    val b = dataClassFields(new)
    if (a == null || b == null || a.isEmpty() || b.isEmpty() || old.substringBefore('(') != new.substringBefore('(')) {
        out[path.ifEmpty { "value" }] = mapOf("from" to old, "to" to new)
        return
    }
    val from = a.toMap()
    val to = b.toMap()
    LinkedHashSet<String>().apply { addAll(from.keys); addAll(to.keys) }.forEach { key ->
        val field = if (path.isEmpty()) key else "$path.$key"
        val x = from[key]
        val y = to[key]
        if (x == null || y == null) { if (x != y) out[field] = mapOf("from" to x, "to" to y) } else diffInto(field, x, y, out)
    }
}

/** Every leaf field of [state], by dotted path. A state that isn't a data class is one field, `value`. */
public fun stateFields(state: String): Map<String, String> = linkedMapOf<String, String>().also { flattenInto("", state, it) }

private fun flattenInto(prefix: String, value: String, out: MutableMap<String, String>) {
    val parts = dataClassFields(value)
    if (parts == null) {
        out[prefix.ifEmpty { "value" }] = value
        return
    }
    // A data class with no fields, or an object, is its name.
    if (parts.isEmpty()) {
        out[prefix.ifEmpty { "value" }] = value
        return
    }
    val name = value.substringBefore('(')
    if (prefix.isNotEmpty() && name.isNotEmpty()) out["$prefix.@type"] = name
    parts.forEach { (k, v) -> flattenInto(if (prefix.isEmpty()) k else "$prefix.$k", v, out) }
}

/** `Name(a=1, b=X(c=2))` as `[a to 1, b to X(c=2)]`, or null when [s] isn't shaped like one. */
private fun dataClassFields(s: String): List<Pair<String, String>>? {
    val open = s.indexOf('(')
    if (open <= 0 || !s.endsWith(")") || !s.substring(0, open).all { it.isLetterOrDigit() || it == '_' || it == '.' }) return null
    val inner = s.substring(open + 1, s.length - 1)
    if (inner.isEmpty()) return emptyList()
    val parts = mutableListOf<String>()
    var depth = 0
    var start = 0
    var i = 0
    while (i < inner.length) {
        when (inner[i]) {
            '(', '[', '{' -> depth++
            ')', ']', '}' -> depth--
            ',' -> if (depth == 0 && inner.startsWith(", ", i) && DATA_CLASS_FIELD.matchesAt(inner, i + 2)) {
                parts += inner.substring(start, i)
                start = i + 2
                i++
            }
        }
        i++
    }
    parts += inner.substring(start)
    return parts.map { part ->
        val eq = part.indexOf('=')
        if (eq <= 0 || !part.substring(0, eq).all { it.isLetterOrDigit() || it == '_' }) return null
        part.substring(0, eq) to part.substring(eq + 1)
    }
}

private val DATA_CLASS_FIELD = Regex("[A-Za-z_][A-Za-z0-9_]*=")
