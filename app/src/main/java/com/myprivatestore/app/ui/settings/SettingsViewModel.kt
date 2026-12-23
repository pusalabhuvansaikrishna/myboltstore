package com.myprivatestore.app.ui.settings

import android.content.Context
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.myprivatestore.app.AppContainer
import com.myprivatestore.app.auth.Account
import com.myprivatestore.app.data.CatalogSource
import com.myprivatestore.app.data.UserSettings
import com.myprivatestore.app.model.DownloadState
import com.myprivatestore.app.network.GitHubError
import com.myprivatestore.app.update.UpdateScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class StorageUsage(val cacheBytes: Long = 0, val iconBytes: Long = 0, val apkBytes: Long = 0)

/** State of the "Edit catalog source" dialog. */
data class SourceEditState(val testing: Boolean = false, val error: String? = null)

data class SettingsUiState(
    val account: Account? = null,
    val authNotice: String? = null,
    val catalogSource: CatalogSource? = null,
    val customSource: Boolean = false,
    val settings: UserSettings = UserSettings(),
    val storage: StorageUsage = StorageUsage(),
    val notificationsAllowed: Boolean = true,
    val appVersion: String = "",
    val rateLimitRemaining: Long? = null,
    val sourceEdit: SourceEditState = SourceEditState(),
)

class SettingsViewModel(private val container: AppContainer, private val appContext: Context) : ViewModel() {

    private val storage = MutableStateFlow(StorageUsage())
    private val notificationsAllowed = MutableStateFlow(container.updateNotifier.canNotify())
    private val sourceEdit = MutableStateFlow(SourceEditState())

    private val messages = Channel<String>(Channel.BUFFERED)
    val messageFlow = messages.receiveAsFlow()

    private val appVersion: String = try {
        val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        "${info.versionName} ($code)"
    } catch (_: Exception) {
        "unknown"
    }

    private val authInfo = combine(container.auth.account, container.auth.notice) { a, n -> a to n }
    private val local = combine(storage, notificationsAllowed, sourceEdit) { s, n, e -> Triple(s, n, e) }

    val uiState: StateFlow<SettingsUiState> = combine(
        authInfo, container.settingsStore.settings, container.settingsStore.catalogSource, local,
    ) { auth, settings, source, l ->
        SettingsUiState(
            account = auth.first,
            authNotice = auth.second,
            catalogSource = source,
            customSource = container.settingsStore.isCustomSource,
            settings = settings,
            storage = l.first,
            notificationsAllowed = l.second,
            appVersion = appVersion,
            rateLimitRemaining = container.gitHubClient.lastRateLimitRemaining,
            sourceEdit = l.third,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState(appVersion = appVersion))

    init {
        refreshStorage()
    }

    fun refreshStorage() {
        viewModelScope.launch {
            storage.value = withContext(Dispatchers.IO) {
                StorageUsage(
                    cacheBytes = container.storeRepository.cacheSizeBytes(),
                    iconBytes = container.iconRepository.sizeBytes(),
                    apkBytes = container.downloads.storageBytes(),
                )
            }
            notificationsAllowed.value = container.updateNotifier.canNotify()
        }
    }

    fun signOut() {
        viewModelScope.launch {
            container.signOut()
            messages.send("Signed out. Private apps and their cached data were removed from this device.")
            refreshStorage()
        }
    }

    /** Validates, test-loads and then saves a new catalog location. */
    fun saveCatalogSource(ownerRepo: String, path: String, onSaved: () -> Unit) {
        if (sourceEdit.value.testing) return
        val candidate = CatalogSource.of(ownerRepo, path)
        if (candidate == null) {
            sourceEdit.value = SourceEditState(error = "Enter the repository as owner/repo and a relative file path such as catalog.json.")
            return
        }
        viewModelScope.launch {
            sourceEdit.value = SourceEditState(testing = true)
            try {
                val catalog = container.storeRepository.testSource(candidate)
                container.settingsStore.setCatalogSource(candidate)
                sourceEdit.value = SourceEditState()
                messages.send("Catalog loaded: ${catalog.apps.size} app(s) registered in \"${catalog.storeName}\".")
                onSaved()
            } catch (e: GitHubError) {
                sourceEdit.value = SourceEditState(error = e.userMessage)
            }
        }
    }

    fun resetCatalogSource() {
        container.settingsStore.setCatalogSource(null)
        viewModelScope.launch { messages.send("Catalog location reset to the built-in default.") }
    }

    fun clearSourceError() {
        sourceEdit.value = SourceEditState()
    }

    fun clearCache() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                container.storeRepository.clearCache()
                container.iconRepository.clear()
            }
            messages.send("Cached catalog, release information and icons cleared. The current list stays visible until the next refresh.")
            refreshStorage()
        }
    }

    fun deleteDownloadedApks() {
        viewModelScope.launch {
            val active = container.downloads.states.value.values.any {
                it is DownloadState.Downloading || it == DownloadState.Verifying || it == DownloadState.Resolving
            }
            if (active) {
                messages.send("A download is in progress. Cancel it first.")
                return@launch
            }
            withContext(Dispatchers.IO) { container.downloads.deleteDownloadedApks() }
            messages.send("Downloaded APKs deleted.")
            refreshStorage()
        }
    }

    fun resetAll() {
        viewModelScope.launch { container.resetAll() }
    }

    fun setUpdateChecks(enabled: Boolean) {
        container.settingsStore.update { it.copy(updateChecksEnabled = enabled) }
        val settings = container.settingsStore.settings.value
        if (enabled) UpdateScheduler.schedule(appContext, settings.updateIntervalHours) else UpdateScheduler.cancel(appContext)
        notificationsAllowed.value = container.updateNotifier.canNotify()
    }

    fun setInterval(hours: Int) {
        if (hours !in UserSettings.INTERVAL_CHOICES) return
        container.settingsStore.update { it.copy(updateIntervalHours = hours) }
        if (container.settingsStore.settings.value.updateChecksEnabled) UpdateScheduler.schedule(appContext, hours)
    }

    fun setDetailedNotifications(enabled: Boolean) {
        container.settingsStore.update { it.copy(detailedNotifications = enabled) }
    }

    fun onNotificationPermissionResult() {
        notificationsAllowed.value = container.updateNotifier.canNotify()
    }
}
