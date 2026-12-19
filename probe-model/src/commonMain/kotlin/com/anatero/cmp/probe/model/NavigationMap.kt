package com.anatero.cmp.probe.model

/** A place in the app, as the app declares it: its [screen] name, its web [address] pattern, and whether it needs sign-in. */
public data class Screen(val screen: String, val address: String? = null, val signIn: Boolean = false) {
    public fun toMap(): Map<String, Any?> = mapOf("screen" to screen, "address" to address, "signIn" to signIn)

    public companion object {
        public fun fromMap(m: Map<String, Any?>): Screen =
            Screen(m["screen"] as String, m["address"] as String?, m["signIn"] as Boolean? ?: false)
    }
}

/** A screen on the back stack: its name, and its address with the arguments filled in. */
public data class Route(val screen: String, val address: String? = null) {
    public fun toMap(): Map<String, Any?> = mapOf("screen" to screen, "address" to address)

    public companion object {
        public fun fromMap(m: Map<String, Any?>): Route = Route(m["screen"] as String, m["address"] as String?)
    }
}

/**
 * The navigation map, built while probe drives the app: every screen the app declares, the actions seen on each one
 * (automation ids of elements that can be tapped), and where each action led, the times it was tapped.
 *
 * It only knows what happened: an action never tapped has no destination yet. Running the flows fills it in.
 */
public class NavigationMapRecorder {
    private val declared = linkedMapOf<String, Screen>()
    private val actions = linkedMapOf<String, LinkedHashSet<String>>()
    private val leads = linkedMapOf<Pair<String, String>, LinkedHashSet<String>>()

    /** The screens the app declared (`Probe.reportScreens`). */
    public fun declare(screens: List<Screen>) {
        screens.forEach { declared[it.screen] = it }
    }

    /** Elements that can be acted on, seen on [screen]. */
    public fun seen(screen: String, nodes: List<UiNode>) {
        val ids = nodes.filter { it.isAction() }.map { it.id!! }
        if (ids.isNotEmpty()) actions.getOrPut(screen) { LinkedHashSet() }.addAll(ids)
    }

    /** [action] on [from] was tapped and the app showed [to] afterwards (the same screen when nothing moved). */
    public fun led(from: String, action: String, to: String) {
        actions.getOrPut(from) { LinkedHashSet() }.add(action)
        leads.getOrPut(from to action) { LinkedHashSet() }.add(to)
    }

    public fun toMap(): Map<String, Any?> {
        val names = LinkedHashSet<String>().apply { addAll(declared.keys); addAll(actions.keys) }
        return mapOf(
            "screens" to names.map { name ->
                val s = declared[name]
                mapOf(
                    "screen" to name,
                    "address" to s?.address,
                    "signIn" to (s?.signIn ?: false),
                    "visited" to (name in actions),
                    "actions" to actions[name].orEmpty().map { id ->
                        mapOf("id" to id, "leadsTo" to leads[name to id]?.toList())
                    },
                )
            },
        )
    }
}

private val ACTIONABLE = setOf("button", "link", "checkbox", "switch", "radio", "tab", "menuitem", "textbox", "combobox", "option", "push button", "check box", "toggle button", "radio button", "page tab", "menu item", "text")
private val SUFFIXES = listOf("_button", "_text_field", "_tab", "_switch", "_checkbox", "_link", "_item", "_row", "_chip")

/**
 * Whether this element is one of the navigation map's actions: enabled, with an automation id, and either a role a
 * person acts on or an id that names one (`_button`, `_row`, `_chip`...). An element with no id is never counted.
 */
public fun UiNode.isAction(): Boolean =
    id != null && enabled && (role in ACTIONABLE || SUFFIXES.any { id.endsWith(it) })

/** One analytics event the app logged, and whether its analytics sent it (false: dropped, for example without consent). */
public data class LoggedEvent(val name: String, val params: Map<String, Any?>, val sent: Boolean, val atMillis: Long) {
    public fun toMap(): Map<String, Any?> = mapOf("name" to name, "params" to params, "sent" to sent, "atMillis" to atMillis)

    public companion object {
        /** The name analytics libraries send screen views under, and the property holding the screen. */
        public const val SCREEN_VIEW: String = "screen_view"
        public const val SCREEN_NAME: String = "screen_name"

        @Suppress("UNCHECKED_CAST")
        public fun fromMap(m: Map<String, Any?>): LoggedEvent = LoggedEvent(
            m["name"] as String, m["params"] as Map<String, Any?>? ?: emptyMap(),
            m["sent"] as Boolean? ?: false, (m["atMillis"] as Number?)?.toLong() ?: 0,
        )
    }
}
