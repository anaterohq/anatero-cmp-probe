package com.anatero.cmp.probe

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.anatero.cmp.probe.model.ProbeException
import com.anatero.cmp.probe.model.Target
import com.anatero.cmp.probe.model.Toggle
import com.anatero.cmp.probe.model.UiNode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val SETTING = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES

/**
 * Outside the app, on Android: permission dialogs, notifications, the launcher and other apps, read and driven through
 * [ProbeAccessibilityService], which ships only in `probe` (debug builds). Off until armed: arming writes the secure
 * setting that turns it on, which only adb (or a person in Settings) may do, so the CLI arms it with `--serial`.
 */
internal class SystemAccess {

    fun component(context: Context) = "${context.packageName}/${ProbeAccessibilityService::class.java.name}"

    fun connected(): ProbeAccessibilityService? = ProbeAccessibilityService.connected

    fun service(): ProbeAccessibilityService = ProbeAccessibilityService.connected
        ?: throw ProbeException("System access is off: run armSystemAccess first (with probe --serial <device>, which arms it through adb)")

    fun status(context: Context): Map<String, Any?> {
        val enabled = enabledServices(context)
        return mapOf(
            "platform" to "android",
            "armed" to (ProbeAccessibilityService.connected != null),
            "inSettings" to (component(context) in enabled),
            "service" to component(context),
            "reaches" to listOf("permission dialogs", "notifications", "the launcher", "other apps"),
            "arm" to "adb shell settings put secure $SETTING ${(enabled + component(context)).distinct().joinToString(":")}",
        )
    }

    /** Turns the service on or off, when the app may write secure settings (`pm grant … WRITE_SECURE_SETTINGS`); else says how. */
    fun arm(context: Context, on: Boolean): Map<String, Any?> {
        val mine = component(context)
        val now = enabledServices(context)
        val next = if (on) (now + mine).distinct() else now - mine
        try {
            Settings.Secure.putString(context.contentResolver, SETTING, next.joinToString(":"))
            if (on) Settings.Secure.putString(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, "1")
        } catch (e: SecurityException) {
            throw ProbeException(
                "The app can't change secure settings itself. Use probe --serial <device>, which ${if (on) "arms" else "disarms"} it through adb, " +
                    "or run: adb shell settings put secure $SETTING ${next.joinToString(":").ifEmpty { "\"\"" }}",
            )
        }
        val end = System.currentTimeMillis() + 5_000
        while ((ProbeAccessibilityService.connected != null) != on && System.currentTimeMillis() < end) Thread.sleep(100)
        return status(context)
    }

    private fun enabledServices(context: Context): List<String> =
        Settings.Secure.getString(context.contentResolver, SETTING).orEmpty().split(':').filter { it.isNotBlank() }
}

/**
 * The accessibility service behind probe's `system*` tools. Declared in `probe`'s manifest, so only debug builds
 * have it, and off until `armSystemAccess` turns it on. It reports nothing and listens to no event: it only answers.
 */
public class ProbeAccessibilityService : AccessibilityService() {

    private class Element(val node: UiNode, val info: AccessibilityNodeInfo, val window: String)

    override fun onServiceConnected() {
        connected = this
        android.util.Log.i("probe", "system access on")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (connected === this) connected = null
        android.util.Log.i("probe", "system access off")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (connected === this) connected = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}



    internal fun dump(): List<Map<String, Any?>> {
        val all = elements()
        return windows.map { w ->
            val title = title(w)
            mapOf(
                "title" to title, "package" to w.root?.packageName?.toString(), "type" to windowType(w.type), "focused" to w.isFocused,
                "elements" to all.filter { it.window == title }.map { it.node.toMap() },
            )
        }
    }

    internal fun waitFor(target: Target, timeoutMs: Long): UiNode = find(target, timeoutMs).node

    internal fun tap(target: Target) {
        val e = find(target, 5_000)
        var n: AccessibilityNodeInfo? = e.info
        while (n != null && !n.isClickable) n = n.parent
        if (n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
        if (!gestureTap(e.node.centerX.toFloat(), e.node.centerY.toFloat())) throw ProbeException("${e.node.label()} didn't take the tap")
    }

    internal fun setText(target: Target, text: String) {
        val e = find(target, 5_000)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!e.info.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) throw ProbeException("${e.node.label()} isn't a text field")
    }

    internal fun back() {
        performGlobalAction(GLOBAL_ACTION_BACK)
    }

    /** Presses the dialog's positive (or negative) button: a permission prompt's Allow or Don't allow, an alert's OK or Cancel. Returns its label. */
    internal fun answerDialog(accept: Boolean): String {
        val ids = if (accept) ACCEPT_IDS else DISMISS_IDS
        val words = if (accept) ACCEPT_WORDS else DISMISS_WORDS
        val all = elements().filter { it.node.role == "button" || it.info.isClickable }
        val button = ids.firstNotNullOfOrNull { id -> all.firstOrNull { it.node.id?.endsWith(":id/$id") == true } }
            ?: all.firstOrNull { e -> words.any { w -> e.node.name?.trim()?.equals(w, ignoreCase = true) == true } }
            ?: throw ProbeException("No dialog with a${if (accept) "n accept" else " dismiss"} button on screen. On screen: ${all.joinToString { it.node.label() }}")
        tap(Target(id = button.node.id, name = if (button.node.id == null) button.node.name else null))
        return button.node.label()
    }

    private fun find(target: Target, timeoutMs: Long): Element {
        val end = System.currentTimeMillis() + timeoutMs
        var last: List<Element>
        do {
            last = elements()
            if (target.isPoint) {
                return Element(UiNode(0, null, null, null, null, target.x!!, target.y!!, 1.0, 1.0, false, true, null, null), rootInActiveWindow ?: throw ProbeException("Nothing on screen"), "")
            }
            target.pick(last.map { it.node })?.let { picked -> return last.first { it.node.index == picked.index } }
            Thread.sleep(200)
        } while (System.currentTimeMillis() < end)
        throw ProbeException("Nothing outside the app matches $target. On screen: ${last.joinToString { it.node.label() }}")
    }

    /** Every element in every window on screen, the system's and other apps' included. */
    private fun elements(): List<Element> {
        val out = mutableListOf<Element>()
        val roots = windows.mapNotNull { w -> w.root?.let { it to title(w) } }.ifEmpty { listOfNotNull(rootInActiveWindow?.let { it to "active" }) }
        for ((root, title) in roots) {
            fun walk(n: AccessibilityNodeInfo) {
                element(n, out.size)?.let { out += Element(it, n, title) }
                for (i in 0 until n.childCount) n.getChild(i)?.let(::walk)
            }
            walk(root)
        }
        return out
    }

    private fun element(n: AccessibilityNodeInfo, index: Int): UiNode? {
        if (!n.isVisibleToUser) return null
        val b = Rect().also(n::getBoundsInScreen)
        if (b.width() <= 0 || b.height() <= 0) return null
        val cls = n.className?.toString().orEmpty()
        val role = when {
            n.isEditable || cls.endsWith("EditText") -> "textbox"
            cls.endsWith("Switch") -> "switch"
            cls.endsWith("CheckBox") || (n.isCheckable && !cls.endsWith("RadioButton")) -> "checkbox"
            cls.endsWith("RadioButton") -> "radio"
            cls.endsWith("Button") || n.isClickable -> "button"
            cls.endsWith("ImageView") -> "img"
            Build.VERSION.SDK_INT >= 28 && n.isHeading -> "heading"
            else -> null
        }
        val id = n.viewIdResourceName
        val description = n.contentDescription?.toString()
        val text = n.text?.toString()
        val name = description ?: if (role != "textbox") text ?: if (role != null) childText(n) else null else null
        if (id == null && role == null && name == null) return null
        return UiNode(
            index = index, id = id, role = role, name = name, text = if (role == "textbox") text else null,
            x = b.left.toDouble(), y = b.top.toDouble(), width = b.width().toDouble(), height = b.height().toDouble(),
            focused = n.isFocused, enabled = n.isEnabled,
            checked = if (n.isCheckable) (if (n.isChecked) Toggle.on else Toggle.off) else null,
            selected = n.isSelected.takeIf { it },
        )
    }

    private fun childText(n: AccessibilityNodeInfo): String? = (0 until n.childCount).mapNotNull { i ->
        n.getChild(i)?.let { c -> c.text?.toString() ?: c.contentDescription?.toString() ?: childText(c) }
    }.joinToString(" ").ifBlank { null }

    private fun gestureTap(x: Float, y: Float): Boolean {
        val stroke = GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0, 50)
        val latch = CountDownLatch(1)
        var done = false
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { done = true; latch.countDown() }
            override fun onCancelled(gestureDescription: GestureDescription?) { latch.countDown() }
        }, null)
        latch.await(3, TimeUnit.SECONDS)
        return done
    }

    private fun title(w: android.view.accessibility.AccessibilityWindowInfo) = w.title?.toString() ?: "${windowType(w.type)} ${w.id}"

    private fun windowType(type: Int) = when (type) {
        android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION -> "application"
        android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM -> "system"
        android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "keyboard"
        android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "overlay"
        android.view.accessibility.AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "divider"
        else -> "window"
    }

    internal companion object {
        /** The service Android started and connected, if any: Android makes it, so probe can only find it here. */
        @Volatile
        var connected: ProbeAccessibilityService? = null

        // Permission prompts (Android 10 and later), then a standard alert's buttons.
        private val ACCEPT_IDS = listOf("permission_allow_button", "permission_allow_foreground_only_button", "permission_allow_one_time_button", "button1")
        private val DISMISS_IDS = listOf("permission_deny_button", "permission_deny_and_dont_ask_again_button", "button2")
        private val ACCEPT_WORDS = listOf("Allow", "While using the app", "Only this time", "OK", "Accept", "Yes", "Continue")
        private val DISMISS_WORDS = listOf("Don't allow", "Don’t allow", "Deny", "Cancel", "No", "Not now")
    }
}
