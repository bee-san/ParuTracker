package app.parutracker.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.parutracker.data.auth.EnrollmentRepository
import app.parutracker.data.auth.SessionCleanupIssue
import app.parutracker.data.auth.SessionResetResult
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class SessionResetAction {
    DISCONNECT,
    CHANGE_SERVER,
}

sealed interface SessionResetUiState {
    data object Idle : SessionResetUiState
    data class Running(val action: SessionResetAction) : SessionResetUiState
    data class Completed(
        val action: SessionResetAction,
        val cleanupIssues: Set<SessionCleanupIssue>,
    ) : SessionResetUiState
    data class Failed(val action: SessionResetAction) : SessionResetUiState
}

@HiltViewModel
class SettingsSessionViewModel @Inject constructor(
    private val enrollmentRepository: EnrollmentRepository,
) : ViewModel() {
    private val _state = MutableStateFlow<SessionResetUiState>(SessionResetUiState.Idle)
    val state: StateFlow<SessionResetUiState> = _state.asStateFlow()

    fun reset(action: SessionResetAction) {
        if (_state.value is SessionResetUiState.Running) return
        _state.value = SessionResetUiState.Running(action)
        viewModelScope.launch {
            _state.value = runCatching {
                val result = when (action) {
                    SessionResetAction.DISCONNECT -> enrollmentRepository.disconnect()
                    SessionResetAction.CHANGE_SERVER -> enrollmentRepository.changeServer()
                }
                SessionResetUiState.Completed(action, result.cleanupIssues())
            }.getOrElse {
                SessionResetUiState.Failed(action)
            }
        }
    }

    fun consumeCompletion() {
        if (_state.value is SessionResetUiState.Completed) {
            _state.value = SessionResetUiState.Idle
        }
    }
}

private fun SessionResetResult.cleanupIssues(): Set<SessionCleanupIssue> = when (this) {
    is SessionResetResult.Cleared -> cleanupIssues
    SessionResetResult.NoActiveSession,
    is SessionResetResult.ActiveSessionChanged,
    -> emptySet()
}
