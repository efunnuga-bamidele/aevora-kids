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
import org.novrin.parent.data.ChildDetail
import org.novrin.parent.data.ChildFormOptions
import org.novrin.parent.data.ChildrenList
import org.novrin.parent.data.ChildrenSource
import org.novrin.parent.data.SaveOutcome
import org.novrin.parent.data.SignedOutException
import org.novrin.parent.domain.ChildForm
import java.io.IOException
import java.time.Year
import kotlin.coroutines.CoroutineContext

/** The Children tab: the list, an open child's page, and the add / edit form on top. */
class ChildrenState(
    private val source: ChildrenSource,
    private val scope: CoroutineScope,
    private val onSignedOut: suspend () -> Unit,
    private val io: CoroutineContext = Dispatchers.IO,
    private val thisYear: () -> Int = { Year.now().value },
) {
    data class ListState(val list: ChildrenList? = null, val loading: Boolean = false, val error: String? = null)

    data class PageState(val childId: String, val detail: ChildDetail? = null, val loading: Boolean = false, val error: String? = null, val gone: Boolean = false)

    /** The form's fields as typed; [picks] is one subject id per choose_group, [optional] the ticked optional subjects. */
    data class FormState(
        /** null when adding a child. */
        val childId: String?,
        val options: ChildFormOptions? = null,
        val loadError: String? = null,
        val name: String = "",
        val birthYear: String = "",
        val profile: String = "",
        val classLevel: String = "",
        val picks: Map<String, String> = emptyMap(),
        val optional: Set<String> = emptySet(),
        /** The website's field errors ("name", "pick_religion", …), and "form" for a refused save. */
        val errors: Map<String, String> = emptyMap(),
        val saving: Boolean = false,
    )

    private val _list = MutableStateFlow(ListState())
    val list: StateFlow<ListState> = _list.asStateFlow()
    private val _page = MutableStateFlow<PageState?>(null)
    val page: StateFlow<PageState?> = _page.asStateFlow()
    private val _form = MutableStateFlow<FormState?>(null)
    val form: StateFlow<FormState?> = _form.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    /** A result to show once, as a snackbar. */
    val message: StateFlow<String?> = _message.asStateFlow()

    fun refresh(): Job? {
        if (_list.value.loading) return null
        _list.update { it.copy(loading = true) }
        return scope.launch {
            guard({ e -> _list.update { it.copy(loading = false, error = e ?: "Something went wrong loading your children. Pull down to try again.") } }) {
                val l = withContext(io) { source.list() }
                _list.value = ListState(l)
            }
        }
    }

    fun open(childId: String): Job? {
        _page.value = PageState(childId)
        return refreshPage()
    }

    fun refreshPage(): Job? {
        val p = _page.value ?: return null
        if (p.loading) return null
        _page.value = p.copy(loading = true)
        return scope.launch {
            guard({ e -> _page.update { it?.copy(loading = false, error = e ?: "Something went wrong loading this child. Pull down to try again.") } }) {
                val d = withContext(io) { source.detail(p.childId) }
                _page.update { if (it?.childId == p.childId) it.copy(detail = d, gone = d == null, loading = false, error = null) else it }
            }
        }
    }

    fun closePage() {
        _page.value = null
    }

    /** "Add child": an empty form, as the website's /children/new. */
    fun startAdd(): Job? = startForm(FormState(childId = null), emptyList())

    /** "Edit": the open child's details and this session's subjects, ticked as the website's edit form ticks them. */
    fun startEdit(): Job? {
        val d = _page.value?.detail ?: return null
        val c = d.child
        return startForm(FormState(c.id, name = c.name, birthYear = c.birthYear?.toString().orEmpty(), profile = c.profileType, classLevel = c.classLevel), d.subjectIds)
    }

    private fun startForm(initial: FormState, chosen: List<String>): Job {
        _form.value = initial
        return scope.launch {
            guard({ e -> _form.update { it?.copy(loadError = e ?: "Could not load the class list. Please try again.") } }) {
                val options = withContext(io) { source.formOptions() }
                _form.update { f ->
                    if (f == null) return@update null
                    val ofClass = options.subjects.filter { it.classLevel == f.classLevel }
                    f.copy(
                        options = options, loadError = null,
                        picks = ofClass.filter { !it.chooseGroup.isNullOrEmpty() && it.id in chosen }.associate { it.chooseGroup!! to it.id },
                        optional = ofClass.filter { it.category == "optional" && it.chooseGroup.isNullOrEmpty() && it.id in chosen }.map { it.id }.toSet(),
                    )
                }
            }
        }
    }

    fun closeForm() {
        _form.value = null
    }

    fun setName(v: String) = _form.update { it?.copy(name = v) }
    fun setBirthYear(v: String) = _form.update { it?.copy(birthYear = v.filter(Char::isDigit).take(4)) }
    fun setProfile(v: String) = _form.update { it?.copy(profile = v) }

    /** Another class has other subjects: its picks start empty, as on the website. */
    fun setClass(code: String) = _form.update { if (it == null || it.classLevel == code) it else it.copy(classLevel = code, picks = emptyMap(), optional = emptySet()) }
    fun pick(group: String, subjectId: String) = _form.update { it?.copy(picks = it.picks + (group to subjectId)) }
    fun toggleOptional(subjectId: String) = _form.update { it?.copy(optional = if (subjectId in it.optional) it.optional - subjectId else it.optional + subjectId) }

    /** "Add child" / "Save changes": the website's checks first; only a valid form is sent. */
    fun save(): Job? {
        val f = _form.value ?: return null
        val options = f.options ?: return null
        if (f.saving) return null
        val input = when (val r = ChildForm.parse(fields(f), options.levels.map { it.code }, options.subjects, thisYear())) {
            is ChildForm.Result.Invalid -> {
                _form.value = f.copy(errors = r.errors)
                return null
            }
            is ChildForm.Result.Ok -> r.value
        }
        _form.value = f.copy(errors = emptyMap(), saving = true)
        return scope.launch {
            guard({ e -> _form.update { it?.copy(saving = false, errors = mapOf("form" to (e ?: SignIn.OFFLINE))) } }) {
                val out = withContext(io) { if (f.childId == null) source.add(input) else source.update(f.childId, input) }
                when (out) {
                    is SaveOutcome.Failed -> _form.update { it?.copy(saving = false, errors = mapOf("form" to out.message)) }
                    is SaveOutcome.Saved -> {
                        _form.value = null
                        if (f.childId == null) {
                            _message.value = "Added ${input.name}. Now add their phone or laptop."
                            out.childId?.let { open(it) }
                        } else {
                            _message.value = "Saved the changes."
                            refreshPage()
                        }
                        refresh()
                    }
                }
            }
        }
    }

    fun messageShown() {
        _message.value = null
    }

    /** Signing out forgets everything shown here. */
    fun reset() {
        _list.value = ListState()
        _page.value = null
        _form.value = null
        _message.value = null
    }

    /** Runs [block]; a lost session signs out; no connection calls [failed] with the offline words, anything else with null. */
    private suspend fun guard(failed: (String?) -> Unit, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: SignedOutException) {
            onSignedOut()
        } catch (_: IOException) {
            failed(SignIn.OFFLINE)
        } catch (_: Exception) {
            failed(null)
        }
    }

    companion object {
        /** The form as the website's FormData would send it. */
        fun fields(f: FormState): List<Pair<String, String>> = buildList {
            add("name" to f.name)
            add("birth_year" to f.birthYear)
            add("profile_type" to f.profile)
            add("class_level" to f.classLevel)
            for ((g, id) in f.picks) add("pick_$g" to id)
            for (id in f.optional) add("optional" to id)
        }
    }
}
