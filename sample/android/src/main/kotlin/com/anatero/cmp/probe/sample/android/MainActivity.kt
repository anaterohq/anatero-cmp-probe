package com.anatero.cmp.probe.sample.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.anatero.cmp.probe.sample.LanternApp
import com.anatero.cmp.probe.sample.Place

class MainActivity : ComponentActivity() {
    private val state get() = (application as LanternApplication).state

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            BackHandler(enabled = state.canGoBack) { state.back() }
            LanternApp(state)
        }
        open(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent)
    }

    /** `lantern://lanterns/3` opens Ridge lantern over Home; `lantern://about`, About. */
    private fun open(intent: Intent?) {
        val uri = intent?.data ?: return
        val place = when {
            uri.host == "lanterns" -> uri.lastPathSegment?.toIntOrNull()?.let { Place.Lantern(it) }
            uri.host == "about" -> Place.About
            else -> null
        } ?: return
        state.home()
        state.go(place)
    }
}
