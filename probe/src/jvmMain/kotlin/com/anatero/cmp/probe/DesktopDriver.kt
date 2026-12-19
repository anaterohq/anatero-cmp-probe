package com.anatero.cmp.probe

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.PlatformRootForTest
import androidx.compose.ui.semantics.SemanticsOwner
import com.anatero.cmp.probe.model.ProbeException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.awt.event.InputEvent
import java.awt.event.KeyEvent.CHAR_UNDEFINED
import java.awt.event.KeyEvent.KEY_PRESSED
import java.awt.event.KeyEvent.KEY_RELEASED
import java.awt.event.KeyEvent.KEY_TYPED
import java.awt.event.KeyEvent.VK_UNDEFINED

/**
 * Reads and drives the app through Compose itself, from the node [ProbeRoot] places in its UI. It reaches Compose's
 * roots (the screen, and each popup, menu and dialog), the same entry points Compose's own UI tests use: the semantics
 * tree, with test tags, states and actions, and pointer and key input. Nothing depends on the window system, so it
 * works in a standard Compose window and in Nucleus alike. Every call runs on the app's UI thread.
 *
 * Bounds and points are in the window's pixels, as the semantics tree gives them.
 */
@OptIn(InternalComposeUiApi::class)
internal class DesktopDriver(private val host: ProbeHost) : ComposeDriver() {

    override fun <T> ui(block: () -> T): T = suspending { block() }

    private fun <T> suspending(block: suspend () -> T): T {
        val scope = host.scope ?: throw ProbeException("ProbeRoot isn't in the app's UI. Wrap the app's content in ProbeRoot { … }")
        return runBlocking { withTimeout(30_000) { withContext(scope.coroutineContext) { block() } } }
    }

    /** How many Compose roots are on screen: the screen, plus one per open popup or dialog. */
    fun rootCount(): Int = ui { roots().size }

    /** How probe reaches popups here, for appInfo: what to look at when one doesn't show. */
    fun rootsDiagnosis(): String = ui {
        val context = platformContext()
        "host=${context?.javaClass?.name}, root listener=${context?.rootForTestListener != null}, semantics owners=${1 + popupOwners(roots().first()).size}"
    }

    override fun rootAt(at: Offset): Any = roots().last()

    override fun owners(): List<OwnerRef> {
        val roots = roots()
        val owners = LinkedHashMap<SemanticsOwner, PlatformRootForTest>()
        roots.forEach { owners[it.semanticsOwner] = it }
        // Hosts that don't list their roots (Nucleus) still tell accessibility about every semantics owner, popups
        // included: input to those goes through the main root, which hands it to the top layer, as a click would.
        popupOwners(roots.first()).forEach { if (it !in owners) owners[it] = roots.first() }
        return owners.map { (owner, root) -> OwnerRef(owner, root) }
    }

    // Input

    override fun tap(root: Any, at: Offset, times: Int) {
        root as PlatformRootForTest
        repeat(times) {
            ui {
                root.move(at)
                root.press(at)
                root.release(at)
            }
            if (times > 1) Thread.sleep(60)
        }
    }

    override fun longPress(root: Any, at: Offset) {
        root as PlatformRootForTest
        ui { root.move(at); root.press(at) }
        Thread.sleep(LONG_PRESS_MS)
        ui { root.release(at) }
    }

    override fun drag(root: Any, from: Offset, to: Offset, steps: Int, durationMs: Long, holdMs: Long) {
        root as PlatformRootForTest
        ui { root.move(from); root.press(from) }
        if (holdMs > 0) Thread.sleep(holdMs)
        for (i in 1..steps) {
            val p = from + (to - from) * (i.toFloat() / steps)
            ui { root.sendPointerEvent(PointerEventType.Move, p, buttons = PRIMARY_DOWN) }
            Thread.sleep(durationMs / steps)
        }
        ui { root.release(to) }
    }

    /**
     * Presses a key by name (`Enter`, `Tab`, `Escape`, `ArrowDown`, `a`, `Control+A`). Enter on a focused text field
     * runs its keyboard action (Done, Go, Search), as a phone's keyboard would.
     */
    override fun sendKey(key: String) = ui {
        val parts = key.split('+')
        val modifiers = parts.dropLast(1).fold(0) { m, mod ->
            m or when (mod.lowercase()) {
                "control", "ctrl" -> InputEvent.CTRL_DOWN_MASK
                "shift" -> InputEvent.SHIFT_DOWN_MASK
                "alt" -> InputEvent.ALT_DOWN_MASK
                "meta", "command", "cmd" -> InputEvent.META_DOWN_MASK
                else -> throw ProbeException("Unknown modifier $mod in $key")
            }
        }
        val name = parts.last()
        val code = KEYS[name.lowercase()] ?: if (name.length == 1) java.awt.event.KeyEvent.getExtendedKeyCodeForChar(name[0].code) else throw ProbeException("Unknown key $name")
        val char = if (name.length == 1 && modifiers and InputEvent.CTRL_DOWN_MASK == 0) name[0] else CHAR_UNDEFINED
        val root = roots().last()
        val source = java.awt.Label()
        val now = System.currentTimeMillis()
        // Compose turns AWT key events into its own with an internal function: the same one its windows use.
        fun send(id: Int, keyCode: Int) {
            val awt = java.awt.event.KeyEvent(source, id, now, modifiers, keyCode, char)
            root.sendKeyEvent(KeyEvent(TO_COMPOSE_EVENT.invoke(null, awt)!!))
        }
        send(KEY_PRESSED, code)
        if (char != CHAR_UNDEFINED) send(KEY_TYPED, VK_UNDEFINED)
        send(KEY_RELEASED, code)
    }

    /**
     * The app's screen as a PNG, drawn from [ProbeRoot]'s layer, so it doesn't depend on the window system. Popups are
     * drawn by their own roots, so they're not in it.
     */
    override fun screenshot(): ByteArray = suspending {
        val layer = host.layer ?: throw ProbeException("ProbeRoot isn't in the app's UI")
        val bitmap = layer.toImageBitmap().asSkiaBitmap()
        Image.makeFromBitmap(bitmap).encodeToData(EncodedImageFormat.PNG)?.bytes ?: throw ProbeException("Couldn't encode the screenshot")
    }

    // A mouse with its primary button, as a person clicks: text fields and some gestures check the button.
    private fun PlatformRootForTest.move(at: Offset) = sendPointerEvent(PointerEventType.Move, at, type = PointerType.Mouse)
    private fun PlatformRootForTest.press(at: Offset) =
        sendPointerEvent(PointerEventType.Press, at, type = PointerType.Mouse, buttons = PRIMARY_DOWN, button = PointerButton.Primary)
    private fun PlatformRootForTest.release(at: Offset) =
        sendPointerEvent(PointerEventType.Release, at, type = PointerType.Mouse, buttons = PointerButtons(), button = PointerButton.Primary)

    // Reading

    /** Compose's roots: the screen's, then each popup's. Must run on the UI thread. */
    private fun roots(): List<PlatformRootForTest> {
        val anchor = host.anchor as DelegatableNode? ?: throw ProbeException("ProbeRoot isn't in the app's UI")
        val owner = REQUIRE_OWNER.invoke(null, anchor)
        val main = GET_ROOT_FOR_TEST.invoke(owner) as PlatformRootForTest
        // The scene's listener keeps every root it has made, popups included. Its field is private: read it, or settle for the screen.
        val all = runCatching {
            val rootNodeOwner = owner.javaClass.getDeclaredField("this$0").apply { isAccessible = true }.get(owner)
            val context = rootNodeOwner.javaClass.getDeclaredField("platformContext").apply { isAccessible = true }.get(rootNodeOwner) as PlatformContext
            val listener = context.rootForTestListener ?: return@runCatching null
            @Suppress("UNCHECKED_CAST")
            (listener.javaClass.getDeclaredField("roots").apply { isAccessible = true }.get(listener) as Set<PlatformRootForTest>).toList()
        }.getOrNull()
        return if (all.isNullOrEmpty()) listOf(main) else listOf(main) + all.filter { it !== main }
    }

    /** Every `SemanticsOwner` the host's accessibility listener keeps, wherever it keeps them. */
    private fun popupOwners(main: PlatformRootForTest): List<SemanticsOwner> = runCatching {
        val listener = platformContext() ?: return@runCatching emptyList()
        val found = LinkedHashSet<SemanticsOwner>()
        val seen = java.util.IdentityHashMap<Any, Boolean>()
        fun search(o: Any?, depth: Int) {
            if (o == null || depth > 9 || seen.put(o, true) != null) return
            when (o) {
                is SemanticsOwner -> { found += o; return }
                is Map<*, *> -> { o.keys.forEach { search(it, depth + 1) }; o.values.forEach { search(it, depth + 1) }; return }
                is Iterable<*> -> { o.forEach { search(it, depth + 1) }; return }
                is Array<*> -> { o.forEach { search(it, depth + 1) }; return }
            }
            val name = o.javaClass.name
            if (name.startsWith("java.") || name.startsWith("kotlin.") || name.startsWith("kotlinx.") || name.startsWith("org.jetbrains.skia") ||
                name.startsWith("androidx.compose.runtime.") || name.startsWith("androidx.compose.ui.text.") || name.startsWith("androidx.compose.ui.graphics.")) return
            var c: Class<*>? = o.javaClass
            while (c != null && c != Any::class.java) {
                c.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }.forEach { f ->
                    runCatching { f.isAccessible = true; search(f.get(o), depth + 1) }
                }
                c = c.superclass
            }
        }
        search(listener, 0)
        found.filter { it !== main.semanticsOwner }
    }.getOrDefault(emptyList())

    private fun platformContext(): PlatformContext? = runCatching {
        val owner = REQUIRE_OWNER.invoke(null, host.anchor as DelegatableNode)
        val rootNodeOwner = owner.javaClass.getDeclaredField("this$0").apply { isAccessible = true }.get(owner)
        rootNodeOwner.javaClass.getDeclaredField("platformContext").apply { isAccessible = true }.get(rootNodeOwner) as PlatformContext
    }.getOrNull()

    private companion object {

        // Compose's own way from a node to its root: public in the bytecode, internal in Kotlin.
        private val REQUIRE_OWNER = Class.forName("androidx.compose.ui.node.DelegatableNodeKt").getMethod("requireOwner", DelegatableNode::class.java)
        private val GET_ROOT_FOR_TEST = Class.forName("androidx.compose.ui.node.Owner").getMethod("getRootForTest")
        private val TO_COMPOSE_EVENT = Class.forName("androidx.compose.ui.input.key.KeyEvent_desktopKt").getMethod("toComposeEvent", java.awt.event.KeyEvent::class.java)

        private val PRIMARY_DOWN = PointerButtons(isPrimaryPressed = true)

        private val KEYS = mapOf(
            "enter" to java.awt.event.KeyEvent.VK_ENTER, "tab" to java.awt.event.KeyEvent.VK_TAB, "escape" to java.awt.event.KeyEvent.VK_ESCAPE,
            "backspace" to java.awt.event.KeyEvent.VK_BACK_SPACE, "delete" to java.awt.event.KeyEvent.VK_DELETE, "space" to java.awt.event.KeyEvent.VK_SPACE,
            "arrowup" to java.awt.event.KeyEvent.VK_UP, "arrowdown" to java.awt.event.KeyEvent.VK_DOWN, "arrowleft" to java.awt.event.KeyEvent.VK_LEFT,
            "arrowright" to java.awt.event.KeyEvent.VK_RIGHT, "home" to java.awt.event.KeyEvent.VK_HOME, "end" to java.awt.event.KeyEvent.VK_END,
            "pageup" to java.awt.event.KeyEvent.VK_PAGE_UP, "pagedown" to java.awt.event.KeyEvent.VK_PAGE_DOWN,
        )
    }
}
