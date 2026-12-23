package app.kuthuri.shared

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.kuthuri.domain.AuthException
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.AuthState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class SignInModel(private val auth: AuthGateway) : ViewModel() {
    val state: StateFlow<AuthState> = auth.state
    val busy: StateFlow<Boolean> field = MutableStateFlow(false)
    val error: StateFlow<StepError?> field = MutableStateFlow<StepError?>(null)

    /** An error belongs to the [step] that caused it and must not show on the next one. */
    data class StepError(val step: AuthState, val message: String)

    fun submit(step: suspend AuthGateway.() -> Unit) {
        if (busy.value) return
        busy.value = true
        error.value = null
        val current = state.value
        viewModelScope.launch {
            try {
                auth.step()
            } catch (e: AuthException) {
                error.value = StepError(current, e.message.orEmpty())
            } finally {
                busy.value = false
            }
        }
    }
}
