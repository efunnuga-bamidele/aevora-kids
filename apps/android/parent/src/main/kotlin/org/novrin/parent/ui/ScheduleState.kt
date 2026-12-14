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
import org.novrin.parent.data.ScheduleSource
import org.novrin.parent.data.SignedOutException
import org.novrin.parent.domain.DeviceControls
import org.novrin.parent.domain.ScheduleRules
import org.novrin.parent.domain.ScheduleRules.Change
import org.novrin.parent.domain.ScheduleRules.Checked
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/** The words the Schedule screen shows for slot kinds, days and app categories. */
object ScheduleLabels {
    val KINDS = mapOf("bedtime" to "Bedtime", "quiet" to "Quiet time", "school" to "School", "homework" to "Homework", "free" to "Free time")
    val DAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    val CATEGORIES = mapOf("study" to "Study", "fun" to "Fun", "blocked" to "Blocked", "always" to "Always allowed")

    /** "Mon, Tue, Wed · 21:00 to 06:00 (next day)". */
    fun slotLine(s: ScheduleRules.Slot) =
        s.days.joinToString(", ") { DAYS[it - 1] } + " · ${s.from} to ${s.to}" + if (s.pastMidnight) " (next day)" else ""

    const val SAVED = "Saved. Phones get the change next time they connect."
    const val NOT_TOLD = "Saved, but the phones could not be told now. They pick up the change at their next check-in."
    const val NOT_SAVED = "Could not save. Please try again."
}

/** A form tap's answer: the errors to show by field (nothing was saved), or the save that started. */
data class Submitted(val errors: Map<String, String> = emptyMap(), val job: Job? = null)

/**
 * The Schedule and apps page for one child at a time: time slots, app categories and fun time. Each save re-reads the
 * child's rule_set, writes the one column the change touches, then tells the child's phones in use to re-sync.
 */
class ScheduleScreenState(
    private val source: ScheduleSource,
    private val scope: CoroutineScope,
    private val onSignedOut: suspend () -> Unit,
    initialChildId: String? = null,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    data class State(
        val children: List<ChildNameRow> = emptyList(),
        val childId: String? = null,
        val stored: ScheduleRules.Stored? = null,
        val reported: List<ScheduleRules.Reported> = emptyList(),
        val loading: Boolean = false,
        val error: String? = null,
        val saving: Boolean = false,
        /** A result to show once, as a snackbar. */
        val message: String? = null,
    ) {
        val slots get() = ScheduleRules.parseSlots(stored?.modes)
        val categories get() = ScheduleRules.parseCategories(stored?.appCategories)
        val caps get() = ScheduleRules.parseCaps(stored?.dailyCaps)
        val apps get() = ScheduleRules.appRows(reported, categories)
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
        _state.update { it.copy(childId = id, stored = null, reported = emptyList()) }
        _state.update { it.copy(loading = true) }
        return scope.launch { load() }
    }

    internal suspend fun load() {
        val gen = loads.incrementAndGet()
        _state.update { it.copy(loading = true) }
        guard({ e -> if (gen == loads.get()) _state.update { it.copy(loading = false, error = e ?: "Something went wrong loading the schedule. Pull down to try again.") } }) {
            val wanted = _state.value.childId
            val (children, id, stored, apps) = withContext(io) {
                val children = source.children()
                val id = wanted?.takeIf { w -> children.any { it.id == w } } ?: children.firstOrNull()?.id
                Loaded(children, id, id?.let(source::stored), id?.let(source::apps).orEmpty())
            }
            if (gen != loads.get()) return@guard // a newer load (another child chosen meanwhile) shows its own
            _state.update { it.copy(children = children, childId = id, stored = stored, reported = apps, loading = false, error = null) }
        }
    }

    fun addSlot(kind: String, days: List<Int>, from: String, to: String): Submitted =
        checked(ScheduleRules.checkSlot(kind, days.map(Int::toString), from, to)) { listOf(Change.AddSlot(it)) }

    /** Replaces [old] with the edited slot, in one write of the modes column. */
    fun editSlot(old: ScheduleRules.Slot, kind: String, days: List<Int>, from: String, to: String): Submitted =
        checked(ScheduleRules.checkSlot(kind, days.map(Int::toString), from, to)) { listOf(Change.RemoveSlot(old), Change.AddSlot(it)) }

    fun deleteSlot(slot: ScheduleRules.Slot): Submitted = save(listOf(Change.RemoveSlot(slot)))

    /** Sets an app's category; a part of Android can't be Blocked (as on Phone controls, it could stop calls or internet). */
    fun setCategory(pkg: String, category: String): Submitted {
        if (category == "blocked" && ScheduleRules.isProtectedSystemPackage(pkg.trim())) {
            return Submitted(mapOf("package" to DeviceControls.SYSTEM_ERROR))
        }
        return checked(ScheduleRules.checkCategory(pkg, category)) { (p, c) -> listOf(Change.SetCategory(p, c)) }
    }

    /** Fun minutes per day from the two boxes; an empty box is no limit. */
    fun setCaps(schoolDay: String, weekend: String): Submitted =
        checked(ScheduleRules.checkCaps(schoolDay, weekend)) { listOf(Change.SetCaps(it)) }

    fun messageShown() = _state.update { it.copy(message = null) }

    private fun <T> checked(c: Checked<T>, changes: (T) -> List<Change>): Submitted = when (c) {
        is Checked.Errors -> Submitted(c.errors)
        is Checked.Ok -> save(changes(c.value))
    }

    /** Applies [changes] (all to the same column) to the stored row read now, writes that one column, then tells the phones. */
    private fun save(changes: List<Change>): Submitted {
        val childId = _state.value.childId ?: return Submitted()
        if (_state.value.saving) return Submitted()
        _state.update { it.copy(saving = true) }
        return Submitted(
            job = scope.launch {
                guard({ e -> _state.update { it.copy(saving = false, message = e ?: ScheduleLabels.NOT_SAVED) } }) {
                    val stored = withContext(io) { source.stored(childId) }
                    var next = stored
                    var write: Pair<String, JsonObject>? = null
                    for (change in changes) {
                        when (val p = ScheduleRules.patch(next, change)) {
                            is Checked.Errors -> {
                                _state.update { it.copy(saving = false, stored = stored, message = p.errors.values.first()) }
                                return@guard
                            }
                            is Checked.Ok -> {
                                write = p.value
                                next = withColumn(next, p.value.first, p.value.second)
                            }
                        }
                    }
                    val (column, value) = write ?: return@guard
                    val told = withContext(io) {
                        source.upsert(childId, column, value)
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

    /** Runs [block]; a lost session signs out, anything else goes to [fail] with the offline line or null (the caller's words). */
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

    private fun withColumn(s: ScheduleRules.Stored, column: String, value: JsonObject) = when (column) {
        "modes" -> s.copy(modes = value)
        "app_categories" -> s.copy(appCategories = value)
        else -> s.copy(dailyCaps = value)
    }

    private data class Loaded(val children: List<ChildNameRow>, val id: String?, val stored: ScheduleRules.Stored?, val apps: List<ScheduleRules.Reported>)
}
