package com.anatero.cmp.probe

// In a file of the same name as probe's, so both compile to `ProbeRootKt`: an app can compile against one and run
// with the other (debugImplementation and releaseImplementation in a shared module's app).

/** In release builds, only draws [content]. */
@androidx.compose.runtime.Composable
public fun ProbeRoot(probe: Probe, content: @androidx.compose.runtime.Composable () -> Unit) {
    content()
}
