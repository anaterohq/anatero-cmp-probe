package com.anatero.cmp.probe.cli

import com.anatero.cmp.probe.model.LoggedEvent
import com.anatero.cmp.probe.model.NavigationMapRecorder
import com.anatero.cmp.probe.model.ProbeException
import com.anatero.cmp.probe.model.Route
import com.anatero.cmp.probe.model.Screen
import com.anatero.cmp.probe.model.Target
import com.anatero.cmp.probe.model.Toggle
import com.anatero.cmp.probe.model.Tool
import com.anatero.cmp.probe.model.UiNode
import com.anatero.cmp.probe.model.expectedFields
import com.anatero.cmp.probe.model.parseJson
import com.anatero.cmp.probe.model.waitForState
import com.anatero.cmp.probe.model.writeJson
import com.microsoft.playwright.Browser
import com.microsoft.playwright.BrowserContext
import com.microsoft.playwright.BrowserType
import com.microsoft.playwright.Dialog
import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.Playwright
import com.microsoft.playwright.options.AriaRole
import com.microsoft.playwright.options.Cookie
import com.microsoft.playwright.options.SameSiteAttribute
import com.microsoft.playwright.options.ScreenshotType
import java.net.URI
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedDeque

/**
 * Drives a web app in Chromium, and answers every probe tool for it: a Compose Multiplatform app, or any DOM app
 * (React first) with `@anatero/probe-web`.
 *
 * - **The screen:** Compose for web draws on one canvas, but with the browser's accessibility switched on it also builds
 *   an invisible tree of elements (`#cmp_a11y_root`), one per semantics node, with role, label, states and position.
 *   Input goes to the canvas as real mouse and key events at an element's position.
 * - **DOM apps:** when the page's registry says `toolkit: "dom"` (`@anatero/probe-web`), or with [dom], probe reads the
 *   page's own elements instead: roles from the tags and ARIA, names from labels and text, `data-testid` as ids. Input
 *   is the same real mouse and key events, after scrolling the element into view.
 * - **What the app reports:** a debug build with `com.anatero.cmp:probe` writes `globalThis.__anateroProbe`: its
 *   screens, the back stack, analytics events, and each automation id's bounds, which are matched to the elements.
 *   Without it, probe still reads and drives the screen, without ids, routes or events.
 * - **Outside the app:** other pages and popups (a sign-in provider, a payment page) are read and driven as normal web
 *   pages, and the browser's dialogs are answered once `armSystemAccess` asks to catch them.
 */
class WebDriver(
    private val baseUrl: String,
    locale: String = "en-US",
    width: Int = 1280,
    height: Int = 800,
    headed: Boolean = false,
    videoDir: Path? = null,
    /** Reads the page's DOM even without `@anatero/probe-web` in it. */
    private val dom: Boolean = false,
    /**
     * Chromium's `--host-resolver-rules`, such as `MAP * ~NOTFOUND, EXCLUDE localhost`: the run reaches only the hosts
     * it needs, so the app's analytics and other third parties never see a test session.
     */
    hostRules: String? = null,
) : AutoCloseable {
    private val playwright = Playwright.create()
    private val browser: Browser = playwright.chromium().launch(
        BrowserType.LaunchOptions()
            .setHeadless(!headed)
            // Without it Compose doesn't build its accessibility tree, and there is nothing to read.
            .setArgs(listOfNotNull("--force-renderer-accessibility", "--lang=$locale", hostRules?.let { "--host-resolver-rules=$it" })),
    )
    private val context: BrowserContext = browser.newContext(
        Browser.NewContextOptions()
            .setViewportSize(width, height)
            // Compose reads the locale at startup and fails on the empty one headless Chromium can report.
            .setLocale(locale)
            .apply { if (videoDir != null) setRecordVideoDir(videoDir).setRecordVideoSize(width, height) },
    )
    private val page: Page = context.newPage()

    /** When the video's first frame was taken, or null without a video: it opens with the page, to within a few frames. */
    val videoStartedAt: Long? = if (videoDir != null) System.currentTimeMillis() else null

    /** The last press in the page, for the flow's report ([takePress]): the flow reads it from another thread. */
    @Volatile
    private var lastPress: PressPoint? = null
    private val logs = ConcurrentLinkedDeque<String>()
    private val map = NavigationMapRecorder()

    /** Other pages: popups and tabs the app opened. */
    private val others = mutableListOf<Page>()
    private var armed = false
    private var pendingDialog: Dialog? = null
    private var seeds = 0

    init {
        page.onConsoleMessage { message -> remember("${message.type()}: ${message.text()}") }
        page.onPageError { error -> remember("error: $error") }
        context.onPage { p -> if (p !== page) { others += p; p.onClose { others.remove(it) } } }
        context.onDialog { dialog ->
            remember("dialog (${dialog.type()}): ${dialog.message()}")
            if (armed) pendingDialog = dialog else dialog.dismiss()
        }
        navigate(baseUrl)
    }

    private fun remember(line: String) {
        logs.addLast(line)
        while (logs.size > MAX_LOGS) logs.pollFirst()
    }

    /**
     * Opens [url], relative to the app's address when it starts with `/` or `#`, and waits for the UI. Only http and
     * https addresses open ([webAddress]): never a file, nor the browser's own pages.
     */
    fun navigate(url: String) {
        page.navigate(webAddress(baseUrl, url))
        waitForUi()
    }

    /**
     * Puts [storage] in the page's localStorage before the app's scripts run and [cookies] in the browser for the
     * app's own host, then opens [address] (or the app's address) in a fresh load, so the app starts with them: signed
     * in, on the test server's data. Later reloads keep what the app made of it.
     */
    fun seed(storage: Map<String, String>, cookies: List<SeedServer.SeedCookie>, address: String?) {
        seeds++
        val origin = Regex("^(https?://[^/]+)").find(baseUrl)?.value.orEmpty()
        if (cookies.isNotEmpty()) {
            // Domain and path rather than a url: Playwright takes a url's path over the cookie's own.
            val host = URI.create(origin).host ?: throw ProbeException("Can't set cookies: $baseUrl has no host")
            context.addCookies(
                cookies.map { c ->
                    Cookie(c.name, c.value).setDomain(host).setPath(c.path).setHttpOnly(c.httpOnly).setSecure(c.secure)
                        .setSameSite(SameSiteAttribute.valueOf(c.sameSite.uppercase()))
                        .apply { c.expires?.let { setExpires(it) } }
                },
            )
        }
        context.addInitScript(
            """
            (() => {
              if (location.origin !== ${writeJson(origin)}) return;
              const mark = '__probeSeed$seeds';
              if (sessionStorage.getItem(mark)) return;
              const s = ${writeJson(storage)};
              for (const k of Object.keys(s)) localStorage.setItem(k, s[k]);
              sessionStorage.setItem(mark, '1');
            })();
            """.trimIndent(),
        )
        // Only a new document runs the script: a navigation that changes only the hash would keep the old one.
        page.navigate("about:blank")
        navigate(address ?: baseUrl)
    }

    private fun waitForUi(timeoutMs: Long = 20_000) {
        val end = System.currentTimeMillis() + timeoutMs
        var shown = false
        while (System.currentTimeMillis() < end) {
            shown = snapshot().isNotEmpty()
            // An app with probe in it names its first screen once it settles (looked for a session, say), so a flow's
            // first step doesn't read a screen the app is about to leave, or one it hasn't drawn yet.
            if (shown && (!hasRegistry() || registryStackShown())) return
            Thread.sleep(200)
        }
        // An app that names no screen still runs: its route is its address.
        if (shown) return
        throw ProbeException(
            "The app showed nothing within ${timeoutMs / 1000} s at ${page.url()}. A Compose web app needs to load there; " +
                "any other web app needs @anatero/probe-web's <ProbeRoot> in a debug build, or probe's --dom",
        )
    }

    /** Runs [tool] with the request [body]. Returns a JSON-able value, PNG bytes, or null for `{"ok": true}`. */
    fun run(tool: Tool, body: Map<String, Any?>): Any? {
        fun target(): Target = Target.from(body["target"] ?: body) ?: throw ProbeException("${tool.name} needs a target: id, role and name, text, or x and y")
        fun optionalTarget(): Target? = Target.from(body["target"])
        fun timeout(default: Long) = (body["timeoutMs"] as Number?)?.toLong() ?: default
        fun point(key: String): Pair<Double, Double> = Target.from(body[key])?.let(::point) ?: throw ProbeException("${tool.name} needs $key")
        fun text(): String = body["text"] as String? ?: throw ProbeException("${tool.name} needs text")

        return when (tool) {
            Tool.appInfo -> mapOf("platform" to "web", "url" to page.url(), "title" to page.title(), "app" to registry("app"), "probeInApp" to hasRegistry())
            Tool.logs -> mapOf("lines" to logs.toList() + (registry("logs") as List<*>? ?: emptyList<Any?>()))
            Tool.dumpUiTree -> {
                val nodes = snapshot()
                declareScreens()
                map.seen(currentScreen(), nodes)
                // The viewport in CSS pixels, the nodes' units: a report scales them to its pictures with it.
                val window = page.viewportSize()?.let { mapOf("width" to it.width, "height" to it.height) }
                mapOf("screen" to currentRoute()?.toMap(), "window" to window, "nodes" to nodes.map { it.toMap() })
            }
            Tool.getScreenshot -> page.screenshot(Page.ScreenshotOptions().setType(ScreenshotType.PNG))

            Tool.tap -> {
                val t = target()
                val before = currentScreen()
                pressPoint(t).let { (x, y) -> page.mouse().click(x, y) }
                settle()
                t.id?.let { map.led(before, it, currentScreen()) }
                null
            }
            Tool.doubleTap -> pressPoint(target()).let { (x, y) -> page.mouse().dblclick(x, y); settle(); null }
            Tool.longPress -> pressPoint(target()).let { (x, y) ->
                page.mouse().move(x, y)
                page.mouse().down()
                page.waitForTimeout(LONG_PRESS_MS)
                page.mouse().up()
                settle()
                null
            }
            Tool.setText -> {
                pressPoint(target()).let { (x, y) -> page.mouse().click(x, y) }
                // Compose takes Control+A on every system; a DOM field on macOS selects all with Meta+A.
                page.keyboard().press(if (domMode()) "ControlOrMeta+A" else "Control+A")
                page.keyboard().press("Backspace")
                page.keyboard().type(text())
                settle()
                null
            }
            Tool.scroll -> {
                val (x, y) = optionalTarget()?.let(::point) ?: page.viewportSize().let { it.width / 2.0 to it.height / 2.0 }
                page.mouse().move(x, y)
                page.mouse().wheel(0.0, (body["dy"] as Number?)?.toDouble() ?: 400.0)
                settle()
                null
            }
            Tool.swipe -> drag(point("from"), point("to"), steps = 10, durationMs = 300.0)
            Tool.fling -> drag(point("from"), point("to"), steps = 4, durationMs = 60.0)
            Tool.drag -> drag(point("from"), point("to"), steps = 20, durationMs = 800.0, holdMs = 300.0)
            Tool.pressKey -> page.keyboard().press(body["key"] as String? ?: throw ProbeException("pressKey needs a key")).let { settle(); null }
            Tool.showSoftKeyboard -> point(target()).let { (x, y) -> page.mouse().click(x, y); settle(); mapOf("softKeyboard" to false, "focused" to true, "note" to "A desktop browser has no soft keyboard: the field has the focus") }
            Tool.hideSoftKeyboard -> {
                page.evaluate("() => { const host = Array.from(document.querySelectorAll('*')).find(e => e.shadowRoot); const a = (host && host.shadowRoot.activeElement) || document.activeElement; if (a) a.blur(); }")
                page.keyboard().press("Escape")
                settle()
                mapOf("softKeyboard" to false, "focused" to false)
            }
            Tool.waitForElement -> mapOf("node" to find(target(), timeout(10_000)).toMap())
            Tool.assertVisible -> mapOf("node" to find(target(), timeout(0)).toMap())
            Tool.assertNotVisible -> target().let { t -> t.pick(snapshot())?.let { throw ProbeException("${it.label()} is on screen") }; null }
            Tool.getToggleState -> find(target(), DEFAULT_TIMEOUT_MS).let { n ->
                val state = n.checked?.name ?: n.selected?.let { if (it) "on" else "off" } ?: throw ProbeException("${n.label()} can't be toggled or selected")
                mapOf("checked" to state, "node" to n.toMap())
            }

            Tool.getCurrentRoute -> mapOf("route" to currentRoute()?.toMap())
            Tool.getBackStack -> mapOf("backStack" to backStack().map { it.toMap() }, "source" to if (hasRegistry()) "app" else "address")
            Tool.getNavigationMap -> declareScreens().let { map.toMap() }
            Tool.pressBack -> {
                if (registryHas("back")) page.evaluate("() => globalThis.__anateroProbe.back()")
                else {
                    val canGoBack = page.evaluate("() => window.navigation ? window.navigation.canGoBack : history.length > 1") as Boolean
                    if (!canGoBack) throw ProbeException("Nothing to go back to: this screen added no entry to the browser's history")
                    page.goBack()
                }
                settle()
                null
            }
            Tool.navigate -> navigate(body["address"] as String? ?: throw ProbeException("navigate needs an address")).let { null }
            Tool.pressHome -> {
                @Suppress("UNCHECKED_CAST")
                val home = (registry("app") as Map<String, Any?>?)?.get("homeAddress") as String?
                when {
                    registryHas("home") -> page.evaluate("() => globalThis.__anateroProbe.home()")
                    home != null -> navigate(home)
                    else -> navigate(baseUrl)
                }
                settle()
                null
            }

            Tool.dumpViewModels -> inApp("viewModels()")
            Tool.getState -> inApp("state(a[0])", body["viewModel"])
            @Suppress("UNCHECKED_CAST")
            Tool.waitForState -> waitForState(expectedFields(body), timeout(5_000), sleep = Thread::sleep) {
                inApp("state(a[0])", body["viewModel"]) as Map<String, Any?>
            }
            Tool.dumpTrace -> inApp("trace(a[0], a[1], a[2])", (body["since"] as Number?)?.toInt() ?: -1, (body["limit"] as Number?)?.toInt() ?: 200, body["viewModel"])
            Tool.dumpAnalyticsEvents -> mapOf("events" to events().map { it.toMap() }, "probeInApp" to hasRegistry())
            Tool.dumpScreenViews -> mapOf("screenViews" to events().filter { it.name == LoggedEvent.SCREEN_VIEW }.map { it.toMap() }, "probeInApp" to hasRegistry())
            Tool.clearScreenViews -> { if (registryHas("clear")) page.evaluate("() => globalThis.__anateroProbe.clear()"); null }

            Tool.systemAccessStatus -> systemStatus()
            Tool.armSystemAccess -> { armed = true; systemStatus() }
            Tool.disarmSystemAccess -> { armed = false; pendingDialog?.dismiss(); pendingDialog = null; systemStatus() }
            Tool.systemDumpTree -> mapOf(
                "dialog" to pendingDialog?.let { mapOf("type" to it.type(), "message" to it.message(), "defaultValue" to it.defaultValue()) },
                "pages" to others.mapIndexed { i, p -> mapOf("index" to i, "url" to p.url(), "title" to p.title(), "tree" to p.locator("body").ariaSnapshot()) },
            )
            Tool.systemTap -> systemLocator(target(), body).click().let { null }
            Tool.systemSetText -> {
                val dialog = pendingDialog
                if (dialog != null && dialog.type() == "prompt" && Target.from(body["target"] ?: body) == null) {
                    dialog.accept(text())
                    pendingDialog = null
                } else {
                    systemLocator(target(), body).fill(text())
                }
                null
            }
            Tool.systemWaitFor -> systemLocator(target(), body).waitFor(Locator.WaitForOptions().setTimeout(timeout(10_000).toDouble())).let { null }
            Tool.systemAssertVisible -> {
                if (!systemLocator(target(), body).isVisible) throw ProbeException("Nothing outside the app shows ${target()}")
                null
            }
            Tool.systemBack -> (others.lastOrNull() ?: page).goBack().let { settle(); null }
            Tool.systemAcceptDialog -> (pendingDialog ?: throw ProbeException("No dialog is waiting. Arm system access first to catch them")).accept().also { pendingDialog = null }.let { null }
            Tool.systemDismissDialog -> (pendingDialog ?: throw ProbeException("No dialog is waiting. Arm system access first to catch them")).dismiss().also { pendingDialog = null }.let { null }
        }
    }

    // The screen

    /** The visible elements, in the order they're drawn, with automation ids matched by bounds. */
    fun snapshot(): List<UiNode> {
        @Suppress("UNCHECKED_CAST")
        val raw = page.evaluate(if (domMode()) DOM_SNAPSHOT_JS else SNAPSHOT_JS) as List<Map<String, Any?>>
        return raw.mapIndexed { i, e ->
            UiNode(
                index = i,
                id = e["id"] as String?,
                role = e["role"] as String?,
                name = e["name"] as String?,
                text = e["text"] as String?,
                x = (e["x"] as Number).toDouble(),
                y = (e["y"] as Number).toDouble(),
                width = (e["width"] as Number).toDouble(),
                height = (e["height"] as Number).toDouble(),
                focused = e["focused"] as Boolean? ?: false,
                enabled = e["enabled"] as Boolean? ?: true,
                checked = (e["checked"] as String?)?.let { Toggle.valueOf(it) },
                selected = e["selected"] as Boolean?,
            )
        }
    }

    private fun find(target: Target, timeoutMs: Long): UiNode {
        val end = System.currentTimeMillis() + timeoutMs
        var last: List<UiNode>
        do {
            last = snapshot()
            target.pick(last)?.let { return it }
            Thread.sleep(150)
        } while (System.currentTimeMillis() < end)
        throw ProbeException("No element matches $target. On screen: ${last.joinToString { it.label() }}")
    }

    private fun point(target: Target): Pair<Double, Double> {
        if (target.isPoint) return target.x!! to target.y!!
        val node = settled(target, find(target, DEFAULT_TIMEOUT_MS))
        if (!domMode() || inViewport(node)) return node.centerX to node.centerY
        // A DOM page scrolls: bring the element into view, then read where it landed.
        page.evaluate("i => { const e = globalThis.__probeNodes && globalThis.__probeNodes[i]; if (e) e.scrollIntoView({ block: 'center', inline: 'center' }); }", node.index)
        page.waitForTimeout(SCROLL_MS)
        return find(target, DEFAULT_TIMEOUT_MS).let { it.centerX to it.centerY }
    }

    /**
     * [found] once it stops moving, as on desktop and Android: a banner or dialog sliding in is still being placed, and
     * a click in its first frames lands beside it. The same bounds over three reads in a row, for up to two seconds.
     */
    private fun settled(target: Target, found: UiNode): UiNode {
        var last = found
        var still = 0
        val end = System.currentTimeMillis() + SETTLE_MAX_MS
        while (System.currentTimeMillis() < end) {
            Thread.sleep(STABLE_MS)
            val now = target.pick(snapshot()) ?: return last
            val same = now.x == last.x && now.y == last.y && now.width == last.width && now.height == last.height
            still = if (same) still + 1 else 0
            last = now
            if (still >= STABLE_READS) return now
        }
        return last
    }

    private fun inViewport(node: UiNode): Boolean {
        val size = page.viewportSize() ?: return true
        return node.centerX in 0.0..size.width.toDouble() && node.centerY in 0.0..size.height.toDouble()
    }

    /** Whether the page is read as DOM: `@anatero/probe-web`'s registry says so, or probe was started with --dom. */
    private fun domMode(): Boolean = dom ||
        page.evaluate("() => !!(globalThis.__anateroProbe && globalThis.__anateroProbe.app && globalThis.__anateroProbe.app.toolkit === 'dom')") as Boolean

    private fun drag(from: Pair<Double, Double>, to: Pair<Double, Double>, steps: Int, durationMs: Double, holdMs: Double = 0.0): Any? {
        page.mouse().move(from.first, from.second)
        page.mouse().down()
        if (holdMs > 0) page.waitForTimeout(holdMs)
        for (i in 1..steps) {
            page.mouse().move(from.first + (to.first - from.first) * i / steps, from.second + (to.second - from.second) * i / steps)
            page.waitForTimeout(durationMs / steps)
        }
        page.mouse().up()
        settle()
        return null
    }

    /** Gives Compose a frame or two to react before the next read. */
    private fun settle() = page.waitForTimeout(SETTLE_MS)

    // What the app reports

    /** Calls one of the page's `__anateroProbe` functions, which answers JSON, or `{"error": …}`. */
    private fun inApp(call: String, vararg args: Any?): Any? {
        val fn = call.substringBefore('(')
        if (!registryHas(fn)) throw ProbeException("The page reports no ViewModels: it needs a debug build with com.anatero.cmp:probe 0.2.0 or later, one Probe(ProbeApp(...)), and an MviObserver that reports to probe.viewModels")
        val json = page.evaluate("a => globalThis.__anateroProbe.$call", args.toList()) as String
        val result = parseJson(json)
        ((result as? Map<*, *>)?.get("error") as String?)?.let { throw ProbeException(it) }
        return result
    }

    private fun hasRegistry(): Boolean = page.evaluate("() => typeof globalThis.__anateroProbe === 'object' && globalThis.__anateroProbe !== null") as Boolean

    private fun registryStackShown(): Boolean =
        page.evaluate("() => (globalThis.__anateroProbe.backStack || []).length > 0") as Boolean

    private fun registryHas(fn: String): Boolean = page.evaluate("f => !!(globalThis.__anateroProbe && globalThis.__anateroProbe[f])", fn) as Boolean

    /** A field of the page's `__anateroProbe`, read as JSON so Playwright's own conversions don't get in the way. */
    private fun registry(field: String): Any? {
        val json = page.evaluate("f => globalThis.__anateroProbe ? JSON.stringify(globalThis.__anateroProbe[f] ?? null) : 'null'", field) as String
        return parseJson(json)
    }

    @Suppress("UNCHECKED_CAST")
    private fun backStack(): List<Route> =
        (registry("backStack") as List<Map<String, Any?>>?)?.map(Route::fromMap)?.takeIf { hasRegistry() }
            ?: listOf(Route(screen = addressScreen(), address = address()))

    private fun currentRoute(): Route? = backStack().lastOrNull()
    private fun currentScreen(): String = currentRoute()?.screen ?: "(unknown)"
    private fun addressScreen(): String = address().ifEmpty { "/" }

    /** The page's address in the app: after the `#` when it has one, else its path, query and hash. */
    private fun address(): String = page.url().let { url ->
        if ('#' in url) url.substringAfter('#') else runCatching { URI.create(url).let { it.rawPath + (it.rawQuery?.let { q -> "?$q" } ?: "") } }.getOrDefault("/")
    }

    @Suppress("UNCHECKED_CAST")
    private fun declareScreens() {
        (registry("screens") as List<Map<String, Any?>>?)?.map(Screen::fromMap)?.let(map::declare)
    }

    @Suppress("UNCHECKED_CAST")
    private fun events(): List<LoggedEvent> = (registry("events") as List<Map<String, Any?>>?).orEmpty().map(LoggedEvent::fromMap)

    // Outside the app

    private fun systemStatus(): Map<String, Any?> = mapOf(
        "platform" to "web",
        "armed" to armed,
        "dialog" to pendingDialog?.let { mapOf("type" to it.type(), "message" to it.message()) },
        "pages" to others.mapIndexed { i, p -> mapOf("index" to i, "url" to p.url(), "title" to p.title()) },
        "reaches" to listOf("other pages and popups, as web pages", "alert, confirm, prompt and beforeunload dialogs, once armed"),
        "note" to "Permission prompts can't be caught in an automated browser: grant permissions when starting probe instead.",
    )

    /** An element on another page: the one named by `page` (an index or part of its address), or the last opened. */
    private fun systemLocator(target: Target, body: Map<String, Any?>): Locator {
        val which = body["page"]
        val p = when (which) {
            is Number -> others.getOrNull(which.toInt())
            is String -> others.lastOrNull { which in it.url() }
            else -> others.lastOrNull()
        } ?: throw ProbeException("No other page is open${which?.let { " matching $it" } ?: ""}. The app's own screen is reached without system tools")
        val l = when {
            target.id != null -> p.locator("[id=\"${target.id}\"], [data-testid=\"${target.id}\"], [name=\"${target.id}\"]")
            target.role != null -> p.getByRole(AriaRole.valueOf(target.role!!.uppercase()), Page.GetByRoleOptions().apply { target.name?.let { setName(it).setExact(true) } })
            target.name != null -> p.getByLabel(target.name)
            target.text != null -> p.getByText(target.text)
            else -> throw ProbeException("Outside the app, name an element by id, role and name, label or text")
        }
        return l.nth(target.index)
    }

    /** Where [target] is pressed, noted as the last press just before the mouse goes down. */
    private fun pressPoint(target: Target): Pair<Double, Double> = point(target).also { (x, y) -> lastPress = PressPoint(x, y, System.currentTimeMillis()) }

    /** The last press since it was last taken, in the page's CSS pixels, which are the video's own; null when nothing was pressed. */
    fun takePress(): PressPoint? = lastPress.also { lastPress = null }

    /** Where the video of this session is saved, once [close] has run. Null without a video folder. */
    fun videoPath(): Path? = page.video()?.path()

    override fun close() {
        runCatching { context.close() }
        runCatching { browser.close() }
        runCatching { playwright.close() }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 5_000L
        private const val SETTLE_MS = 300.0
        private const val SCROLL_MS = 150.0
        private const val STABLE_MS = 100L
        private const val SETTLE_MAX_MS = 2_000L
        private const val STABLE_READS = 2
        private const val LONG_PRESS_MS = 600.0
        private const val MAX_LOGS = 500

        /** Reads Compose's accessibility tree, and matches the app's automation ids to it by bounds. */
        private val SNAPSHOT_JS = """
            () => {
              const host = Array.from(document.querySelectorAll('*')).find(e => e.shadowRoot && e.shadowRoot.getElementById('cmp_a11y_root'));
              if (!host) return [];
              const root = host.shadowRoot.getElementById('cmp_a11y_root');
              const active = host.shadowRoot.activeElement;
              const toggle = v => v === 'true' ? 'on' : v === 'false' ? 'off' : v === 'mixed' ? 'mixed' : null;
              const out = [];
              for (const e of root.querySelectorAll('*')) {
                const role = e.getAttribute('role');
                const label = e.getAttribute('aria-label') || null;
                const own = Array.from(e.childNodes).filter(n => n.nodeType === 3).map(n => n.textContent).join('').trim() || null;
                const editable = e.getAttribute('contenteditable') === 'true';
                if ((!role || role === 'presentation' || role === 'generic') && !label && !own) continue;
                const r = e.getBoundingClientRect();
                if (r.width === 0 || r.height === 0) continue;
                out.push({
                  role: role && role !== 'presentation' && role !== 'generic' ? role : null,
                  name: label || (editable ? null : own),
                  text: editable ? (e.textContent || '') : (label ? own : null),
                  x: r.x, y: r.y, width: r.width, height: r.height,
                  focused: e === active,
                  enabled: e.getAttribute('aria-disabled') !== 'true',
                  checked: toggle(e.getAttribute('aria-checked') ?? e.getAttribute('aria-pressed')),
                  selected: e.hasAttribute('aria-selected') ? e.getAttribute('aria-selected') === 'true' : null,
                });
              }
              const ids = (globalThis.__anateroProbe && globalThis.__anateroProbe.ids) || {};
              const canvas = host.shadowRoot.querySelector('canvas');
              const c = canvas ? canvas.getBoundingClientRect() : { x: 0, y: 0 };
              const dpr = window.devicePixelRatio || 1;
              const boxes = Object.entries(ids).map(([id, b]) => ({ id, x: c.x + b.x / dpr, y: c.y + b.y / dpr, width: b.width / dpr, height: b.height / dpr }));
              const overlap = (a, b) => {
                const w = Math.min(a.x + a.width, b.x + b.width) - Math.max(a.x, b.x);
                const h = Math.min(a.y + a.height, b.y + b.height) - Math.max(a.y, b.y);
                if (w <= 0 || h <= 0) return 0;
                return (w * h) / Math.max(a.width * a.height, b.width * b.height);
              };
              const used = new Set();
              for (const e of out) {
                let best = null, score = 0.6;
                for (const b of boxes) { const s = overlap(e, b); if (s > score) { best = b; score = s; } }
                e.id = best ? best.id : null;
                if (best) used.add(best.id);
              }
              for (const b of boxes) if (!used.has(b.id) && b.width > 0 && b.height > 0) out.push({ id: b.id, role: null, name: null, text: null, x: b.x, y: b.y, width: b.width, height: b.height, focused: false, enabled: true, checked: null, selected: null });
              return out;
            }
        """.trimIndent()

        /**
         * Reads a DOM app's own elements, in document order: those with a `data-testid` (the id), a role (from ARIA or
         * the tag), or text of their own. The text inside a button, link or heading is its name, not elements of its
         * own. Hidden elements are left out; elements outside the viewport stay, and are scrolled to before input.
         */
        private val DOM_SNAPSHOT_JS = """
            () => {
              const KEEP = new Set(['button', 'link', 'textbox', 'searchbox', 'checkbox', 'radio', 'switch', 'slider', 'spinbutton',
                'combobox', 'option', 'tab', 'menuitem', 'menuitemcheckbox', 'menuitemradio', 'treeitem', 'heading', 'img',
                'dialog', 'alertdialog', 'alert', 'status', 'listbox', 'tablist', 'menu', 'progressbar']);
              const NAME_FROM_CONTENT = new Set(['button', 'link', 'heading', 'option', 'tab', 'menuitem', 'menuitemcheckbox',
                'menuitemradio', 'treeitem', 'checkbox', 'radio', 'switch']);
              const FIELDS = new Set(['textbox', 'searchbox', 'combobox', 'spinbutton']);
              const TAGS = { BUTTON: 'button', SELECT: 'combobox', TEXTAREA: 'textbox', H1: 'heading', H2: 'heading', H3: 'heading',
                H4: 'heading', H5: 'heading', H6: 'heading', DIALOG: 'dialog', OPTION: 'option', SUMMARY: 'button', PROGRESS: 'progressbar' };
              const INPUTS = { checkbox: 'checkbox', radio: 'radio', range: 'slider', number: 'spinbutton', search: 'searchbox',
                button: 'button', submit: 'button', reset: 'button', image: 'button' };
              const SKIP = new Set(['SCRIPT', 'STYLE', 'NOSCRIPT', 'TEMPLATE', 'HEAD', 'META', 'LINK', 'IFRAME']);
              const CONTROLS = new Set(['INPUT', 'SELECT', 'TEXTAREA', 'OPTION']);
              const clean = s => (s || '').replace(/\s+/g, ' ').trim() || null;
              const textOf = el => {
                let out = '';
                for (const n of el.childNodes) {
                  if (n.nodeType === 3) out += n.textContent;
                  else if (n.nodeType === 1 && !CONTROLS.has(n.tagName) && !SKIP.has(n.tagName) && n.getAttribute('aria-hidden') !== 'true') out += ' ' + textOf(n) + ' ';
                }
                return out;
              };
              const own = el => clean(Array.from(el.childNodes).filter(n => n.nodeType === 3).map(n => n.textContent).join(''));
              const roleOf = e => {
                const explicit = (e.getAttribute('role') || '').split(' ')[0];
                if (explicit) return ['presentation', 'none', 'generic'].includes(explicit) ? null : explicit;
                const tag = e.tagName.toUpperCase();
                if (tag === 'INPUT') return e.type === 'hidden' ? null : (INPUTS[e.type] || 'textbox');
                if (tag === 'A') return e.hasAttribute('href') ? 'link' : null;
                if (tag === 'IMG') return e.getAttribute('alt') === '' ? null : 'img';
                if (e.isContentEditable && (!e.parentElement || !e.parentElement.isContentEditable)) return 'textbox';
                return TAGS[tag] || null;
              };
              const labelOf = e => {
                const aria = clean(e.getAttribute('aria-label'));
                if (aria) return aria;
                const by = e.getAttribute('aria-labelledby');
                if (by) {
                  const t = clean(by.split(/\s+/).map(id => { const l = document.getElementById(id); return l ? textOf(l) : ''; }).join(' '));
                  if (t) return t;
                }
                if (e.labels && e.labels.length) {
                  const t = clean(Array.from(e.labels).map(textOf).join(' '));
                  if (t) return t;
                }
                if (e.tagName.toUpperCase() === 'IMG') return clean(e.getAttribute('alt'));
                return null;
              };
              const valueOf = e => {
                const tag = e.tagName.toUpperCase();
                if (tag === 'INPUT' || tag === 'TEXTAREA') return e.value;
                if (tag === 'SELECT') return e.selectedOptions && e.selectedOptions.length ? clean(e.selectedOptions[0].textContent) || '' : '';
                if (e.isContentEditable) return e.textContent || '';
                return null;
              };
              const toggle = v => v === 'true' ? 'on' : v === 'false' ? 'off' : v === 'mixed' ? 'mixed' : null;
              let active = document.activeElement;
              while (active && active.shadowRoot && active.shadowRoot.activeElement) active = active.shadowRoot.activeElement;
              const out = [];
              const nodes = [];
              const visible = (e, r) => r.width > 0 && r.height > 0 &&
                (typeof e.checkVisibility !== 'function' || e.checkVisibility({ visibilityProperty: true, opacityProperty: true }));
              const walk = (parent, inNamed) => {
                for (const e of parent.children) {
                  const tag = e.tagName.toUpperCase();
                  if (SKIP.has(tag) || e.hidden || e.inert || e.getAttribute('aria-hidden') === 'true') continue;
                  const role = roleOf(e);
                  const id = e.getAttribute('data-testid');
                  const text = own(e);
                  const r = e.getBoundingClientRect();
                  const kept = (id || (role && KEEP.has(role)) || (text && !inNamed)) && visible(e, r);
                  let named = inNamed;
                  if (kept) {
                    const isNative = tag === 'INPUT' || tag === 'SELECT' || tag === 'TEXTAREA';
                    const field = role && FIELDS.has(role) && (isNative || e.isContentEditable);
                    const label = labelOf(e);
                    const content = role && NAME_FROM_CONTENT.has(role) && !isNative ? clean(textOf(e)) : null;
                    const name = label || content || (field ? clean(e.getAttribute('placeholder')) : null) || (!role || !field ? (inNamed ? null : text) : null) || clean(e.getAttribute('title'));
                    const checkable = tag === 'INPUT' && (e.type === 'checkbox' || e.type === 'radio');
                    out.push({
                      id: id || null,
                      role: role,
                      name: name,
                      text: field ? (valueOf(e) || '') : (name !== text && !content && !inNamed ? text : null),
                      x: r.x, y: r.y, width: r.width, height: r.height,
                      focused: e === active,
                      enabled: e.disabled !== true && e.getAttribute('aria-disabled') !== 'true',
                      checked: checkable ? (e.indeterminate ? 'mixed' : e.checked ? 'on' : 'off') : toggle(e.getAttribute('aria-checked') ?? e.getAttribute('aria-pressed')),
                      selected: e.hasAttribute('aria-selected') ? e.getAttribute('aria-selected') === 'true' : (tag === 'OPTION' ? e.selected : null),
                    });
                    nodes.push(e);
                    if (content) named = true;
                  }
                  walk(e, named);
                  if (e.shadowRoot) walk(e.shadowRoot, named);
                }
              };
              if (document.body) walk(document.body, false);
              globalThis.__probeNodes = nodes;
              return out;
            }
        """.trimIndent()
    }
}

private val WEB_ADDRESS = Regex("^https?://[^/?#\\s@]+(?:[/?#]|$)", RegexOption.IGNORE_CASE)

/**
 * Where `navigate` goes from an app at [baseUrl]: [address] relative to the app when it starts with `/` or `#`, else
 * as given. Only an http or https address with a host: a `file:`, `javascript:`, `data:` or browser address is refused,
 * so a call can never make the browser read the computer's files.
 */
internal fun webAddress(baseUrl: String, address: String): String {
    val target = when {
        address.startsWith("#") -> baseUrl.substringBefore('#') + address
        address.startsWith("/") -> Regex("^(https?://[^/]+)").find(baseUrl)?.value.orEmpty() + address
        else -> address
    }
    if (!WEB_ADDRESS.containsMatchIn(target)) throw ProbeException("probe opens only http and https addresses, not `$address`")
    return target
}
