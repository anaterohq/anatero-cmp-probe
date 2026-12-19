package com.anatero.cmp.probe.sample.android

import android.app.Application
import com.anatero.cmp.probe.sample.LanternAppState

/** Holds the app's state, and so its one probe, for the whole process: a recreated activity keeps both. */
class LanternApplication : Application() {
    val state: LanternAppState by lazy { LanternAppState(platform = "android") }
}
