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
import org.novrin.parent.auth.SignIn
import org.novrin.parent.data.ChildNameRow
import org.novrin.parent.data.DataSource
import org.novrin.parent.data.SignedOutException
import org.novrin.parent.domain.DataRules
import org.novrin.parent.domain.ScheduleRules
import org.novrin.parent.domain.ScheduleRules.Checked
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/**
 * The Data limits page for one child at a time (the website's /data), on mobile data: today's and this month's usage
 * against the limits, the limits themselves, Strict mode's allowed apps and per-app limits. Each save writes one
 * data_rule row (DataSource.save, which tells the phones), then re-reads the child's rules.
 */
class DataScreenState(
    private val source: DataSource,
    private val scope: CoroutineScope,
    private val onSignedOut: suspend () -> Unit,
    initialChildId: String? = null,
    private val io: CoroutineContext = Dispatchers.IO,
    private val today: () -> String = { DataRules.lagosDate(System.currentTimeMillis()) },
) {
    data class AppUsageRow(val pkg: String, val name: String, val mb: Double)

    data class State(
        val children: List<ChildNameRow> = emptyList(),
        val childId: String? = null,
        /** The child's mobile-data rules; null until loaded. */
        val rules: List<DataRules.StoredRule>? = null,
        val todayUsage: List<DataRules.Usage> = emptyList(),
        val monthUsage: List<DataRules.Usage> = emptyList(),
        val reported: List<ScheduleRules.Reported> = emptyList(),
        /** The day (YYYY-MM-DD, Lagos) the usage was read for. */
        val day: String = "",
        val loading: Boolean = false,
        val error: String? = null,
        val saving: Boolean = false,
        val message: String? = null,
    ) {
        val childName get() = children.firstOrNull { it.id == childId }?.name
        val labels get() = DataRules.appLabels(reported)
        val limits get() = rules.orEmpty().filter { it.rule.kind != "per_app" && it.rule.kind != "strict_allow" }
        val appLimits get() = rules.orEmpty().filter { it.rule.kind == "per_app" }
        val strictOn get() = rules.orEmpty().any { it.rule.kind == "strict_allow" }
        val allowRows get() = DataRules.allowRows(reported, rules.orEmpty().filter { it.rule.kind == "strict_allow" })
        val dayLimit get() = if (day.isEmpty()) null else DataRules.dayLimit(rules.orEmpty().map { it.rule }, day)
        val monthLimit get() = rules.orEmpty().firstOrNull { it.rule.kind == "monthly" }?.rule?.limitMb
        val todayMb get() = todayUsage.sumOf { it.bytes } / DataRules.BYTES_PER_MB
        val monthMb get() = monthUsage.sumOf { it.bytes } / DataRules.BYTES_PER_MB
        /** Today's usage per app, biggest first, named as the phones report them. */
        val usageToday get() = labels.let { l -> DataRules.usageByApp(todayUsage).map { AppUsageRow(it.app, DataRules.appName(l, it.app), it.mb) } }
        /** Whether any phone has sent its app list yet. */
        val hasApps get() = reported.isNotEmpty()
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
        _state.update { State(children = it.children, childId = id, loading = true) }
        return scope.launch { load() }
    }

    internal suspend fun load() {
        val gen = loads.incrementAndGet()
        _state.update { it.copy(loading = true) }
        guard({ e -> if (gen == loads.get()) _state.update { it.copy(loading = false, error = e ?: "Something went wrong loading the data limits. Pull down to try again.") } }) {
            val wanted = _state.value.childId
            val day = today()
            val loaded = withContext(io) {
                val children = source.children()
                val id = wanted?.takeIf { w -> children.any { it.id == w } } ?: children.firstOrNull()?.id
                val data = id?.let {
                    Loaded(
                        source.rules(it, NETWORK), source.usage(it, NETWORK, day, day),
                        source.usage(it, NETWORK, DataRules.monthStart(day), day), source.apps(it),
                    )
                }
                Triple(children, id, data)
            }
            val (children, id, data) = loaded
            if (gen != loads.get()) return@guard // a newer load (another child chosen meanwhile) shows its own
            _state.update {
                it.copy(
                    children = children, childId = id, rules = data?.rules ?: emptyList(), todayUsage = data?.today.orEmpty(),
                    monthUsage = data?.month.orEmpty(), reported = data?.apps.orEmpty(), day = day, loading = false, error = null,
                )
            }
        }
    }

    /** Saves a limit (daily, date, weekday, weekly, monthly or window) from the form's fields, on mobile data. */
    fun saveLimit(form: DataRules.Form): Submitted = checked(form.copy(network = NETWORK))

    /**
     * Adds a per-app limit: [pick] is an app chosen from the list this screen loaded (it must be on it), else [typed] is
     * the app's package typed in.
     */
    fun addAppLimit(pick: String, typed: String, limitMb: String): Submitted {
        val p = pick.trim()
        if (p.isNotEmpty() && p !in pickablePackages()) return Submitted(mapOf("app" to NOT_LISTED))
        return checked(DataRules.Form("per_app", NETWORK, limitMb = limitMb, app = typed, pick = p))
    }

    /** Allows [pkg] on mobile data in Strict mode (one strict_allow rule), or stops allowing it (deletes its rule). */
    fun setAllowed(pkg: String, allowed: Boolean): Submitted {
        if (allowed) return checked(DataRules.Form("strict_allow", NETWORK, app = pkg))
        val id = _state.value.rules.orEmpty().firstOrNull { it.rule.kind == "strict_allow" && it.rule.app == pkg }?.id ?: return Submitted()
        return remove(id)
    }

    fun remove(ruleId: String): Submitted = write { childId -> source.remove(childId, ruleId) }

    fun messageShown() = _state.update { it.copy(message = null) }

    private fun pickablePackages() = DataRules.pickable(_state.value.reported, showSystem = true).map { it.pkg }.toSet()

    private fun checked(form: DataRules.Form): Submitted =
        when (val c = DataRules.check(form, _state.value.reported.map { it.pkg }.toSet())) {
            is Checked.Errors -> Submitted(c.errors)
            is Checked.Ok -> write { childId -> source.save(childId, c.value) }
        }

    /** Runs one save or delete (which tells the phones), then re-reads the child's rules. */
    private fun write(call: (String) -> Boolean): Submitted {
        val childId = _state.value.childId ?: return Submitted()
        if (_state.value.saving) return Submitted()
        _state.update { it.copy(saving = true) }
        return Submitted(
            job = scope.launch {
                guard({ e -> _state.update { it.copy(saving = false, message = e ?: ScheduleLabels.NOT_SAVED) } }) {
                    val told = withContext(io) { call(childId) }
                    val message = if (told) ScheduleLabels.SAVED else ScheduleLabels.NOT_TOLD
                    // Saved: a failed re-read still says so, and the next pull shows the rules.
                    val rules = try {
                        withContext(io) { source.rules(childId, NETWORK) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: IOException) {
                        null
                    }
                    _state.update {
                        if (it.childId != childId) it.copy(saving = false)
                        else it.copy(saving = false, rules = rules ?: it.rules, message = message)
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

    private data class Loaded(
        val rules: List<DataRules.StoredRule>, val today: List<DataRules.Usage>, val month: List<DataRules.Usage>, val apps: List<ScheduleRules.Reported>,
    )

    companion object {
        /** The page shows mobile data only, as the website does. */
        const val NETWORK = "mobile"
        const val NOT_LISTED = "That app is not on the phone's list. Choose it again, or type its name below."
    }
}
