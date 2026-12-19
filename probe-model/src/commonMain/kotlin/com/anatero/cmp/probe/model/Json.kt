package com.anatero.cmp.probe.model

/**
 * The small JSON probe speaks: objects become `Map<String, Any?>`, arrays `List<Any?>`, numbers `Double` (or `Long`
 * when whole). Enough for the HTTP calls between the CLI and an app, with no dependency in the app.
 *
 * [value] as that JSON; [parseJson] and [parseJsonObject] read it back.
 */
public fun writeJson(value: Any?): String = StringBuilder().also { writeValue(value, it) }.toString()

private fun writeValue(value: Any?, out: StringBuilder) {
    when (value) {
        null -> out.append("null")
        is String -> writeString(value, out)
        is Boolean -> out.append(value)
        is Double -> if (value.isFinite()) out.append(if (value % 1.0 == 0.0 && kotlin.math.abs(value) < 1e15) value.toLong().toString() else value.toString()) else out.append("null")
        is Float -> writeValue(value.toDouble(), out)
        is Number -> out.append(value.toString())
        is Enum<*> -> writeString(value.name, out)
        is Map<*, *> -> {
            out.append('{')
            value.entries.forEachIndexed { i, (k, v) ->
                if (i > 0) out.append(',')
                writeString(k.toString(), out)
                out.append(':')
                writeValue(v, out)
            }
            out.append('}')
        }
        is Iterable<*> -> {
            out.append('[')
            value.forEachIndexed { i, v -> if (i > 0) out.append(','); writeValue(v, out) }
            out.append(']')
        }
        is Array<*> -> writeValue(value.toList(), out)
        else -> writeString(value.toString(), out)
    }
}

private fun writeString(s: String, out: StringBuilder) {
    out.append('"')
    for (c in s) {
        when (c) {
            '"' -> out.append("\\\"")
            '\\' -> out.append("\\\\")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            else -> if (c < ' ') out.append("\\u").append(c.code.toString(16).padStart(4, '0')) else out.append(c)
        }
    }
    out.append('"')
}

public fun parseJson(text: String): Any? = Parser(text).run { val v = value(); space(); require(i == s.length) { "Extra text at $i" }; v }

@Suppress("UNCHECKED_CAST")
public fun parseJsonObject(text: String): Map<String, Any?> =
    if (text.isBlank()) emptyMap() else parseJson(text) as? Map<String, Any?> ?: throw ProbeException("Expected a JSON object")

private class Parser(val s: String) {
    var i = 0

    fun space() { while (i < s.length && s[i].isWhitespace()) i++ }

    fun value(): Any? {
        space()
        if (i >= s.length) throw ProbeException("Unexpected end of JSON")
        return when (val c = s[i]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> str()
            't' -> word("true", true)
            'f' -> word("false", false)
            'n' -> word("null", null)
            else -> if (c == '-' || c.isDigit()) num() else throw ProbeException("Unexpected '$c' in JSON at $i")
        }
    }

    fun word(w: String, v: Any?): Any? {
        if (!s.startsWith(w, i)) throw ProbeException("Bad JSON at $i")
        i += w.length
        return v
    }

    fun num(): Any {
        val start = i
        while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
        val t = s.substring(start, i)
        return t.toLongOrNull() ?: t.toDouble()
    }

    fun str(): String {
        i++
        val b = StringBuilder()
        while (true) {
            if (i >= s.length) throw ProbeException("Unterminated string in JSON")
            val c = s[i++]
            when (c) {
                '"' -> return b.toString()
                '\\' -> {
                    when (val e = s[i++]) {
                        'n' -> b.append('\n')
                        'r' -> b.append('\r')
                        't' -> b.append('\t')
                        'b' -> b.append('\b')
                        'f' -> b.append('\u000C')
                        'u' -> { b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> b.append(e)
                    }
                }
                else -> b.append(c)
            }
        }
    }

    fun arr(): List<Any?> {
        i++
        val out = mutableListOf<Any?>()
        space()
        if (s[i] == ']') { i++; return out }
        while (true) {
            out += value()
            space()
            when (s[i++]) {
                ',' -> continue
                ']' -> return out
                else -> throw ProbeException("Expected , or ] in JSON at ${i - 1}")
            }
        }
    }

    fun obj(): Map<String, Any?> {
        i++
        val out = linkedMapOf<String, Any?>()
        space()
        if (s[i] == '}') { i++; return out }
        while (true) {
            space()
            val k = str()
            space()
            if (s[i++] != ':') throw ProbeException("Expected : in JSON at ${i - 1}")
            out[k] = value()
            space()
            when (s[i++]) {
                ',' -> continue
                '}' -> return out
                else -> throw ProbeException("Expected , or } in JSON at ${i - 1}")
            }
        }
    
    }
}
