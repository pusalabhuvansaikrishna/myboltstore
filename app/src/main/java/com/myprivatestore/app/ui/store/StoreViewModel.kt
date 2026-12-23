package com.myprivatestore.app.ui.store

import android.content.Intent
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.myprivatestore.app.AppContainer
import com.myprivatestore.app.auth.Account
import com.myprivatestore.app.data.CatalogParser
import com.myprivatestore.app.download.InstallStep
import com.myprivatestore.app.model.AppStatus
import com.myprivatestore.app.model.CatalogApp
import com.myprivatestore.app.model.DownloadState
import com.myprivatestore.app.model.InstalledState
import com.myprivatestore.app.model.InvalidCatalogEntry
import com.myprivatestore.app.model.PrimaryAction
import com.myprivatestore.app.model.StatusMapper
import com.myprivatestore.app.model.StoreApp
import com.myprivatestore.app.network.GitHubError
import com.myprivatestore.app.repository.CatalogState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One row in the store list / the subject of the details screen. */
data class AppItem(
    val app: StoreApp,
    val installed: InstalledState,
    val download: DownloadState,
    val status: AppStatus,
    val action: PrimaryAction,
)

/** Search text and selected category. */
data class StoreFilters(val query: String = "", val category: String? = null)

data class StoreUiState(
    val loading: Boolean = true,
    val storeName: String = CatalogParser.DEFAULT_STORE_NAME,
    /** Items after search/category filtering. */
    val items: List<AppItem> = emptyList(),
    /** All visible items (unfiltered), e.g. for the details screen. */
    val allItems: List<AppItem> = emptyList(),
    val categories: List<String> = emptyList(),
    val filters: StoreFilters = StoreFilters(),
    val hasCatalog: Boolean = false,
    /** Data is from the on-device cache and may be out of date. */
    val fromCache: Boolean = false,
    val fetchedAtMillis: Long? = null,
    /** Refresh failed but cached data is shown. */
    val refreshError: GitHubError? = null,
    /** Nothing can be shown. */
    val fatalError: GitHubError? = null,
    val invalidEntries: List<InvalidCatalogEntry> = emptyList(),
    val warnings: List<String> = emptyList(),
    val account: Account? = null,
    val authNotice: String? = null,
    /** Private catalog entries hidden because nobody is signed in. */
    val hiddenPrivateCount: Int = 0,
    val refreshingReleases: Boolean = false,
    val updateCount: Int = 0,
) {
    val isEmptyStore: Boolean get() = hasCatalog && allItems.isEmpty()
}

/** Something the UI must launch with an activity-result launcher. */
sealed interface UiCommand {
    data class OpenPermissionSettings(val appId: String, val intent: Intent) : UiCommand
    data class LaunchInstaller(val appId: String, val intent: Intent, val fallback: Intent) : UiCommand
    data class OpenApp(val intent: Intent) : UiCommand
}

/** Shared by the Store and App Details screens (activity-scoped). */
class StoreViewModel(private val container: AppContainer) : ViewModel() {

    private val repository = container.storeRepository
    private val downloads = container.downloads
    private val installed = MutableStateFlow<Map<String, InstalledState>>(emptyMap())
    private val filters = MutableStateFlow(StoreFilters())
    private val deviceSdk = Build.VERSION.SDK_INT

    private val messages = Channel<String>(Channel.BUFFERED)
    val messageFlow = messages.receiveAsFlow()

    private val authInfo = combine(container.auth.account, container.auth.notice) { a, n -> a to n }

    val uiState: StateFlow<StoreUiState> =
        combine(repository.state, installed, downloads.states, filters, authInfo) { catalogState, installedMap, downloadMap, f, auth ->
            buildState(catalogState, installedMap, downloadMap, f, auth.first, auth.second)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StoreUiState())

    val iconLoader: suspend (CatalogApp) -> androidx.compose.ui.graphics.ImageBitmap? = { container.iconRepository.load(it) }

    init {
        viewModelScope.launch {
            if (repository.state.value is CatalogState.Idle) repository.refresh(force = false)
            refreshInstalled()
        }
        // Re-query PackageManager whenever the set of known package names changes.
        viewModelScope.launch {
            repository.state.map { _ -> repository.currentApps.mapNotNull { it.packageName }.toSet() }
                .distinctUntilChanged()
                .collect { refreshInstalled() }
        }
        // Sign-in, sign-out or expiry changes what may be shown: reload for the new identity.
        viewModelScope.launch {
            container.auth.account.map { it?.userId }.distinctUntilChanged().drop(1).collect {
                repository.refresh(force = false)
            }
        }
        // The catalog location was changed in Settings.
        viewModelScope.launch {
            container.settingsStore.catalogSource.drop(1).collect { repository.refresh(force = true) }
        }
    }

    private fun buildState(
        catalogState: CatalogState,
        installedMap: Map<String, InstalledState>,
        downloadMap: Map<String, DownloadState>,
        f: StoreFilters,
        account: Account?,
        notice: String?,
    ): StoreUiState {
        val loaded = when (catalogState) {
            is CatalogState.Loaded -> catalogState
            is CatalogState.Loading -> catalogState.previous
            else -> null
        }
        val loading = catalogState is CatalogState.Loading || catalogState is CatalogState.Idle
        if (loaded == null) {
            return StoreUiState(
                loading = loading,
                fatalError = (catalogState as? CatalogState.Failed)?.error,
                account = account,
                authNotice = notice,
                filters = f,
            )
        }
        val all = loaded.apps.map { app ->
            val inst = app.packageName?.let { installedMap[it] } ?: InstalledState.Unknown
            val dl = downloadMap[app.id] ?: DownloadState.Idle
            val status = StatusMapper.status(app, inst, dl, deviceSdk)
            AppItem(app, inst, dl, status, StatusMapper.action(status, inst))
        }
        val categories = all.map { it.app.entry.category }.distinct().sortedBy { it.lowercase() }
        val category = f.category?.takeIf { it in categories }
        val q = f.query.trim()
        val filtered = all.filter { item ->
            val e = item.app.entry
            (category == null || e.category == category) &&
                (q.isEmpty() || e.name.contains(q, true) || e.description.contains(q, true) ||
                    e.category.contains(q, true) || (item.app.packageName?.contains(q, true) == true))
        }
        return StoreUiState(
            loading = loading,
            storeName = loaded.catalog.storeName,
            items = filtered,
            allItems = all,
            categories = categories,
            filters = f.copy(category = category),
            hasCatalog = true,
            fromCache = loaded.fromCache,
            fetchedAtMillis = loaded.fetchedAtMillis,
            refreshError = loaded.refreshError,
            invalidEntries = loaded.catalog.invalidEntries,
            warnings = loaded.catalog.warnings,
            account = account,
            authNotice = notice,
            hiddenPrivateCount = loaded.hiddenPrivateCount,
            refreshingReleases = loaded.refreshingReleases || catalogState is CatalogState.Loading,
            updateCount = all.count { it.status == AppStatus.UPDATE },
        )
    }

    fun onQueryChange(query: String) = filters.update { it.copy(query = query.take(100)) }

    fun onCategorySelected(category: String?) = filters.update { it.copy(category = category) }

    fun refresh() {
        viewModelScope.launch {
            container.iconRepository.forgetFailures()
            repository.refresh(force = true)
            refreshInstalled()
        }
    }

    /** Called on resume: the user may have installed/uninstalled something meanwhile. */
    fun onResume() {
        viewModelScope.launch {
            refreshInstalled()
            downloads.reconcile()
        }
    }

    private suspend fun refreshInstalled() {
        val packages = repository.currentApps.mapNotNull { it.packageName }.distinct()
        installed.value = withContext(Dispatchers.IO) {
            packages.associateWith { container.packageReader.installedState(it) }
        }
    }

    fun findApp(appId: String): StoreApp? = repository.findApp(appId)

    /** Handles the primary button. Returns a command when an activity must be launched. */
    fun onPrimaryAction(item: AppItem): UiCommand? {
        val app = item.app
        return when (item.action) {
            PrimaryAction.DOWNLOAD, PrimaryAction.UPDATE, PrimaryAction.RETRY -> {
                if (item.status == AppStatus.INSTALL_FAILED && (item.download as? DownloadState.InstallFailed)?.apk != null) {
                    return toCommand(app.id, downloads.prepareInstall(app.id))
                }
                if (!container.isOnline()) {
                    messages.trySend("No network connection. Downloads need an internet connection; cached apps can still be browsed.")
                } else if (!downloads.start(app)) {
                    messages.trySend("${app.name} is already downloading.")
                }
                null
            }
            PrimaryAction.CANCEL -> { downloads.cancel(app.id); null }
            PrimaryAction.INSTALL, PrimaryAction.ALLOW -> toCommand(app.id, downloads.prepareInstall(app.id))
            PrimaryAction.OPEN -> app.packageName?.let { container.packageReader.launchIntent(it) }?.let { UiCommand.OpenApp(it) }
                ?: run { messages.trySend("${app.name} has no launcher screen to open."); null }
            PrimaryAction.NONE_NEWER, PrimaryAction.NONE_INCOMPATIBLE, PrimaryAction.NONE_UNAVAILABLE, PrimaryAction.WAIT -> null
        }
    }

    /** "Download again" on the details screen, e.g. to reinstall the current version. */
    fun download(appId: String) {
        val app = findApp(appId) ?: return
        if (!downloads.start(app)) messages.trySend("${app.name} is already downloading.")
    }

    fun dismiss(appId: String) = downloads.dismiss(appId)

    fun cancel(appId: String) = downloads.cancel(appId)

    val pendingInstallAppId: String? get() = downloads.pendingAppId

    fun onPermissionResult(appId: String): UiCommand? {
        val step = downloads.onPermissionResult(appId)
        if (step == InstallStep.Nothing) {
            messages.trySend("Installation needs permission: Settings > Install unknown apps > Bolt Store > Allow from this source.")
        }
        return toCommand(appId, step)
    }

    fun onInstallerResult(appId: String, resultCode: Int, installResult: Int?) {
        downloads.onInstallerResult(appId, resultCode, installResult)
        viewModelScope.launch { refreshInstalled() }
    }

    fun onInstallerUnavailable(appId: String) = downloads.onInstallerUnavailable(appId)

    fun showMessage(text: String) {
        messages.trySend(text)
    }

    private fun toCommand(appId: String, step: InstallStep): UiCommand? = when (step) {
        is InstallStep.OpenPermissionSettings -> UiCommand.OpenPermissionSettings(appId, step.intent)
        is InstallStep.LaunchInstaller -> UiCommand.LaunchInstaller(appId, step.intent, step.fallback)
        InstallStep.Nothing -> null
    }
}
