package com.anatero.cmp.probe

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import com.anatero.cmp.probe.model.ProbeException
import com.anatero.cmp.probe.model.Target
import com.anatero.cmp.probe.model.Toggle
import com.anatero.cmp.probe.model.UiNode

/** An element on screen: what probe reports, the semantics node behind it, and the root that input for it goes through. */
internal class Found(val node: UiNode, val semantics: SemanticsNode, val root: Any)

/** One semantics tree to read: its [owner], the [root] input goes through, and where its window sits ([offset]). */
internal class OwnerRef(val owner: SemanticsOwner, val root: Any, val offset: Offset = Offset.Zero)

/**
 * What desktop and Android share: reading Compose's semantics trees into probe's elements, finding a target, and the
 * semantics actions (set text, focus, scroll). Each platform says where the trees are and how input reaches them.
 * Bounds and points are in one frame per platform: the window's pixels on desktop, the screen's on Android.
 */
internal abstract class ComposeDriver {

    /** Runs [block] on the app's UI thread, and waits for it. */
    abstract fun <T> ui(block: () -> T): T

    /** Every semantics tree on screen, the main one first, then popups and dialogs in the order they opened. Runs on the UI thread. */
    protected abstract fun owners(): List<OwnerRef>

    /** The root input goes through for a bare point, with no element under it. Runs on the UI thread. */
    protected abstract fun rootAt(at: Offset): Any

    abstract fun tap(root: Any, at: Offset, times: Int = 1)
    abstract fun longPress(root: Any, at: Offset)

    /** Presses at [from], moves to [to] in [steps] over [durationMs], after holding [holdMs], and releases. */
    abstract fun drag(root: Any, from: Offset, to: Offset, steps: Int, durationMs: Long, holdMs: Long = 0)

    /** Presses a key by name: `Enter`, `Tab`, `Escape`, `ArrowDown`, `a`, `Control+A`. */
    protected abstract fun sendKey(key: String)

    abstract fun screenshot(): ByteArray

    /** Every element on screen. */
    fun tree(): List<UiNode> = ui { read() }.map { it.node }

    fun find(target: Target, timeoutMs: Long): Found {
        val end = System.currentTimeMillis() + timeoutMs
        var last: List<Found>
        do {
            last = ui { read() }
            target.pick(last.map { it.node })?.let { picked -> return last.first { it.node.index == picked.index } }
            Thread.sleep(150)
        } while (System.currentTimeMillis() < end)
        throw ProbeException("No element matches $target. On screen: ${last.joinToString { it.node.label() }}")
    }

    /**
     * Finds [target] to act on it, as a person would: when it isn't on screen, scrolls the screen's largest scrollable
     * element down, then up, until it shows. Compose neither places nor, in a lazy list, composes what's out of view,
     * so an element below the fold isn't in the tree until then.
     */
    fun reach(target: Target): Found {
        runCatching { return find(target, REACH_WAIT_MS) }
        for (down in listOf(true, false)) {
            repeat(MAX_SCROLLS) {
                if (!ui { scrollPage(down) }) return@repeat
                Thread.sleep(SCROLL_SETTLE_MS)
                ui { read() }.let { now -> target.pick(now.map { it.node })?.let { picked -> return now.first { it.node.index == picked.index } } }
            }
        }
        return find(target, DEFAULT_TIMEOUT_MS)
    }

    /** Scrolls the largest scrollable element by most of its height. False when there's none, or it can't move further. */
    private fun scrollPage(down: Boolean): Boolean {
        val container = read(includeContainers = true)
            .filter { it.semantics.config.getOrNull(SemanticsActions.ScrollBy) != null && it.semantics.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }
            .maxByOrNull { it.node.width * it.node.height } ?: return false
        val range = container.semantics.config[SemanticsProperties.VerticalScrollAxisRange]
        val at = range.value()
        if (down && at >= range.maxValue()) return false
        if (!down && at <= 0f) return false
        val by = container.node.height.toFloat() * 0.8f
        container.semantics.config[SemanticsActions.ScrollBy].action!!(0f, if (down) by else -by)
        return true
    }

    /** Where to touch [target], and through which root: the one showing it, or the one under a bare point. */
    fun aim(target: Target): Pair<Any, Offset> =
        if (target.isPoint) Offset(target.x!!.toFloat(), target.y!!.toFloat()).let { at -> ui { rootAt(at) } to at }
        else settled(target, reach(target)).let { it.root to Offset(it.node.centerX.toFloat(), it.node.centerY.toFloat()) }

    /**
     * [found] once it stops moving: a dialog or popup that just opened is still being placed, and a touch in its first
     * frames lands outside it, which closes it. The same bounds over three reads in a row, for up to two seconds.
     */
    private fun settled(target: Target, found: Found): Found {
        var last = found
        var still = 0
        val end = System.currentTimeMillis() + SETTLE_MAX_MS
        while (System.currentTimeMillis() < end) {
            Thread.sleep(STABLE_MS)
            val now = ui { read() }.let { all -> target.pick(all.map { it.node })?.let { p -> all.first { it.node.index == p.index } } } ?: return last
            val same = now.node.x == last.node.x && now.node.y == last.node.y && now.node.width == last.node.width && now.node.height == last.node.height && now.root === last.root
            still = if (same) still + 1 else 0
            last = now
            if (still >= STABLE_READS) return now
        }
        return last
    }

    /** Scrolls the smallest scrollable element under [at] (or the largest on screen) by [dy] pixels, through its scroll action. */
    fun scroll(at: Offset, dy: Float) = ui {
        val scrollables = read(includeContainers = true).filter { it.semantics.config.getOrNull(SemanticsActions.ScrollBy) != null }
        val target = scrollables.filter { it.contains(at) }.minByOrNull { it.node.width * it.node.height }
            ?: scrollables.maxByOrNull { it.node.width * it.node.height }
            ?: throw ProbeException("Nothing on screen scrolls")
        target.semantics.config.getOrNull(SemanticsActions.ScrollBy)!!.action!!(0f, dy)
    }

    fun setText(found: Found, text: String) = ui {
        val config = found.semantics.config
        config.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke()
        val set = config.getOrNull(SemanticsActions.SetText)?.action ?: throw ProbeException("${found.node.label()} isn't a text field")
        set(AnnotatedString(text))
    }

    fun requestFocus(found: Found) = ui {
        found.semantics.config.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke()
            ?: throw ProbeException("${found.node.label()} can't take the focus")
    }

    /** Presses a key. Enter on a focused text field runs its keyboard action (Done, Go, Search), as a phone's keyboard would. */
    fun pressKey(key: String) {
        val ranAction = ui {
            val field = read().firstOrNull { it.node.focused && it.semantics.config.getOrNull(SemanticsActions.OnImeAction) != null }
            if (key.equals("Enter", ignoreCase = true) && field != null) {
                field.semantics.config.getOrNull(SemanticsActions.OnImeAction)!!.action!!.invoke()
                true
            } else {
                false
            }
        }
        if (!ranAction) sendKey(key)
    }

    // Reading

    /** Every element, each tree in turn. Must run on the UI thread. */
    protected fun read(includeContainers: Boolean = false): List<Found> {
        val out = mutableListOf<Found>()
        for (ref in owners()) {
            fun walk(n: SemanticsNode) {
                element(n, ref, out.size, includeContainers)?.let(out::add)
                n.children.forEach(::walk)
            }
            walk(ref.owner.unmergedRootSemanticsNode)
        }
        return out
    }

    private fun element(n: SemanticsNode, ref: OwnerRef, index: Int, includeContainers: Boolean): Found? {
        val config = n.config
        if (config.getOrNull(SemanticsProperties.InvisibleToUser) != null) return null
        val b = n.boundsInWindow.translate(ref.offset)
        if (b.width <= 0f || b.height <= 0f) return null
        val tag = config.getOrNull(SemanticsProperties.TestTag)
        val editable = config.getOrNull(SemanticsProperties.EditableText)
        val password = config.getOrNull(SemanticsProperties.Password) != null
        val description = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
        val texts = config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
        val clickable = config.getOrNull(SemanticsActions.OnClick) != null
        val toggle = config.getOrNull(SemanticsProperties.ToggleableState)
        val heading = config.getOrNull(SemanticsProperties.Heading) != null
        val role = when (config.getOrNull(SemanticsProperties.Role)) {
            Role.Button -> "button"
            Role.Checkbox -> "checkbox"
            Role.Switch -> "switch"
            Role.RadioButton -> "radio"
            Role.Tab -> "tab"
            Role.Image -> "img"
            Role.DropdownList -> "combobox"
            else -> when {
                editable != null -> "textbox"
                toggle != null -> "checkbox"
                clickable -> "button"
                heading -> "heading"
                else -> null
            }
        }
        // A button's label is its children's text: merge it in, as a screen reader would.
        val name = description ?: if (editable == null) texts ?: if (role != null) childText(n) else null else null
        val text = editable?.text?.let { if (password) "•".repeat(it.length) else it }
        if (tag == null && role == null && name == null && !(includeContainers && config.getOrNull(SemanticsActions.ScrollBy) != null)) return null
        // Text inside a button is already the button's name.
        if (tag == null && role == null && !includeContainers && hasActionableAncestor(n)) return null
        return Found(
            UiNode(
                index = index, id = tag, role = role, name = name, text = text,
                x = b.left.toDouble(), y = b.top.toDouble(), width = b.width.toDouble(), height = b.height.toDouble(),
                focused = config.getOrNull(SemanticsProperties.Focused) == true,
                enabled = config.getOrNull(SemanticsProperties.Disabled) == null,
                checked = when (toggle) {
                    ToggleableState.On -> Toggle.on
                    ToggleableState.Off -> Toggle.off
                    ToggleableState.Indeterminate -> Toggle.mixed
                    null -> null
                },
                selected = config.getOrNull(SemanticsProperties.Selected),
            ),
            n, ref.root,
        )
    }

    private fun childText(n: SemanticsNode): String? =
        n.children.mapNotNull { c ->
            c.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
                ?: c.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
                ?: childText(c)
        }
            .joinToString(" ").ifBlank { null }

    private fun hasActionableAncestor(n: SemanticsNode): Boolean {
        var p = n.parent
        while (p != null) {
            if (p.config.getOrNull(SemanticsActions.OnClick) != null || p.config.getOrNull(SemanticsProperties.TestTag) != null) return true
            p = p.parent
        }
        return false
    }

    private fun Found.contains(p: Offset) = p.x >= node.x && p.x <= node.x + node.width && p.y >= node.y && p.y <= node.y + node.height

    companion object {
        const val DEFAULT_TIMEOUT_MS = 5_000L
        const val LONG_PRESS_MS = 600L
        private const val REACH_WAIT_MS = 1_500L
        private const val MAX_SCROLLS = 15
        private const val SCROLL_SETTLE_MS = 250L
        private const val STABLE_MS = 100L
        private const val SETTLE_MAX_MS = 2_000L
        private const val STABLE_READS = 2
    }
}
