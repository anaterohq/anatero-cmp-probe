package com.anatero.cmp.probe.model

/**
 * Every tool probe offers, with its HTTP method. The path is `/` + the name, the same on every platform, so the CLI
 * and flows don't change between the web, desktop, Android and iOS. A platform that can't do one answers 501.
 */
public enum class Tool(public val read: Boolean, public val summary: String) {
    // The app's UI
    dumpUiTree(true, "What's on screen: automation id, role, name, text, bounds, states"),
    tap(false, "Taps an element"),
    longPress(false, "Presses an element for 600 ms"),
    doubleTap(false, "Taps an element twice"),
    setText(false, "Replaces a text field's content"),
    scroll(false, "Scrolls over an element, or the screen, by dy (positive is down)"),
    swipe(false, "Drags a finger from one point to another, at a normal speed"),
    fling(false, "A fast swipe, so lists keep moving"),
    drag(false, "Presses, moves slowly to a point, and releases: for sliders and reordering"),
    pressKey(false, "Presses a key: Enter, Tab, Escape, Control+A…"),
    showSoftKeyboard(false, "Focuses a text field, which opens the soft keyboard where there is one"),
    hideSoftKeyboard(false, "Takes the focus away from the text field"),
    getScreenshot(true, "A PNG of the app"),
    waitForElement(false, "Waits until an element is on screen (timeoutMs, default 10 000)"),
    assertVisible(false, "Fails unless an element is on screen now"),
    assertNotVisible(false, "Fails if an element is on screen now"),
    getToggleState(false, "Whether a switch, checkbox or toggle is on, off or mixed"),

    // Navigation, as the app reports it
    getCurrentRoute(true, "The screen on top, and its address"),
    getBackStack(true, "Every screen on the back stack, bottom first"),
    getNavigationMap(true, "Every screen, the actions on it (automation ids), and where each one led"),
    pressBack(false, "Back, without leaving the app"),
    pressHome(false, "Goes to the app's home screen"),
    navigate(false, "Goes to an address in the app, like /projects or #/projects (web)"),

    // What the app reports to analytics
    dumpAnalyticsEvents(true, "Every analytics event the app logged, and whether it was sent"),
    dumpScreenViews(true, "The screen views the app logged, in order"),
    clearScreenViews(false, "Forgets the screen views and events logged so far"),

    // Outside the app: on the web, other pages, popups and the browser's dialogs; on desktop, the app's other windows
    systemAccessStatus(true, "What probe can reach outside the app, and whether it catches dialogs"),
    armSystemAccess(false, "Catches dialogs and permission prompts so a flow can answer them"),
    disarmSystemAccess(false, "Goes back to dismissing dialogs automatically"),
    systemDumpTree(true, "What's on screen outside the app: other pages, popups, windows, a waiting dialog"),
    systemTap(false, "Taps an element outside the app"),
    systemSetText(false, "Types into a field outside the app, or answers a prompt dialog"),
    systemWaitFor(false, "Waits for an element outside the app"),
    systemAssertVisible(false, "Fails unless an element outside the app is on screen"),
    systemBack(false, "Back, even if it leaves the app"),
    systemAcceptDialog(false, "Accepts the waiting dialog or permission prompt"),
    systemDismissDialog(false, "Dismisses the waiting dialog or permission prompt"),

    // The app's ViewModels, as the MVI library reports them (ProbeViewModels)
    dumpViewModels(true, "Every ViewModel alive now: its id, whether load() runs, and its state"),
    getState(false, "One ViewModel's state, field by field (viewModel: id or class name, default the newest)"),
    waitForState(false, "Waits until a ViewModel's fields read the given values (viewModel, fields or field and is, timeoutMs, default 5 000)"),
    dumpTrace(false, "What the ViewModels did, in order: states with their changed fields, loads, screens (since, limit, viewModel)"),

    // About the running app
    appInfo(true, "App name, version, platform, address"),
    logs(true, "The app's recent log lines and errors"),
    ;

    public val path: String get() = "/$name"
    public val method: String get() = if (read) "GET" else "POST"

    public companion object {
        public fun of(name: String): Tool? = entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}
