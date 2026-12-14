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
import org.novrin.parent.data.RequestsPage
import org.novrin.parent.data.RequestsSource
import org.novrin.parent.data.SignedOutException
import java.io.IOException
import kotlin.coroutines.CoroutineContext

/** The Requests tab: what is waiting, approve / deny, and what was decided lately. */
class RequestsState(
    private val source: RequestsSource,
    private val scope: CoroutineScope,
    private val onSignedOut: suspend () -> Unit,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    data class State(
        val page: RequestsPage? = null,
        val loading: Boolean = false,
        val error: String? = null,
        /** The request being decided, so its buttons wait. */
        val deciding: String? = null,
        /** The website's notice after a decision, and whether it is an error. */
        val notice: String? = null,
        val noticeIsError: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun refresh(): Job? {
        if (_state.value.loading) return null
        _state.update { it.copy(loading = true) }
        return scope.launch {
            guard({ e -> _state.update { it.copy(loading = false, error = e ?: "Something went wrong loading requests. Pull down to try again.") } }) {
                val p = withContext(io) { source.load() }
                _state.update { it.copy(page = p, loading = false, error = null) }
            }
        }
    }

    fun decide(id: String, approve: Boolean): Job? {
        if (_state.value.deciding != null) return null
        _state.update { it.copy(deciding = id, notice = null) }
        return scope.launch {
            guard({ e -> _state.update { it.copy(deciding = null, notice = e ?: SignIn.OFFLINE, noticeIsError = true) } }) {
                val d = withContext(io) { source.decide(id, approve) }
                _state.update { it.copy(deciding = null, notice = d.message, noticeIsError = d.error) }
                refresh()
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
