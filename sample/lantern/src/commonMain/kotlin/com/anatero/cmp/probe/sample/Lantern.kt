package com.anatero.cmp.probe.sample

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.anatero.cmp.probe.Probe
import com.anatero.cmp.probe.ProbeApp
import com.anatero.cmp.probe.ProbeRoot
import com.anatero.cmp.probe.ProbeRoute
import com.anatero.cmp.probe.ProbeScreen
import com.anatero.cmp.probe.ProbeViewModels

/**
 * Lantern: a list of lanterns to rename and light, the same app as probe-web's React sample, with the same automation
 * ids, so one flow runs on the web, desktop and Android. In memory only.
 */
public data class LanternItem(val id: Int, val name: String, val lit: Boolean)

/** A place in the app: the back stack holds these. */
public sealed interface Place {
    public val screen: String
    public val address: String

    public data object Home : Place { override val screen: String = "Home"; override val address: String = "/" }
    public data class Lantern(val id: Int) : Place { override val screen: String = "Lantern"; override val address: String = "/lanterns/$id" }
    public data object About : Place { override val screen: String = "About"; override val address: String = "/about" }
}

/** Lantern's state, its back stack and its lanterns, which the apps hold for as long as they run. */
public class LanternAppState(platform: String) {

    /** Probe for this app: reporting in debug builds, doing nothing with probe-noop. */
    public val probe: Probe = Probe(ProbeApp("Lantern", "0.1.0 ($platform)", homeAddress = "/", onBack = ::back, onHome = ::home))

    private val named = listOf("Orchard lantern", "Harbor lantern", "Ridge lantern", "Meadow lantern")

    internal var lanterns by mutableStateOf(List(24) { i -> LanternItem(i + 1, named.getOrNull(i) ?: "Lantern ${i + 1}", i % 3 == 0) })
    internal val stack = mutableStateListOf<Place>(Place.Home)

    public val canGoBack: Boolean get() = stack.size > 1

    public fun go(place: Place) { stack.add(place) }

    public fun back() { if (canGoBack) stack.removeAt(stack.lastIndex) }

    public fun home() { while (canGoBack) back() }

    internal fun save(lantern: LanternItem) {
        lanterns = lanterns.map { if (it.id == lantern.id) lantern else it }
        probe.reportEvent("lantern_saved", mapOf("lantern_id" to lantern.id, "lit" to lantern.lit), sent = true)
    }

    public companion object {
        public val screens: List<ProbeScreen> = listOf(ProbeScreen("Home", "/"), ProbeScreen("Lantern", "/lanterns/{id}"), ProbeScreen("About", "/about"))
    }
}

/** Lantern, wrapped in [ProbeRoot] and reporting to probe: in a release build, probe-noop makes all of it do nothing. */
@Composable
public fun LanternApp(state: LanternAppState) {
    val probe = state.probe
    remember { probe.reportScreens(LanternAppState.screens) }
    val stack = state.stack.toList()
    LaunchedEffect(stack) {
        probe.reportNavigation(stack.map { ProbeRoute(it.screen, it.address) })
        probe.reportEvent("screen_view", mapOf("screen_name" to stack.last().screen), sent = true)
    }
    ProbeRoot(probe) {
        MaterialTheme {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.safeDrawingPadding().padding(16.dp).widthIn(max = 560.dp)) {
                    when (val place = stack.last()) {
                        Place.Home -> HomeScreen(state)
                        is Place.Lantern -> LanternScreen(state, place.id)
                        Place.About -> AboutScreen()
                    }
                }
            }
        }
    }
}

/** What probe's getState reads, named like the React sample's: `HomeState`, `LanternState`. */
private class HomeState
private class LanternState

private data class HomeUi(val lanterns: Int, val lit: Int)
private data class LanternUi(val id: Int, val name: String, val lit: Boolean, val dirty: Boolean)

/** Reports [holder]'s [state] to probe as it changes, and clears it when the screen leaves. */
@Composable
private fun <T> ReportState(viewModels: ProbeViewModels, holder: Any, state: T) {
    var last by remember(holder) { mutableStateOf<Any?>(NONE) }
    LaunchedEffect(holder, state) {
        if (last === NONE) viewModels.created(holder, state) else if (last != state) viewModels.state(holder, last, state)
        last = state
    }
    DisposableEffect(holder) { onDispose { viewModels.cleared(holder) } }
}

private val NONE = Any()

@Composable
private fun HomeScreen(state: LanternAppState) {
    val lanterns = state.lanterns
    ReportState(state.probe.viewModels, remember { HomeState() }, HomeUi(lanterns.size, lanterns.count { it.lit }))
    LazyColumn(Modifier.fillMaxWidth()) {
        item {
            Text("Lanterns", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.testTag("home_screen_title").semantics { heading() })
            Text("Pick a lantern to rename it or light it.", modifier = Modifier.padding(vertical = 8.dp))
        }
        items(lanterns, key = { it.id }) { l ->
            TextButton(onClick = { state.go(Place.Lantern(l.id)) }, modifier = Modifier.fillMaxWidth().testTag("home_screen_lantern_${l.id}")) {
                Text(if (l.lit) "${l.name} · lit" else l.name, modifier = Modifier.fillMaxWidth())
            }
        }
        item {
            TextButton(onClick = { state.go(Place.About) }, modifier = Modifier.testTag("home_screen_about_link")) { Text("About Lantern") }
        }
    }
}

@Composable
private fun LanternScreen(state: LanternAppState, id: Int) {
    val lantern = state.lanterns.firstOrNull { it.id == id }
    if (lantern == null) {
        Text("No lantern $id.", Modifier.testTag("lantern_screen_missing"))
        return
    }
    var name by remember(id) { mutableStateOf(lantern.name) }
    var lit by remember(id) { mutableStateOf(lantern.lit) }
    var confirmingDiscard by remember { mutableStateOf(false) }
    val dirty = name != lantern.name || lit != lantern.lit
    ReportState(state.probe.viewModels, remember(id) { LanternState() }, LanternUi(id, name, lit, dirty))

    TextButton(onClick = { if (dirty) confirmingDiscard = true else state.back() }, modifier = Modifier.testTag("lantern_screen_back_button")) { Text("Back") }
    Text(lantern.name, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.testTag("lantern_screen_title").semantics { heading() })
    OutlinedTextField(
        value = name,
        onValueChange = { name = it },
        label = { Text("Name") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = {}),
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).testTag("lantern_screen_name_field"),
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = lit, onCheckedChange = { lit = it }, modifier = Modifier.testTag("lantern_screen_lit_checkbox"))
        Text("Lit")
    }
    Spacer(Modifier.height(12.dp))
    // A menu is a popup, a window of its own on Android: the flow checks probe reads and taps it there.
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { menuOpen = true }, modifier = Modifier.testTag("lantern_screen_more_button")) { Text("More") }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text("Reset changes") },
                onClick = { name = lantern.name; lit = lantern.lit; menuOpen = false },
                modifier = Modifier.testTag("lantern_menu_reset_item"),
            )
        }
    }
    TextButton(
        onClick = {
            state.save(lantern.copy(name = name.trim(), lit = lit))
            state.back()
        },
        enabled = name.isNotBlank(),
        modifier = Modifier.testTag("lantern_screen_save_button"),
    ) { Text("Save") }

    // A dialog is a window of its own on Android: the flow checks probe finds it there.
    if (confirmingDiscard) {
        AlertDialog(
            onDismissRequest = { confirmingDiscard = false },
            title = { Text("Discard your changes?") },
            text = { Text("${lantern.name} keeps its name and light.") },
            confirmButton = {
                TextButton(onClick = { confirmingDiscard = false; state.back() }, modifier = Modifier.testTag("discard_dialog_discard_button")) { Text("Discard") }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDiscard = false }, modifier = Modifier.testTag("discard_dialog_keep_button")) { Text("Keep editing") }
            },
        )
    }
}

@Composable
private fun AboutScreen() {
    Text("About Lantern", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.testTag("about_screen_title").semantics { heading() })
    Text("A sample app for probe. Lanterns live in memory only.", modifier = Modifier.padding(vertical = 8.dp))
}
