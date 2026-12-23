package com.myprivatestore.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.myprivatestore.app.AppContainer
import com.myprivatestore.app.SessionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Screens. A tiny in-memory back stack avoids a navigation library dependency. */
sealed interface Destination {
    /** [fromSettings] = opened from Settings rather than as the first-run welcome screen. */
    data class SignIn(val fromSettings: Boolean = false) : Destination
    data object Store : Destination
    data class Details(val appId: String) : Destination
    data object Guide : Destination
    data object Settings : Destination
}

/** Owns session-driven navigation. Survives configuration changes (ViewModel). */
class MainViewModel(private val container: AppContainer) : ViewModel() {

    val session: StateFlow<SessionState> = container.session

    private val _backStack = MutableStateFlow<List<Destination>>(emptyList())
    val backStack: StateFlow<List<Destination>> = _backStack.asStateFlow()

    private var pendingAppId: String? = null

    init {
        viewModelScope.launch {
            container.ensureSessionLoaded()
            container.session.collect { onSession(it) }
        }
    }

    private fun onSession(state: SessionState) {
        val stack = _backStack.value
        when (state) {
            SessionState.Loading -> Unit
            is SessionState.NeedsOnboarding -> {
                // Keep the guide reachable during onboarding; anything else resets to the welcome screen.
                if (stack.firstOrNull() != Destination.SignIn(false)) _backStack.value = listOf(Destination.SignIn(false))
            }
            is SessionState.Ready -> {
                if (stack.isEmpty() || stack.first() == Destination.SignIn(false)) {
                    _backStack.value = listOfNotNull(Destination.Store, pendingAppId?.let { Destination.Details(it) })
                    pendingAppId = null
                }
            }
        }
    }

    fun navigate(destination: Destination) {
        if (_backStack.value.lastOrNull() != destination) _backStack.value = _backStack.value + destination
    }

    /** Returns false when there is nothing to pop (the activity should finish). */
    fun back(): Boolean {
        val stack = _backStack.value
        if (stack.size <= 1) return false
        _backStack.value = stack.dropLast(1)
        return true
    }

    /** Deep link from an update notification. The id is only used to look up a catalog entry. */
    fun openApp(appId: String) {
        if (session.value is SessionState.Ready && _backStack.value.isNotEmpty()) {
            _backStack.value = listOf(Destination.Store, Destination.Details(appId))
        } else {
            pendingAppId = appId
        }
    }
}
