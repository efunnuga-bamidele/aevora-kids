package org.novrin.parent.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.novrin.parent.auth.SignIn
import org.novrin.parent.data.DeviceDetail
import org.novrin.parent.data.DevicesSource
import org.novrin.parent.data.Outcome
import org.novrin.parent.data.SignedOutException
import org.novrin.parent.domain.DeviceCommands
import java.io.IOException
import kotlin.coroutines.CoroutineContext

/** The question asked before a command is sent, in the website's words (components/DeviceControls.tsx). */
data class Confirm(val title: String, val text: String, val yes: String, val no: String, val danger: Boolean = false)

/** A control on the device page: the command it sends, the question asked first (if any), and what to say once sent. */
data class DeviceAction(
    val kind: String,
    val input: Map<String, String> = emptyMap(),
    val confirm: Confirm? = null,
    val sentMessage: String? = null,
)

/** The device page's buttons, as the website's CommandPanel, LocateButton, SetupModePanel and ReleasePhone. */
object DeviceActions {
    fun lock(deviceName: String) = DeviceAction(
        "lock",
        confirm = Confirm("Lock", "Lock $deviceName now? The child will not be able to use it until you unlock it.", "Yes, lock", "Cancel"),
    )
    val unlock = DeviceAction("unlock")
    val applyRules = DeviceAction("apply_rules")
    fun bedtime(on: Boolean) = DeviceAction("bedtime", mapOf("on" to on.toString()))
    fun bonus(minutes: String) = DeviceAction("bonus", mapOf("minutes" to minutes))
    fun data(mode: String) = DeviceAction("data", mapOf("mode" to mode))
    fun addData(mb: String) = DeviceAction("data", mapOf("mode" to "add", "mb" to mb))
    val locate = DeviceAction("locate")
    fun setupMode(minutes: Int) = DeviceAction("setup_mode", mapOf("minutes" to minutes.toString()))

    const val RELEASE_TITLE = "Remove Novrin from this phone"
    const val RELEASE_TEXT = "The phone goes back to normal: all limits are lifted and Novrin Kids can then be uninstalled. " +
        "Use this for a test phone or a phone you're passing on. The phone must be online to receive it."
    val release = DeviceAction(
        "release",
        confirm = Confirm(RELEASE_TITLE, RELEASE_TEXT, "Yes, remove Novrin", "Keep Novrin", danger = true),
        sentMessage = "Sent. When the phone next connects it lifts all limits and lets go of Novrin Kids. " +
            "Then uninstall Novrin Kids from the phone's Settings and remove the device here.",
    )
}

/** One device's page: its data (re-read on the auto-refresh timing), the controls, the confirm question and the result to show. */
class DeviceScreenState(
    val deviceId: String,
    private val source: DevicesSource,
    private val scope: CoroutineScope,
    private val onSignedOut: suspend () -> Unit,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    data class State(
        val detail: DeviceDetail? = null,
        val loading: Boolean = false,
        val error: String? = null,
        /** The device is gone (deleted, or not this family's). */
        val gone: Boolean = false,
        /** The kind of the command being sent; the controls wait while it is set. */
        val sending: String? = null,
        /** The command waiting for the parent's yes. */
        val confirming: DeviceAction? = null,
        /** A result to show once, as a snackbar. */
        val message: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun refresh(): Job? {
        if (_state.value.loading) return null
        _state.update { it.copy(loading = true) }
        return scope.launch { load() }
    }

    internal suspend fun load() {
        _state.update { it.copy(loading = true) }
        try {
            val detail = withContext(io) { source.detail(deviceId) }
            _state.update { it.copy(detail = detail, gone = detail == null, loading = false, error = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SignedOutException) {
            onSignedOut()
        } catch (_: IOException) {
            _state.update { it.copy(loading = false, error = SignIn.OFFLINE) }
        } catch (_: Exception) {
            _state.update { it.copy(loading = false, error = "Something went wrong loading this device. Pull down to try again.") }
        }
    }

    /** Every 4 s while a command is on its way to the device, else every 30 s (DeviceCommands.refreshDelayMs). */
    fun refreshDelayMs(): Long = DeviceCommands.refreshDelayMs(_state.value.detail?.waiting == true)

    /** Re-reads the page on [refreshDelayMs] for as long as the caller (the screen, while shown) keeps it running. */
    suspend fun autoRefresh(): Nothing {
        while (true) {
            delay(refreshDelayMs())
            if (!_state.value.loading) load()
        }
    }

    /** A tap on a control: a command that needs a yes waits for [confirm]; the rest are sent now. */
    fun request(action: DeviceAction): Job? {
        if (action.confirm != null) {
            _state.update { it.copy(confirming = action) }
            return null
        }
        return issue(action)
    }

    fun confirm(): Job? {
        val action = _state.value.confirming ?: return null
        _state.update { it.copy(confirming = null) }
        return issue(action)
    }

    fun cancel() = _state.update { it.copy(confirming = null) }

    fun messageShown() = _state.update { it.copy(message = null) }

    private fun issue(action: DeviceAction): Job? {
        if (_state.value.sending != null) return null
        _state.update { it.copy(sending = action.kind) }
        return scope.launch {
            try {
                when (val r = withContext(io) { source.sendCommand(deviceId, action.kind, action.input) }) {
                    is Outcome.Done -> {
                        _state.update { it.copy(sending = null, message = action.sentMessage ?: r.message ?: "Sent.") }
                        load()  // shows the command waiting, which speeds the auto-refresh up
                    }
                    is Outcome.Failed -> _state.update { it.copy(sending = null, message = r.message) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: SignedOutException) {
                onSignedOut()
            }
        }
    }
}
