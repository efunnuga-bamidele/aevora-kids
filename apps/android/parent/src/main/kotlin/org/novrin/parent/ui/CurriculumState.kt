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
import org.novrin.parent.data.CurriculumIndex
import org.novrin.parent.data.CurriculumSource
import org.novrin.parent.data.SignedOutException
import org.novrin.parent.domain.Curriculum
import java.io.IOException
import kotlin.coroutines.CoroutineContext

/** The read-only Curriculum page (the website's /curriculum): choose a class, then a subject and a term, and see its 13 weeks. */
class CurriculumState(
    private val source: CurriculumSource,
    private val scope: CoroutineScope,
    private val onSignedOut: suspend () -> Unit,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    data class State(
        val index: CurriculumIndex? = null,
        val classCode: String? = null,
        val subjectId: String? = null,
        val term: Int? = null,
        /** The chosen term's weeks; null until loaded. */
        val weeks: List<Curriculum.TermWeek>? = null,
        val loading: Boolean = false,
        val error: String? = null,
    ) {
        val classSubjects get() = index?.subjects.orEmpty().filter { it.classLevel == classCode }
        val subject get() = classSubjects.firstOrNull { it.id == subjectId }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var termJob: Job? = null

    fun refresh(): Job? {
        if (_state.value.loading) return null
        _state.update { it.copy(loading = true) }
        return scope.launch {
            guard {
                val i = withContext(io) { source.index() }
                _state.update { it.copy(index = i, loading = false, error = null) }
                if (_state.value.term != null) loadTerm()
            }
        }
    }

    fun selectClass(code: String) = _state.update { it.copy(classCode = code, subjectId = null, term = null, weeks = null) }.also { termJob?.cancel() }

    fun selectSubject(id: String) = _state.update { it.copy(subjectId = id, term = null, weeks = null) }.also { termJob?.cancel() }

    fun selectTerm(term: Int): Job? {
        if (_state.value.subject == null) return null
        _state.update { it.copy(term = term, weeks = null) }
        return loadTerm()
    }

    private fun loadTerm(): Job? {
        val s = _state.value
        val subjectId = s.subject?.id ?: return null
        val term = s.term ?: return null
        termJob?.cancel()
        return scope.launch {
            guard {
                val weeks = withContext(io) { source.term(subjectId, term) }
                _state.update { if (it.subjectId == subjectId && it.term == term) it.copy(weeks = weeks, error = null) else it }
            }
        }.also { termJob = it }
    }

    private suspend fun guard(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: SignedOutException) {
            onSignedOut()
        } catch (e: Exception) {
            val msg = if (e is IOException) SignIn.OFFLINE else "Something went wrong loading the curriculum. Pull down to try again."
            _state.update { it.copy(loading = false, error = msg) }
        }
    }
}
