package com.anatero.cmp.probe.model

/**
 * One element on screen. [id] is its automation id (`com.anatero.cmp:automation-context`), [name] what a screen
 * reader says, [text] a text field's content. Bounds are in the platform's pixels: CSS pixels on the web, screen
 * points on desktop. [checked] is null for elements that can't be toggled.
 */
public data class UiNode(
    val index: Int,
    val id: String?,
    val role: String?,
    val name: String?,
    val text: String?,
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
    val focused: Boolean = false,
    val enabled: Boolean = true,
    val checked: Toggle? = null,
    val selected: Boolean? = null,
) {
    public val centerX: Double get() = x + width / 2
    public val centerY: Double get() = y + height / 2

    /** One short line, the way `probe dumpUiTree` prints it. */
    public fun label(): String = listOfNotNull(
        id?.let { "[$it]" },
        role,
        name?.let { "\"$it\"" },
        text?.takeIf { it.isNotEmpty() }?.let { "= \"$it\"" },
        checked?.let { "($it)" },
        "disabled".takeIf { !enabled },
        "selected".takeIf { selected == true },
    ).joinToString(" ").ifEmpty { "#$index" }

    public fun says(words: String): Boolean = name?.contains(words) == true || text?.contains(words) == true

    public fun toMap(): Map<String, Any?> = mapOf(
        "index" to index, "id" to id, "role" to role, "name" to name, "text" to text,
        "x" to x, "y" to y, "width" to width, "height" to height,
        "focused" to focused, "enabled" to enabled, "checked" to checked?.name, "selected" to selected,
    )

    public companion object {
        public fun fromMap(m: Map<String, Any?>): UiNode = UiNode(
            index = (m["index"] as Number?)?.toInt() ?: 0,
            id = m["id"] as String?,
            role = m["role"] as String?,
            name = m["name"] as String?,
            text = m["text"] as String?,
            x = (m["x"] as Number).toDouble(),
            y = (m["y"] as Number).toDouble(),
            width = (m["width"] as Number).toDouble(),
            height = (m["height"] as Number).toDouble(),
            focused = m["focused"] as Boolean? ?: false,
            enabled = m["enabled"] as Boolean? ?: true,
            checked = (m["checked"] as String?)?.let { Toggle.valueOf(it) },
            selected = m["selected"] as Boolean?,
        )
    }
}

/** A switch's or checkbox's state. */
public enum class Toggle { on, off, mixed }

/**
 * What to act on: by [id] (an automation id), by [role] and [name] (exact), by [text] (contained in the name or a
 * field's text), or by coordinates. [index] picks among several matches, counting from 0.
 */
public data class Target(
    val id: String? = null,
    val role: String? = null,
    val name: String? = null,
    val text: String? = null,
    val index: Int = 0,
    val x: Double? = null,
    val y: Double? = null,
) {
    public val isPoint: Boolean get() = x != null && y != null
    public val isEmpty: Boolean get() = id == null && role == null && name == null && text == null && !isPoint

    public fun pick(nodes: List<UiNode>): UiNode? = nodes.filter { e ->
        (id == null || e.id == id || e.id?.endsWith(":id/$id") == true) &&
            (role == null || e.role == role) &&
            (name == null || e.name == name) &&
            (text == null || e.says(text))
    }.getOrNull(index)

    public fun toMap(): Map<String, Any?> =
        mapOf("id" to id, "role" to role, "name" to name, "text" to text, "index" to index.takeIf { it > 0 }, "x" to x, "y" to y)
            .filterValues { it != null }

    override fun toString(): String = listOfNotNull(
        id?.let { "id=$it" }, role?.let { "role=$it" }, name?.let { "name=\"$it\"" }, text?.let { "text~\"$it\"" },
        index.takeIf { it > 0 }?.let { "index=$it" }, x?.let { "x=$it" }, y?.let { "y=$it" },
    ).joinToString(" ")

    public companion object {
        /** A target from a JSON object, or null when it names nothing. A plain string means `{ text: … }`. */
        public fun from(value: Any?): Target? {
            if (value is String) return Target(text = value)
            @Suppress("UNCHECKED_CAST")
            val m = value as? Map<String, Any?> ?: return null
            return Target(
                id = m["id"] as String?, role = m["role"] as String?, name = m["name"] as String?, text = m["text"] as String?,
                index = (m["index"] as Number?)?.toInt() ?: 0,
                x = (m["x"] as Number?)?.toDouble(), y = (m["y"] as Number?)?.toDouble(),
            ).takeUnless { it.isEmpty }
        }
    }
}

/** A failure the user can act on: no such element, nothing to go back to. Answered as a 4xx. */
public class ProbeException(message: String) : RuntimeException(message)

/** A tool this platform doesn't have. Answered as 501. */
public class UnsupportedTool(tool: Tool, platform: String, why: String) :
    RuntimeException("${tool.name} isn't available on $platform: $why")
