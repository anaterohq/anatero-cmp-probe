package com.anatero.cmp.probe

import com.anatero.cmp.probe.model.ProbeException
import com.anatero.cmp.probe.model.Target
import java.awt.Dialog
import java.awt.Frame
import java.awt.Window
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.swing.SwingUtilities

/**
 * Outside the app's Compose UI, on desktop: the app's AWT windows and Swing dialogs (a file chooser, an option pane),
 * read and driven through Java's accessibility. Compose's own popups and dialogs are part of the app, and native
 * windows the app doesn't own (the OS's dialogs) can't be reached.
 */
internal class SystemWindows {

    private class Element(val window: Window, val ctx: AccessibleContext, val role: String?, val name: String?, val text: String?)

    fun list(): List<Map<String, Any?>> = edt { windows().map(::info) }

    fun dump(): List<Map<String, Any?>> = edt {
        windows().map { w -> info(w) + ("elements" to elements(w).map { mapOf("role" to it.role, "name" to it.name, "text" to it.text) }) }
    }

    fun tap(target: Target) = edt {
        val e = find(target)
        val action = e.ctx.accessibleAction ?: throw ProbeException("${e.name ?: e.role} can't be pressed")
        action.doAccessibleAction(0)
    }

    fun setText(target: Target, text: String) = edt {
        val e = find(target)
        val editable = e.ctx.accessibleEditableText ?: throw ProbeException("${e.name ?: e.role} isn't a text field")
        editable.setTextContents(text)
    }

    fun waitFor(target: Target, timeoutMs: Long): Map<String, Any?> {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            edt { runCatching { find(target) }.getOrNull() }?.let { return mapOf("role" to it.role, "name" to it.name, "text" to it.text) }
            if (System.currentTimeMillis() >= end) throw ProbeException("No window outside the app shows $target")
            Thread.sleep(150)
        }
    }

    /** Presses the open dialog's default button (OK, Yes, Open), or its cancel button. */
    fun answerDialog(accept: Boolean) = edt {
        val dialog = windows().lastOrNull { it is Dialog } ?: throw ProbeException("No dialog is open")
        val buttons = elements(dialog).filter { it.role == AccessibleRole.PUSH_BUTTON.toDisplayString() }
        val words = if (accept) listOf("ok", "yes", "open", "save", "allow", "accept") else listOf("cancel", "no", "close", "deny")
        val button = buttons.firstOrNull { b -> words.any { b.name?.lowercase()?.startsWith(it) == true } }
            ?: if (accept) buttons.firstOrNull() else buttons.lastOrNull()
        if (button?.ctx?.accessibleAction != null) button.ctx.accessibleAction.doAccessibleAction(0)
        else if (!accept) dialog.dispose()
        else throw ProbeException("The dialog has no button to accept it")
    }

    /** The app's AWT windows that aren't Compose: Swing dialogs and frames. */
    private fun windows(): List<Window> = Window.getWindows().filter { it.isShowing && !drawsCompose(it) }

    private fun drawsCompose(c: java.awt.Component): Boolean =
        c.javaClass.name.let { it.startsWith("org.jetbrains.skiko.") || it.startsWith("androidx.compose.ui.awt.") } ||
            (c is java.awt.Container && c.components.any(::drawsCompose))

    private fun info(w: Window): Map<String, Any?> = mapOf(
        "title" to ((w as? Frame)?.title ?: (w as? Dialog)?.title),
        "kind" to if (w is Dialog) "dialog" else "window",
        "modal" to (w as? Dialog)?.isModal,
    )

    private fun elements(w: Window): List<Element> {
        val out = mutableListOf<Element>()
        fun walk(ctx: AccessibleContext) {
            val role = ctx.accessibleRole?.toDisplayString()
            val name = ctx.accessibleName
            val text = runCatching { ctx.accessibleEditableText?.let { it.getTextRange(0, it.charCount) } }.getOrNull()
            if (name != null || text != null) out += Element(w, ctx, role, name, text)
            for (i in 0 until ctx.accessibleChildrenCount) ctx.getAccessibleChild(i)?.accessibleContext?.let(::walk)
        }
        walk(w.accessibleContext)
        return out
    }

    private fun find(target: Target): Element {
        val all = windows().flatMap(::elements)
        return all.filter { e ->
            (target.role == null || e.role == target.role) &&
                (target.name == null || e.name == target.name) &&
                (target.text == null || e.name?.contains(target.text!!) == true || e.text?.contains(target.text!!) == true) &&
                (target.id == null || e.name == target.id)
        }.getOrNull(target.index) ?: throw ProbeException("No window outside the app shows $target")
    }

    private fun <T> edt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return result!!.getOrThrow()
    }
}
