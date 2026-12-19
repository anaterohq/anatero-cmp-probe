package com.anatero.cmp.probe

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.requireView
import androidx.compose.ui.platform.ViewRootForTest
import com.anatero.cmp.probe.model.ProbeException
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Reads and drives the app through Compose itself, in its own process, with no permission: the Compose view
 * [ProbeRoot] sits in is a [ViewRootForTest] with its semantics tree, and each popup, menu and dialog is a window of
 * its own with a Compose view inside, found through the window manager's views. Touches are `MotionEvent`s sent to
 * the window that shows the element, keys `KeyEvent`s to the focused window. Bounds and points are the screen's pixels.
 */
internal class AndroidDriver(private val host: ProbeHost) : ComposeDriver() {

    private val main = Handler(Looper.getMainLooper())

    override fun <T> ui(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val latch = CountDownLatch(1)
        var result: Result<T>? = null
        main.post {
            result = runCatching(block)
            latch.countDown()
        }
        if (!latch.await(30, TimeUnit.SECONDS)) throw ProbeException("The app's UI thread didn't answer in 30 s")
        return result!!.getOrThrow()
    }

    /** The Compose view [ProbeRoot] is in. Must run on the UI thread. */
    fun mainView(): View {
        val anchor = host.anchor as DelegatableNode? ?: throw ProbeException("ProbeRoot isn't in the app's UI. Wrap the app's content in ProbeRoot { … }")
        return anchor.requireView()
    }

    val context: Context get() = ui { mainView().context.applicationContext }

    /** The app's windows that are showing, bottom first: the activity, then each popup and dialog as it opened. Must run on the UI thread. */
    fun windows(): List<View> {
        val all = if (Build.VERSION.SDK_INT >= 29) WindowInspector.getGlobalWindowViews() else legacyWindowViews()
        val shown = all.filter { it.isAttachedToWindow && it.isShown && it.width > 0 && it.height > 0 }
        return shown.ifEmpty { listOf(mainView().rootView) }
    }

    /** How many Compose views are on screen: the screen's, plus one per open popup or dialog. */
    fun composeViewCount(): Int = ui { owners().size }

    override fun owners(): List<OwnerRef> = windows().flatMap { window ->
        val origin = window.screenOrigin()
        composeViews(window).map { OwnerRef(it.semanticsOwner, window, origin) }
    }

    override fun rootAt(at: Offset): Any = windows().lastOrNull { w ->
        val o = w.screenOrigin()
        at.x >= o.x && at.y >= o.y && at.x < o.x + w.width && at.y < o.y + w.height
    } ?: mainView().rootView

    // Input

    override fun tap(root: Any, at: Offset, times: Int) {
        repeat(times) {
            val down = SystemClock.uptimeMillis()
            touch(root, MotionEvent.ACTION_DOWN, at, down)
            Thread.sleep(TAP_MS)
            touch(root, MotionEvent.ACTION_UP, at, down)
            if (times > 1) Thread.sleep(60)
        }
    }

    override fun longPress(root: Any, at: Offset) {
        val down = SystemClock.uptimeMillis()
        touch(root, MotionEvent.ACTION_DOWN, at, down)
        Thread.sleep(LONG_PRESS_MS)
        touch(root, MotionEvent.ACTION_UP, at, down)
    }

    override fun drag(root: Any, from: Offset, to: Offset, steps: Int, durationMs: Long, holdMs: Long) {
        val down = SystemClock.uptimeMillis()
        touch(root, MotionEvent.ACTION_DOWN, from, down)
        if (holdMs > 0) Thread.sleep(holdMs)
        for (i in 1..steps) {
            touch(root, MotionEvent.ACTION_MOVE, from + (to - from) * (i.toFloat() / steps), down)
            Thread.sleep(durationMs / steps)
        }
        touch(root, MotionEvent.ACTION_UP, to, down)
    }

    /** One finger event at [at] (the screen's pixels) into [root]'s window, as the touchscreen would send it. */
    private fun touch(root: Any, action: Int, at: Offset, downTime: Long) = ui {
        val window = root as View
        val origin = window.screenOrigin()
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, at.x - origin.x, at.y - origin.y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            window.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    override fun sendKey(key: String) {
        val parts = key.split('+')
        val meta = parts.dropLast(1).fold(0) { m, mod ->
            m or when (mod.lowercase()) {
                "control", "ctrl" -> KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
                "shift" -> KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
                "alt" -> KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
                "meta", "command", "cmd" -> KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON
                else -> throw ProbeException("Unknown modifier $mod in $key")
            }
        }
        val name = parts.last()
        val code = KEYS[name.lowercase()]
            ?: (if (name.length == 1) KeyEvent.keyCodeFromString("KEYCODE_${name.uppercase()}").takeIf { it != KeyEvent.KEYCODE_UNKNOWN } else null)
            ?: throw ProbeException("Unknown key $name")
        val shift = if (name.length == 1 && name[0].isUpperCase()) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
        ui {
            val window = focusedWindow()
            val down = SystemClock.uptimeMillis()
            window.dispatchKeyEvent(KeyEvent(down, down, KeyEvent.ACTION_DOWN, code, 0, meta or shift, -1, 0, 0, InputDevice.SOURCE_KEYBOARD))
            window.dispatchKeyEvent(KeyEvent(down, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0, meta or shift, -1, 0, 0, InputDevice.SOURCE_KEYBOARD))
        }
    }

    /**
     * The system Back, as a person's reaches the app: to the focused window's `OnBackPressedDispatcher` (the activity's
     * or a dialog's), where Compose's `BackHandler` listens and predictive Back has its callbacks, so a dialog closes
     * first and with nothing to handle it the activity finishes. A popup has none: it takes Back as a key, as it would.
     * Apps may not inject input into the system (that takes INJECT_EVENTS), so this is the in-process way.
     */
    fun systemBack() = ui {
        val window = focusedWindow()
        val owner = window.getTag(androidx.activity.R.id.view_tree_on_back_pressed_dispatcher_owner) as? OnBackPressedDispatcherOwner
            ?: (mainView().context.activity() as? OnBackPressedDispatcherOwner)?.takeIf { window === mainView().rootView }
        if (owner != null) {
            owner.onBackPressedDispatcher.onBackPressed()
        } else {
            val now = SystemClock.uptimeMillis()
            window.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0))
            window.dispatchKeyEvent(KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0))
        }
    }

    fun showSoftKeyboard(found: Found): Boolean {
        requestFocus(found)
        ui {
            val view = composeViews(found.root as View).firstOrNull()?.view ?: mainView()
            view.context.getSystemService(InputMethodManager::class.java).showSoftInput(view, 0)
        }
        return waitForKeyboard(true)
    }

    fun hideSoftKeyboard(): Boolean {
        ui {
            val window = focusedWindow()
            window.context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(window.windowToken, 0)
        }
        return waitForKeyboard(false)
    }

    /** Whether the soft keyboard is up, or null where the system can't say (before Android 11). */
    fun keyboardShown(): Boolean? = if (Build.VERSION.SDK_INT >= 30) ui { focusedWindow().rootWindowInsets?.isVisible(WindowInsets.Type.ime()) } else null

    private fun waitForKeyboard(shown: Boolean): Boolean {
        val end = System.currentTimeMillis() + 2_000
        while (System.currentTimeMillis() < end) {
            val now = keyboardShown() ?: return shown
            if (now == shown) return now
            Thread.sleep(100)
        }
        return !shown
    }

    /**
     * The app's screen as a PNG: the activity's window through [PixelCopy], with each popup and dialog drawn over it
     * where the system can copy them too (Android 14 and later).
     */
    override fun screenshot(): ByteArray {
        val (activityWindow, others) = ui {
            val activity = mainView().context.activity() ?: throw ProbeException("ProbeRoot isn't in an activity, so there's no window to copy")
            activity.window to windows().filter { it !== activity.window.decorView }
        }
        val decor = activityWindow.decorView
        val base = copy(decor.width, decor.height) { bitmap, done, handler -> PixelCopy.request(activityWindow, bitmap, done, handler) }
        if (Build.VERSION.SDK_INT >= 34 && others.isNotEmpty()) {
            val canvas = Canvas(base)
            val origin = ui { decor.screenOrigin() }
            others.forEach { view ->
                val at = ui { view.screenOrigin() }
                runCatching {
                    val request = PixelCopy.Request.Builder.ofWindow(view).build()
                    val latch = CountDownLatch(1)
                    var result: PixelCopy.Result? = null
                    PixelCopy.request(request, { it.run() }) { r -> result = r; latch.countDown() }
                    latch.await(5, TimeUnit.SECONDS)
                    // The copy carries the window's surface insets (room for its shadow) on every side: center it on the window.
                    val size = ui { view.width to view.height }
                    result?.takeIf { it.status == PixelCopy.SUCCESS }?.bitmap?.let {
                        canvas.drawBitmap(it, at.x - origin.x + (size.first - it.width) / 2f, at.y - origin.y + (size.second - it.height) / 2f, null)
                    }
                }
            }
        }
        return ByteArrayOutputStream().also { base.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** Waits off the UI thread for a copy, its callback on a thread of its own, or the two would wait for each other. */
    private fun copy(width: Int, height: Int, request: (Bitmap, PixelCopy.OnPixelCopyFinishedListener, Handler) -> Unit): Bitmap {
        if (width <= 0 || height <= 0) throw ProbeException("The app's window has no size yet")
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1)
        var status = PixelCopy.ERROR_UNKNOWN
        request(bitmap, { s -> status = s; latch.countDown() }, copyHandler)
        if (!latch.await(5, TimeUnit.SECONDS)) throw ProbeException("The screenshot took more than 5 s")
        if (status != PixelCopy.SUCCESS) throw ProbeException("The system couldn't copy the window (PixelCopy status $status)")
        return bitmap
    }

    // Windows

    private fun focusedWindow(): View = windows().lastOrNull { it.hasWindowFocus() } ?: windows().last()

    private fun composeViews(view: View): List<ViewRootForTest> = when {
        view is ViewRootForTest -> listOf(view)
        view is ViewGroup && view.isShown -> (0 until view.childCount).flatMap { composeViews(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun View.screenOrigin(): Offset {
        val xy = IntArray(2)
        getLocationOnScreen(xy)
        return Offset(xy[0].toFloat(), xy[1].toFloat())
    }

    /** Android 9 has no public list of an app's windows: Espresso reads the same field. */
    @Suppress("UNCHECKED_CAST", "PrivateApi", "DiscouragedPrivateApi")
    private fun legacyWindowViews(): List<View> = runCatching {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val instance = global.getMethod("getInstance").invoke(null)
        (global.getDeclaredField("mViews").apply { isAccessible = true }.get(instance) as List<View>).toList()
    }.getOrDefault(emptyList())

    private companion object {
        const val TAP_MS = 50L

        val copyHandler: Handler by lazy { Handler(HandlerThread("probe-pixelcopy").apply { start() }.looper) }

        val KEYS = mapOf(
            "enter" to KeyEvent.KEYCODE_ENTER, "tab" to KeyEvent.KEYCODE_TAB, "escape" to KeyEvent.KEYCODE_ESCAPE,
            "backspace" to KeyEvent.KEYCODE_DEL, "delete" to KeyEvent.KEYCODE_FORWARD_DEL, "space" to KeyEvent.KEYCODE_SPACE,
            "arrowup" to KeyEvent.KEYCODE_DPAD_UP, "arrowdown" to KeyEvent.KEYCODE_DPAD_DOWN, "arrowleft" to KeyEvent.KEYCODE_DPAD_LEFT,
            "arrowright" to KeyEvent.KEYCODE_DPAD_RIGHT, "home" to KeyEvent.KEYCODE_MOVE_HOME, "end" to KeyEvent.KEYCODE_MOVE_END,
            "pageup" to KeyEvent.KEYCODE_PAGE_UP, "pagedown" to KeyEvent.KEYCODE_PAGE_DOWN,
        )
    }
}

internal tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
