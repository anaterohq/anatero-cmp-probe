package com.anatero.cmp.probe

import com.anatero.cmp.probe.model.ViewModelRecorder
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Clock

/**
 * Where the app reports what its ViewModels do, for probe's `dumpViewModels`, `getState` and `dumpTrace`. The app
 * calls it from the MVI library's observer, which its dependency injection attaches to each ViewModel, so no
 * ViewModel or screen changes. With `mvi-koin`, in debug builds:
 *
 * ```
 * single<MviObserver> {
 *     val viewModels = get<Probe>().viewModels
 *     object : MviObserver {
 *         override fun onCreated(viewModel: MVIViewModel<*, *>, state: Any?) = viewModels.created(viewModel, state)
 *         override fun onState(viewModel: MVIViewModel<*, *>, old: Any?, new: Any?) = viewModels.state(viewModel, old, new)
 *         override fun onLoadStarted(viewModel: MVIViewModel<*, *>) = viewModels.loadStarted(viewModel)
 *         override fun onLoadStopped(viewModel: MVIViewModel<*, *>, cause: Throwable?) = viewModels.loadStopped(viewModel, cause)
 *         override fun onCleared(viewModel: MVIViewModel<*, *>) = viewModels.cleared(viewModel)
 *     }
 * }
 * ```
 *
 * States are kept as their `toString()`, so a data class shows field by field. Safe to call from any thread.
 */
public interface ProbeViewModels {
    /** [viewModel] has its first [state]. It is named after its class: `HomeViewModel#1`. */
    public fun created(viewModel: Any, state: Any?)

    /** [viewModel]'s state went from [old] to [new]. */
    public fun state(viewModel: Any, old: Any?, new: Any?)

    /** [viewModel]'s `load()` started. */
    public fun loadStarted(viewModel: Any)

    /** [viewModel]'s `load()` stopped: [cause] is null when it completed, a cancellation, or a failure. */
    public fun loadStopped(viewModel: Any, cause: Throwable?)

    /** [viewModel] is gone: its screen left the back stack. */
    public fun cleared(viewModel: Any)
}

internal class RecordingViewModels(private val probe: ProbeState) : ProbeViewModels {

    override fun created(viewModel: Any, state: Any?) {
        probe.viewModels { if (!knows(viewModel)) created(viewModel, nameOf(viewModel), state.toString(), now()) }
    }

    override fun state(viewModel: Any, old: Any?, new: Any?) {
        probe.viewModels {
            known(viewModel, old)
            state(viewModel, old.toString(), new.toString(), now())
        }
    }

    override fun loadStarted(viewModel: Any) {
        probe.viewModels {
            known(viewModel, null)
            loadStarted(viewModel, now())
        }
    }

    override fun loadStopped(viewModel: Any, cause: Throwable?) {
        val cancelled = cause != null && cause::class.simpleName?.contains("Cancellation") == true
        val failure = cause?.takeUnless { cancelled }?.let { "${it::class.simpleName}: ${it.message}" }
        probe.viewModels { loadStopped(viewModel, cancelled, failure, now()) }
        failure?.let { probe.addLog("load() failed in ${viewModel::class.simpleName}: $it") }
    }

    override fun cleared(viewModel: Any) {
        probe.viewModels { cleared(viewModel, now()) }
    }

    /** A ViewModel made before the observer was set shows up at its first report, from then on. */
    private fun ViewModelRecorder.known(viewModel: Any, state: Any?) {
        if (!knows(viewModel)) created(viewModel, nameOf(viewModel), state.toString(), now())
    }

    private fun nameOf(viewModel: Any) = viewModel::class.simpleName ?: "ViewModel"

    private fun now() = Clock.System.now().toEpochMilliseconds()
}

/** One lock for the recorder: ViewModels report from any thread, the tools read from probe's own. */
@OptIn(ExperimentalAtomicApi::class)
internal class SpinLock {
    private val held = AtomicBoolean(false)

    inline fun <T> locked(block: () -> T): T {
        while (!held.compareAndSet(expectedValue = false, newValue = true)) { /* spin */ }
        try {
            return block()
        } finally {
            held.store(false)
        }
    }
}
