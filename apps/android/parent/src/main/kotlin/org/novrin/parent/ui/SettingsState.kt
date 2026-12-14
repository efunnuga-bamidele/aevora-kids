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
import org.novrin.parent.data.Decision
import org.novrin.parent.data.ParentNumber
import org.novrin.parent.data.SettingsSource
import org.novrin.parent.data.SignedOutException
import org.novrin.parent.domain.ParentNumbers
import java.io.IOException
import kotlin.coroutines.CoroutineContext

/** The Settings page (the website's /settings): parent numbers, whether each may send SMS commands, add and remove. */
class SettingsState(
    private val source: SettingsSource,
    private val scope: CoroutineScope,
    private val onSignedOut: suspend () -> Unit,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    data class State(
        val numbers: List<ParentNumber>? = null,
        val loading: Boolean = false,
        val error: String? = null,
        /** A change is being saved, so the buttons wait. */
        val busy: Boolean = false,
        /** Why the number typed could not be added, shown under the field. */
        val phoneError: String? = null,
        /** Counts numbers added, so the screen clears the field after each. */
        val added: Int = 0,
        val notice: String? = null,
        val noticeIsError: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun refresh(): Job? {
        if (_state.value.loading) return null
        _state.update { it.copy(loading = true) }
        return scope.launch {
            guard({ e -> _state.update { it.copy(loading = false, error = e ?: "Something went wrong loading your settings. Pull down to try again.") } }) {
                val n = withContext(io) { source.numbers() }
                _state.update { it.copy(numbers = n, loading = false, error = null) }
            }
        }
    }

    /** Adds a number. A refusal (a bad number, a duplicate, a failed write) shows under the field; success clears it. */
    fun add(raw: String, canSendSmsCommands: Boolean): Job? = change(adding = true) { source.add(raw, canSendSmsCommands) }

    fun setSmsCommands(id: String, can: Boolean): Job? = change(adding = false) { source.setSmsCommands(id, can) }

    fun remove(id: String): Job? = change(adding = false) { source.remove(id) }

    private fun change(adding: Boolean, call: () -> Decision): Job? {
        if (_state.value.busy) return null
        _state.update { it.copy(busy = true, notice = null, phoneError = null) }
        return scope.launch {
            guard({ e -> _state.update { it.copy(busy = false, notice = e ?: ParentNumbers.ERROR, noticeIsError = true) } }) {
                val d = withContext(io) { call() }
                _state.update {
                    when {
                        adding && d.error -> it.copy(busy = false, phoneError = d.message)
                        adding -> it.copy(busy = false, added = it.added + 1, notice = d.message, noticeIsError = false)
                        else -> it.copy(busy = false, notice = d.message, noticeIsError = d.error)
                    }
                }
                if (!d.error) refresh()
            }
        }
    }

    fun reset() {
        _state.value = State()
    }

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
}
