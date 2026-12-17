package org.novrin.parent.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.novrin.parent.Tab
import org.novrin.parent.auth.SignIn
import org.novrin.parent.data.CodeOutcome
import org.novrin.parent.data.DeviceList
import org.novrin.parent.data.DevicesSource
import org.novrin.parent.data.EnrolCode
import org.novrin.parent.data.SignedOutException
import org.novrin.parent.domain.Devices
import java.io.IOException
import kotlin.coroutines.CoroutineContext

/** One device row on the Devices tab, in the words the website's list uses. */
data class DeviceLineUi(
    val id: String,
    /** "Android phone · Pixel 7". */
    val title: String,
    val health: Devices.Health,
    /** "Last seen 5 min ago · battery 80%", or "Waiting to be set up" for a device added but not set up. */
    val detail: String,
    /** The not-protected warning for a device in use; null when protected or not reported. */
    val warning: String?,
    /** Added but not set up yet: the line offers "Get a new code" and "Cancel". */
    val pending: Boolean = false,
)

/** A waiting device's line in a list says this, as its status does. */
const val WAITING_LINE = "Waiting to be set up"

data class ChildDevicesUi(val childId: String, val name: String, val devices: List<DeviceLineUi>)

/** Each child, in the family's order, with their devices (a device whose child is not in the list is left out, as on the website). */
fun groupDevices(list: DeviceList, nowMs: Long): List<ChildDevicesUi> = list.children.map { child ->
    ChildDevicesUi(child.id, child.name, list.devices.filter { it.childId == child.id }.map { d ->
        val released = d.id in list.released
        DeviceLineUi(
            id = d.id,
            title = (Devices.PLATFORM_LABELS[d.platform] ?: d.platform) + (d.model?.let { " · $it" } ?: ""),
            health = Devices.health(d.ownerStatus, d.lastSeen, released, nowMs),
            detail = if (d.ownerStatus == "pending") WAITING_LINE
            else "Last seen ${Devices.relativeTime(d.lastSeen, nowMs)}" + (d.battery?.let { " · battery $it%" } ?: ""),
            warning = Devices.protectionNote(d.ownerStatus, d.protected, released)?.takeUnless { it.ok }?.text,
            pending = d.ownerStatus == "pending",
        )
    })
}

/** The Devices tab: the cached list, refreshing, and the "Add a device" dialog. */
class DevicesListState(
    private val source: DevicesSource,
    private val scope: CoroutineScope,
    private val onSignedOut: suspend () -> Unit,
    /** Called with the new device's set-up code once it is created; the app opens its page. */
    private val onCreated: (EnrolCode) -> Unit,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    data class State(
        val list: DeviceList? = null,
        val loading: Boolean = false,
        val error: String? = null,
        val addOpen: Boolean = false,
        /** The child the add dialog starts with chosen (opened from that child's page), or null. */
        val addChildId: String? = null,
        val adding: Boolean = false,
        val addError: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun refresh(): Job? {
        if (_state.value.loading) return null
        _state.update { it.copy(loading = true) }
        return scope.launch { load() }
    }

    private suspend fun load() {
        try {
            val list = withContext(io) { source.list() }
            _state.update { it.copy(list = list, loading = false, error = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SignedOutException) {
            signedOut()
        } catch (_: IOException) {
            _state.update { it.copy(loading = false, error = SignIn.OFFLINE) }
        } catch (_: Exception) {
            _state.update { it.copy(loading = false, error = "Something went wrong loading your devices. Pull down to try again.") }
        }
    }

    /** Opens "Add a device", with [childId] already chosen when given. */
    fun openAdd(childId: String? = null) = _state.update { it.copy(addOpen = true, addChildId = childId, addError = null) }

    fun closeAdd() = _state.update { if (it.adding) it else it.copy(addOpen = false, addChildId = null, addError = null) }

    /** Creates a device waiting to be set up for [childId] ("android" or "windows"), then hands it to [onCreated]. */
    fun addDevice(childId: String?, platform: String): Job? {
        val s = _state.value
        if (s.adding) return null
        val child = s.list?.children?.firstOrNull { it.id == childId }
        if (child == null) {
            _state.update { it.copy(addError = "Choose a child.") }
            return null
        }
        _state.update { it.copy(adding = true, addError = null) }
        return scope.launch {
            try {
                when (val r = withContext(io) { source.addDevice(child, platform) }) {
                    is CodeOutcome.Ok -> {
                        _state.update { it.copy(adding = false, addOpen = false, addChildId = null) }
                        onCreated(r.code)
                        if (!_state.value.loading) {
                            _state.update { it.copy(loading = true) }
                            load()
                        }
                    }
                    is CodeOutcome.Failed -> _state.update { it.copy(adding = false, addError = r.message) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: SignedOutException) {
                signedOut()
            }
        }
    }

    /** Signing out forgets the list. */
    fun reset() {
        _state.value = State()
    }

    private suspend fun signedOut() {
        reset()
        onSignedOut()
    }
}

/**
 * Which child "Add a device" starts with: the [preselected] one once it is in the list (nothing while it is not, never
 * another child in its place), else the only child if there is just one, else none.
 */
internal fun initialAddChild(preselected: String?, childIds: List<String>): String? =
    if (preselected != null) preselected.takeIf { it in childIds } else childIds.singleOrNull()

/** Where back goes once "Add a device" is left: the tab it was opened from, so a child's page is not lost under Devices. */
internal fun addDeviceReturnTab(from: Tab): Tab? = from.takeIf { it != Tab.DEVICES }

/** The tab shown after leaving Add a device or the device page it opened: [returnTo] if set, else where the parent is. */
internal fun backFromAddDevice(current: Tab, returnTo: Tab?): Tab = returnTo ?: current

/**
 * The back-navigation memory of "Add a device": which tab it was opened from. Plain Kotlin so the sequences are unit-tested.
 * Choosing a tab forgets it; [openAdd] must forget first and remember after, or the memory would be lost at once.
 */
internal class AddDeviceNav {
    private var returnTo: Tab? = null

    /** The parent chose [tab] themselves: nothing to return to. */
    fun select(tab: Tab): Tab {
        returnTo = null
        return tab
    }

    /** "Add a device" opened from [from]: the Devices tab, remembering where back goes. */
    fun openAdd(from: Tab): Tab {
        select(Tab.DEVICES)
        returnTo = addDeviceReturnTab(from)
        return Tab.DEVICES
    }

    /** Add a device (or the device page it opened) is left while [current] is shown: the tab to show now. */
    fun leave(current: Tab): Tab {
        val tab = backFromAddDevice(current, returnTo)
        returnTo = null
        return tab
    }
}
