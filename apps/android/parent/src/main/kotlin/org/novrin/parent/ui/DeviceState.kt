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
import org.novrin.parent.data.CodeOutcome
import org.novrin.parent.data.CommandRow
import org.novrin.parent.data.DeviceDetail
import org.novrin.parent.data.DevicesRepository
import org.novrin.parent.data.EnrolCode
import org.novrin.parent.data.DevicesSource
import org.novrin.parent.data.Outcome
import org.novrin.parent.data.SignedOutException
import org.novrin.parent.domain.DeviceCommands
import org.novrin.parent.domain.Devices
import java.text.Normalizer
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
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

/** The website's "Lost or replaced?" and "Delete" questions (components/DeviceControls.tsx OwnerActions, DeviceEnrol.tsx). */
enum class OwnerAction(val confirm: Confirm) {
    LOST(Confirm("Mark lost", "Mark this device as lost? Lock it too if you can.", "Yes, mark lost", "Cancel")),
    RETIRE(Confirm("Retire", "Retire this device? It will stop receiving commands. This cannot be undone here.", "Yes, retire", "Cancel", danger = true)),
    REMOVE(
        Confirm(
            "Remove device",
            "Remove this device from the family? It stops syncing and can't be controlled from here. " +
                "If it showed as Protected, the app stays on the phone until the phone is factory reset.",
            "Yes, remove it", "Keep it", danger = true,
        ),
    ),
    DELETE_PENDING(
        Confirm(
            "Cancel this device",
            "Stop waiting for this device? It was never set up, so nothing changes on any phone or laptop. Its setup code stops working.",
            "Yes, cancel it", "Keep it", danger = true,
        ),
    ),
}

/** One line of the command history: "Bonus 30 min", "5 min ago", and its status chip. */
data class HistoryLineUi(val id: String, val label: String, val time: String, val status: Devices.Health)

/** The command history, latest first, in the website's words. */
fun commandHistory(commands: List<CommandRow>, nowMs: Long): List<HistoryLineUi> =
    commands.sortedByDescending { OffsetDateTime.parse(it.createdAt).toInstant() }.map {
        HistoryLineUi(it.id, DeviceCommands.describe(it.kind, it.payloadValues()), Devices.relativeTime(it.createdAt, nowMs), DeviceCommands.commandStatus(it.status))
    }

/**
 * A set-up code as shown: "1234 5678" and "Works until 14:30 (expires in 30 min). Use it once.", or, once expired,
 * "Expired — get a new code." (then Get a new code is the way on), or [linked] once the device has used it.
 */
data class SetupCodeUi(val code: String, val line: String, val expired: Boolean, val linked: Boolean = false)

const val LINKED_TITLE = "Done — this device is linked"
const val EXPIRED_LINE = "Expired — get a new code."

/** [ownerStatus] is the device's as last read: "active" while a code is showing means the device used it. */
fun setupCode(
    code: EnrolCode,
    nowMs: Long,
    ownerStatus: String = "pending",
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): SetupCodeUi {
    val shown = DeviceCommands.formatEnrolCode(code.code)
    if (ownerStatus == "active") return SetupCodeUi(shown, "$LINKED_TITLE.", expired = false, linked = true)
    val expiresAt = OffsetDateTime.parse(code.expiresAt).toInstant()
    val leftMs = expiresAt.toEpochMilli() - nowMs
    if (leftMs <= 0) return SetupCodeUi(shown, EXPIRED_LINE, expired = true)
    val until = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(expiresAt.atZone(zone))
    val minutes = (leftMs + 59_999) / 60_000
    return SetupCodeUi(shown, "Works until $until (expires in $minutes min). Use it once.", expired = false)
}

/**
 * The child's Windows account name as the website suggests it (apps/parent/lib/devices.ts, shared/test-vectors/windows-user-name.json):
 * the first word of the name, accents turned into plain letters, lowercase, letters and digits only, at most 20, else "child".
 */
fun windowsUserName(childName: String?): String {
    val first = childName.orEmpty().trim().split(Regex("\\s+")).first()
    val plain = Normalizer.normalize(first, Normalizer.Form.NFD).filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' }
    return plain.lowercase(Locale.ROOT).take(20).ifEmpty { "child" }
}

/** The exact installer line for a Windows laptop, with the code filled in, for the Copy button. */
fun windowsInstallLine(code: EnrolCode): String =
    "powershell -ExecutionPolicy Bypass -File .\\Install-NovrinKids.ps1 -ChildUser ${windowsUserName(code.childName)} -EnrolCode \"${DeviceCommands.formatEnrolCode(code.code)}\""

/** What to do next with the code, on the child's device, in plain words. */
fun setupSteps(code: EnrolCode): String = if (code.platform == "windows") {
    "On the laptop, sign in to your own administrator account. Open PowerShell as Administrator in the Novrin folder and run this line. " +
        "If the child's Windows account has another name, change ${windowsUserName(code.childName)} to that name."
} else {
    "On the child's phone, open Novrin Kids and tap Enter setup code. Then type this code."
}

/** What a "Get a new code" or "Cancel" tap on a waiting device's line in a list asks the device's page to do once it has loaded. */
enum class PendingStep { NEW_CODE, CANCEL }

/** What "Open SMS app" hands to Android: an ACTION_SENDTO to [uri] with [body] as the message. */
data class SmsIntentData(val uri: String, val body: String)

/** The SMS app's address for the device's number ("smsto:" with no number, so the parent picks it), and the exact text. */
fun smsIntent(number: String?, text: String) = SmsIntentData("smsto:" + number?.filter { it.isDigit() || it == '+' }.orEmpty(), text)

/** The offline unlock code while shown: the code (null while loading), when it changes (device clock), or an error. */
data class OfflineCodeUi(val code: String? = null, val untilMs: Long? = null, val error: String? = null)

/** One device's page: its data (re-read on the auto-refresh timing), the controls, the confirm question and the result to show. */
class DeviceScreenState(
    val deviceId: String,
    private val source: DevicesSource,
    private val scope: CoroutineScope,
    private val onSignedOut: suspend () -> Unit,
    /** The code from Add a device, shown at once on the new device's page. */
    initialCode: EnrolCode? = null,
    /** Called once the device is removed or deleted: the app goes back to Devices. */
    private val onLeft: () -> Unit = {},
    private val io: CoroutineContext = Dispatchers.IO,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    /** Done once, after the first load, if the device is still waiting to be set up. */
    private var firstStep: PendingStep? = null,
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
        /** The set-up code being shown, for a device not set up yet. */
        val code: EnrolCode? = null,
        val codeBusy: Boolean = false,
        /** The offline unlock code, while the parent has asked to see it; null when hidden. */
        val offline: OfflineCodeUi? = null,
        /** The SMS text to send ("NOVRIN LOCK 123456"), once made. */
        val sms: String? = null,
        val smsBusy: Boolean = false,
        /** The lost / retire / remove / delete question waiting for the parent's yes. */
        val asking: OwnerAction? = null,
        val ownerBusy: Boolean = false,
    )

    private val _state = MutableStateFlow(State(code = initialCode))
    private var offlineJob: Job? = null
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
            val step = firstStep
            if (step != null && detail != null) {
                firstStep = null
                if (detail.device.ownerStatus == "pending") when (step) {
                    PendingStep.NEW_CODE -> newCode()?.join()
                    PendingStep.CANCEL -> ask(OwnerAction.DELETE_PENDING)
                }
            }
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

    /** Shows [text] once, as a snackbar. */
    fun say(text: String) = _state.update { it.copy(message = text) }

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

    /** "Get a new code": a fresh set-up code for a device not set up yet (the old one stops working). */
    fun newCode(): Job? {
        val s = _state.value
        val d = s.detail ?: return null
        if (s.codeBusy) return null
        _state.update { it.copy(codeBusy = true) }
        return scope.launch {
            guard({ _state.update { it.copy(codeBusy = false) } }) {
                when (val r = withContext(io) { source.renewCode(d.device, d.child) }) {
                    is CodeOutcome.Ok -> _state.update { it.copy(codeBusy = false, code = r.code) }
                    is CodeOutcome.Failed -> _state.update { it.copy(codeBusy = false, message = r.message) }
                }
            }
        }
    }

    fun hideCode() = _state.update { it.copy(code = null) }

    /** "Show offline code": reads the device's secret once and works the code out again at each 30-s boundary until hidden. */
    fun showOfflineCode(): Job? {
        if (offlineJob?.isActive == true) return null
        _state.update { it.copy(offline = OfflineCodeUi()) }
        return scope.launch {
            guard({ _state.update { it.copy(offline = OfflineCodeUi(error = SignIn.OFFLINE)) } }) {
                val secret = withContext(io) { source.totpSecret(deviceId) }
                if (secret == null) {
                    _state.update { it.copy(offline = OfflineCodeUi(error = "Could not make a code. Please try again.")) }
                    return@guard
                }
                while (true) {
                    val now = nowMs()
                    val (code, left) = DevicesRepository.offlineCode(secret, now)
                    _state.update { it.copy(offline = OfflineCodeUi(code, now + left)) }
                    sleep(left)
                }
            }
        }.also { offlineJob = it }
    }

    fun hideOfflineCode() = leave()

    /** Leaving the page (or the app going to the background): the offline code is hidden and forgotten. */
    fun leave() {
        offlineJob?.cancel()
        offlineJob = null
        _state.update { it.copy(offline = null) }
    }

    /** "Get SMS code": the exact text for [choice] (DeviceCommands.SMS_CHOICES), with a fresh one-time code. */
    fun makeSms(choice: String, amount: String): Job? {
        if (_state.value.smsBusy) return null
        _state.update { it.copy(smsBusy = true, sms = null) }
        return scope.launch {
            guard({ _state.update { it.copy(smsBusy = false) } }) {
                when (val r = withContext(io) { source.smsText(deviceId, choice, amount) }) {
                    is Outcome.Done -> _state.update { it.copy(smsBusy = false, sms = r.message) }
                    is Outcome.Failed -> _state.update { it.copy(smsBusy = false, message = r.message) }
                }
            }
        }
    }

    /** A tap on Mark lost, Retire, Remove device or Delete: nothing changes until [confirmOwner]. */
    fun ask(action: OwnerAction) = _state.update { it.copy(asking = action) }

    fun cancelAsk() = _state.update { it.copy(asking = null) }

    fun confirmOwner(): Job? {
        val s = _state.value
        val action = s.asking ?: return null
        val d = s.detail ?: return null
        if (s.ownerBusy) return null
        _state.update { it.copy(asking = null, ownerBusy = true) }
        return scope.launch {
            guard({ _state.update { it.copy(ownerBusy = false) } }) {
                val r = withContext(io) {
                    when (action) {
                        OwnerAction.LOST -> source.setOwnerStatus(deviceId, "lost")
                        OwnerAction.RETIRE -> source.setOwnerStatus(deviceId, "retired")
                        OwnerAction.REMOVE -> source.removeDevice(deviceId)
                        OwnerAction.DELETE_PENDING -> source.deletePending(d.device)
                    }
                }
                when (r) {
                    is Outcome.Failed -> _state.update { it.copy(ownerBusy = false, message = r.message) }
                    is Outcome.Done -> {
                        _state.update { it.copy(ownerBusy = false) }
                        if (action == OwnerAction.REMOVE || action == OwnerAction.DELETE_PENDING) onLeft() else load()
                    }
                }
            }
        }
    }

    /** Runs [block]; a lost session signs out, no connection says so and calls [offline]. */
    private suspend fun guard(offline: () -> Unit, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: SignedOutException) {
            onSignedOut()
        } catch (_: IOException) {
            offline()
            _state.update { it.copy(message = it.message ?: SignIn.OFFLINE) }
        }
    }
}
