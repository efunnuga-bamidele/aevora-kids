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
import kotlinx.serialization.json.JsonObject
import org.novrin.parent.auth.SignIn
import org.novrin.parent.data.ChildNameRow
import org.novrin.parent.data.ControlsSource
import org.novrin.parent.data.SignedOutException
import org.novrin.parent.domain.DeviceControls
import org.novrin.parent.domain.DeviceControls.Change
import org.novrin.parent.domain.ScheduleRules
import org.novrin.parent.domain.ScheduleRules.Checked
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/**
 * The Phone controls page for one child at a time (the website's /controls): installs, USB file transfer, camera, safe
 * browsing and each app's state. Each save re-reads the child's device_controls, writes that one column with only the
 * changed keys replaced, then tells the child's phones in use to re-sync.
 */
class ControlsScreenState(
    private val source: ControlsSource,
    private val scope: CoroutineScope,
    private val onSignedOut: suspend () -> Unit,
    initialChildId: String? = null,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    data class State(
        val children: List<ChildNameRow> = emptyList(),
        val childId: String? = null,
        /** The stored device_controls; null until loaded. */
        val stored: JsonObject? = null,
        val reported: List<ScheduleRules.Reported> = emptyList(),
        val loading: Boolean = false,
        val error: String? = null,
        val saving: Boolean = false,
        val message: String? = null,
    ) {
        val controls get() = DeviceControls.parse(stored)
        val apps get() = DeviceControls.appRows(reported, controls)
        val childName get() = children.firstOrNull { it.id == childId }?.name
    }

    private val _state = MutableStateFlow(State(childId = initialChildId))
    /** Counts loads: only the latest one may show its result, so a quick switch of child never ends on the old one. */
    private val loads = AtomicInteger()
    val state: StateFlow<State> = _state.asStateFlow()

    fun refresh(): Job? {
        if (_state.value.loading) return null
        _state.update { it.copy(loading = true) }
        return scope.launch { load() }
    }

    fun selectChild(id: String): Job? {
        if (id == _state.value.childId) return null
        _state.update { it.copy(childId = id, stored = null, reported = emptyList(), loading = true) }
        return scope.launch { load() }
    }

    internal suspend fun load() {
        val gen = loads.incrementAndGet()
        _state.update { it.copy(loading = true) }
        guard({ e -> if (gen == loads.get()) _state.update { it.copy(loading = false, error = e ?: "Something went wrong loading the phone controls. Pull down to try again.") } }) {
            val wanted = _state.value.childId
            val loaded = withContext(io) {
                val children = source.children()
                val id = wanted?.takeIf { w -> children.any { it.id == w } } ?: children.firstOrNull()?.id
                Triple(children, id, id?.let { Pair(source.deviceControls(it), source.apps(it)) })
            }
            val (children, id, data) = loaded
            if (gen != loads.get()) return@guard // a newer load (another child chosen meanwhile) shows its own
            _state.update {
                it.copy(
                    children = children, childId = id, stored = data?.first ?: JsonObject(emptyMap()), reported = data?.second.orEmpty(),
                    loading = false, error = null,
                )
            }
        }
    }

    fun setInstalls(value: String): Submitted = checked(DeviceControls.checkInstalls(value))

    fun setFlag(control: String, value: Boolean): Submitted = checked(DeviceControls.checkFlag(control, value))

    fun setApp(pkg: String, state: String, protect: Boolean): Submitted = checked(DeviceControls.checkApp(pkg, state, protect))

    fun ban(pkg: String): Submitted = checked(DeviceControls.checkBan(pkg))

    fun messageShown() = _state.update { it.copy(message = null) }

    private fun checked(c: Checked<Change>): Submitted = when (c) {
        is Checked.Errors -> Submitted(c.errors)
        is Checked.Ok -> save(c.value)
    }

    private fun save(change: Change): Submitted {
        val childId = _state.value.childId ?: return Submitted()
        if (_state.value.saving) return Submitted()
        _state.update { it.copy(saving = true) }
        return Submitted(
            job = scope.launch {
                guard({ e -> _state.update { it.copy(saving = false, message = e ?: ScheduleLabels.NOT_SAVED) } }) {
                    val stored = withContext(io) { source.deviceControls(childId) }
                    val next = when (val p = DeviceControls.patch(stored, change)) {
                        is Checked.Errors -> {
                            _state.update { it.copy(saving = false, stored = stored, message = p.errors.values.first()) }
                            return@guard
                        }
                        is Checked.Ok -> p.value
                    }
                    val told = withContext(io) {
                        source.upsert(childId, "device_controls", next)
                        source.issueToActiveDevices(childId, "apply_rules")
                    }
                    _state.update {
                        if (it.childId != childId) it.copy(saving = false)
                        else it.copy(saving = false, stored = next, message = if (told) ScheduleLabels.SAVED else ScheduleLabels.NOT_TOLD)
                    }
                }
            },
        )
    }

    private suspend fun guard(fail: (String?) -> Unit, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: SignedOutException) {
            onSignedOut()
        } catch (_: IOException) {
            fail(SignIn.OFFLINE)
        } catch (_: Exception) {
            fail(null)
        }
    }
}
