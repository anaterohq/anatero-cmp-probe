package com.anatero.cmp.probe

/** The app this is, for `appInfo`, and what probe's `pressBack` and `pressHome` do in it. */
public class ProbeApp(
    public val name: String,
    public val version: String = "",
    /** Where `pressHome` goes on the web, such as `#/`. */
    public val homeAddress: String? = null,
    /** What `pressBack` does on desktop and mobile: the app's own Back. */
    public val onBack: (() -> Unit)? = null,
    /** What `pressHome` does on desktop and mobile: show the home screen. */
    public val onHome: (() -> Unit)? = null,
    /** The port of the desktop app's probe server, on 127.0.0.1. */
    public val port: Int = 4251,
)

/** A place in the app: its [screen] name, its web [address] pattern (`/projects/{id}`), and whether it needs sign-in. */
public class ProbeScreen(public val screen: String, public val address: String? = null, public val signIn: Boolean = false)

/** A screen on the back stack, with its address filled in (`/projects/42`). */
public class ProbeRoute(public val screen: String, public val address: String? = null)
