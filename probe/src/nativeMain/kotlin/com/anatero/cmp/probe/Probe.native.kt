package com.anatero.cmp.probe

// No in-app server here yet (docs/probe-plan.md): the state is kept, and nothing serves it.
internal actual fun startPlatform(app: ProbeApp, state: ProbeState) {
    state.addLog("probe: no server on this platform yet")
}

internal actual fun published(state: ProbeState) {}

/** Test tags carry the ids here, read from the semantics tree: no listener needed. */
internal actual fun platformIdListener(): com.anatero.cmp.automationcontext.AutomationIdListener? = null
