package com.anatero.cmp.probe

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.node.ModifierNodeElement
import com.anatero.cmp.automationcontext.AutomationIdListener
import com.anatero.cmp.automationcontext.LocalAutomationIdListener
import kotlinx.coroutines.CoroutineScope

/**
 * Wrap the app's UI in it, once, at the root. It's how probe reaches Compose itself, whatever hosts it (a standard
 * window, Nucleus, a phone): to read every screen and popup, send input, and take screenshots, all on the app's own UI
 * thread, for [probe]. In `probe-noop` it only draws [content].
 */
@Composable
public fun ProbeRoot(probe: Probe, content: @Composable () -> Unit) {
    val host = (probe as? AppProbe)?.state?.host
    if (host == null) {
        content()
        return
    }
    val layer = rememberGraphicsLayer()
    val scope = rememberCoroutineScope()
    DisposableEffect(host, layer) {
        host.layer = layer
        host.scope = scope
        onDispose { if (host.layer === layer) { host.layer = null; host.scope = null } }
    }
    val ids = remember { platformIdListener() }
    Box(
        Modifier
            .then(ProbeAnchor(host))
            .drawWithContent {
                layer.record { this@drawWithContent.drawContent() }
                drawLayer(layer)
            },
    ) {
        // On the web, automation ids reach probe through this listener (com.anatero.cmp:automation-context).
        if (ids != null) CompositionLocalProvider(LocalAutomationIdListener provides ids) { content() } else content()
    }
}

/** Where automation ids go on this platform, or null where their test tags are enough. */
internal expect fun platformIdListener(): AutomationIdListener?

/** What [ProbeRoot] hands the platform: a node inside the app's root, its drawing, and its UI thread. */
internal class ProbeHost {
    var anchor: Modifier.Node? = null
    var layer: GraphicsLayer? = null
    var scope: CoroutineScope? = null
}

internal class ProbeAnchorNode(var host: ProbeHost) : Modifier.Node() {
    override fun onAttach() { host.anchor = this }
    override fun onDetach() { if (host.anchor === this) host.anchor = null }
}

internal data class ProbeAnchor(val host: ProbeHost) : ModifierNodeElement<ProbeAnchorNode>() {
    override fun create() = ProbeAnchorNode(host)
    override fun update(node: ProbeAnchorNode) {
        node.host = host
    }
}
