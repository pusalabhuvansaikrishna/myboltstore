package com.myprivatestore.app.ui.signin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.myprivatestore.app.AppContainer
import com.myprivatestore.app.SessionState
import com.myprivatestore.app.auth.Account
import com.myprivatestore.app.network.DevicePoll
import com.myprivatestore.app.network.GitHubError
import com.myprivatestore.app.security.GitHubToken
import com.myprivatestore.app.security.InputValidation
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Progress of "Sign in with GitHub" (OAuth device flow). */
sealed interface DeviceFlowState {
    data object Idle : DeviceFlowState
    data object Requesting : DeviceFlowState
    /** Show [userCode]; the user enters it at [verificationUri] (https://github.com/login/device). */
    data class WaitingForUser(val userCode: String, val verificationUri: String, val expiresAtMillis: Long) : DeviceFlowState
    data object Completing : DeviceFlowState
    data class Failed(val message: String) : DeviceFlowState
}

data class SignInUiState(
    val fromSettings: Boolean = false,
    val deviceFlowAvailable: Boolean = false,
    val deviceFlow: DeviceFlowState = DeviceFlowState.Idle,
    val account: Account? = null,
    val notice: String? = null,
    val tokenSectionOpen: Boolean = false,
    val tokenVisible: Boolean = false,
    val tokenError: String? = null,
    val tokenAdvice: String? = null,
    val tokenBusy: Boolean = false,
) {
    val busy: Boolean
        get() = tokenBusy || deviceFlow == DeviceFlowState.Requesting || deviceFlow == DeviceFlowState.Completing ||
            deviceFlow is DeviceFlowState.WaitingForUser
}

/**
 * Sign-in screen logic. A typed token is held only in this ViewModel's memory, never in
 * SavedStateHandle/rememberSaveable (saved state can be written to disk by the system).
 */
class SignInViewModel(private val container: AppContainer, fromSettings: Boolean) : ViewModel() {

    private val _state = MutableStateFlow(
        SignInUiState(
            fromSettings = fromSettings,
            deviceFlowAvailable = container.auth.deviceFlowAvailable,
            account = container.auth.account.value,
            notice = (container.session.value as? SessionState.NeedsOnboarding)?.notice ?: container.auth.notice.value,
            tokenSectionOpen = !container.auth.deviceFlowAvailable,
        )
    )
    val state: StateFlow<SignInUiState> = _state.asStateFlow()

    private val _token = MutableStateFlow("")
    val token: StateFlow<String> = _token.asStateFlow()

    private var job: Job? = null

    init {
        viewModelScope.launch { container.auth.account.collect { a -> _state.update { it.copy(account = a) } } }
    }

    // ------------------------------------------------------------------ device flow

    fun startDeviceFlow(onSignedIn: () -> Unit) {
        if (_state.value.busy || !container.auth.deviceFlowAvailable) return
        job = viewModelScope.launch {
            _state.update { it.copy(deviceFlow = DeviceFlowState.Requesting) }
            val code = try {
                if (!container.isOnline()) throw GitHubError.NetworkUnavailable()
                container.auth.startDeviceFlow()
            } catch (e: GitHubError) {
                _state.update { it.copy(deviceFlow = DeviceFlowState.Failed(e.userMessage)) }
                return@launch
            }
            if (!code.verificationUri.startsWith("https://github.com/")) {
                _state.update { it.copy(deviceFlow = DeviceFlowState.Failed("GitHub returned an unexpected sign-in address.")) }
                return@launch
            }
            val expiresAt = System.currentTimeMillis() + code.expiresIn * 1000L
            _state.update { it.copy(deviceFlow = DeviceFlowState.WaitingForUser(code.userCode, code.verificationUri, expiresAt)) }
            var interval = code.interval.coerceAtLeast(5)
            while (System.currentTimeMillis() < expiresAt) {
                delay(interval * 1000L)
                val poll = try {
                    container.auth.pollDeviceFlow(code.deviceCode)
                } catch (e: GitHubError) {
                    // Transient network problems while the user is in the browser: keep polling.
                    if (e.kind == GitHubError.Kind.NETWORK || e.kind == GitHubError.Kind.SERVER) continue
                    _state.update { it.copy(deviceFlow = DeviceFlowState.Failed(e.userMessage)) }
                    return@launch
                }
                when (poll) {
                    DevicePoll.Pending -> Unit
                    is DevicePoll.SlowDown -> interval = maxOf(poll.interval, interval + 5)
                    is DevicePoll.Authorized -> {
                        _state.update { it.copy(deviceFlow = DeviceFlowState.Completing) }
                        try {
                            container.auth.completeDeviceFlow(poll.token)
                            _state.update { it.copy(deviceFlow = DeviceFlowState.Idle, notice = null) }
                            onSignedIn()
                        } catch (e: GitHubError) {
                            _state.update { it.copy(deviceFlow = DeviceFlowState.Failed(e.userMessage)) }
                        } catch (_: Exception) {
                            _state.update { it.copy(deviceFlow = DeviceFlowState.Failed("The sign-in could not be stored securely on this device. Try again.")) }
                        }
                        return@launch
                    }
                    DevicePoll.Expired -> {
                        _state.update { it.copy(deviceFlow = DeviceFlowState.Failed("The code expired before it was entered. Start again.")) }
                        return@launch
                    }
                    DevicePoll.Denied -> {
                        _state.update { it.copy(deviceFlow = DeviceFlowState.Failed("Authorization was cancelled on GitHub.")) }
                        return@launch
                    }
                    is DevicePoll.Failed -> {
                        _state.update { it.copy(deviceFlow = DeviceFlowState.Failed(poll.message)) }
                        return@launch
                    }
                }
            }
            _state.update { it.copy(deviceFlow = DeviceFlowState.Failed("The code expired before it was entered. Start again.")) }
        }
    }

    fun cancelDeviceFlow() {
        job?.cancel()
        _state.update { it.copy(deviceFlow = DeviceFlowState.Idle) }
    }

    // ------------------------------------------------------------------ personal access token

    fun toggleTokenSection() = _state.update { it.copy(tokenSectionOpen = !it.tokenSectionOpen) }

    fun onTokenChange(value: String) {
        _token.value = value.trim().take(255)
        _state.update { it.copy(tokenError = null, tokenAdvice = InputValidation.tokenAdvice(_token.value)) }
    }

    fun toggleTokenVisibility() = _state.update { it.copy(tokenVisible = !it.tokenVisible) }

    fun signInWithToken(onSignedIn: () -> Unit) {
        if (_state.value.busy) return
        val text = _token.value
        InputValidation.tokenError(text)?.let { err -> _state.update { it.copy(tokenError = err) }; return }
        job = viewModelScope.launch {
            _state.update { it.copy(tokenBusy = true, tokenError = null) }
            try {
                if (!container.isOnline()) throw GitHubError.NetworkUnavailable()
                container.auth.signInWithToken(GitHubToken(text))
                _token.value = ""
                _state.update { it.copy(tokenBusy = false, tokenVisible = false, notice = null) }
                onSignedIn()
            } catch (e: GitHubError) {
                val msg = if (e is GitHubError.InvalidToken) "GitHub rejected this token. It may be mistyped, expired or revoked." else e.userMessage
                _state.update { it.copy(tokenBusy = false, tokenError = msg) }
            } catch (_: Exception) {
                _state.update { it.copy(tokenBusy = false, tokenError = "The token could not be stored securely on this device. Try again.") }
            }
        }
    }

    // ------------------------------------------------------------------ other

    fun continueWithoutSignIn() = container.completeOnboarding()

    override fun onCleared() {
        _token.value = ""
    }
}
