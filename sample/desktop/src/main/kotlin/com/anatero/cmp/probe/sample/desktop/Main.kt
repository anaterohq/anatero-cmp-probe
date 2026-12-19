package com.anatero.cmp.probe.sample.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.anatero.cmp.probe.sample.LanternApp
import com.anatero.cmp.probe.sample.LanternAppState

fun main() = application {
    val state = androidx.compose.runtime.remember { LanternAppState(platform = "desktop") }
    Window(onCloseRequest = ::exitApplication, title = "Lantern", state = rememberWindowState(width = 480.dp, height = 800.dp)) {
        LanternApp(state)
    }
}
