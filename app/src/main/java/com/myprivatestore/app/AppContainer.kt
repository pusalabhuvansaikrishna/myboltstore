package com.myprivatestore.app

import android.content.Context
import android.os.Build
import android.util.Log
import com.myprivatestore.app.auth.Account
import com.myprivatestore.app.auth.AuthManager
import com.myprivatestore.app.data.SettingsStore
import com.myprivatestore.app.data.StoreCache
import com.myprivatestore.app.download.ApkStorage
import com.myprivatestore.app.download.DownloadCoordinator
import com.myprivatestore.app.installation.PackageInfoReader
import com.myprivatestore.app.network.GitHubAuthClient
import com.myprivatestore.app.network.GitHubClient
import com.myprivatestore.app.network.HttpClients
import com.myprivatestore.app.repository.IconRepository
import com.myprivatestore.app.repository.StoreRepository
import com.myprivatestore.app.security.CredentialStore
import com.myprivatestore.app.security.KeystoreTokenCipher
import com.myprivatestore.app.update.UpdateNotifier
import com.myprivatestore.app.update.UpdateScheduler
import com.myprivatestore.app.util.isOnline as deviceIsOnline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Top-level session state that decides between the welcome screen and the store. */
sealed interface SessionState {
    data object Loading : SessionState
    /** First run: offer "Sign in with GitHub" or "Continue without signing in". */
    data class NeedsOnboarding(val notice: String? = null) : SessionState
    /** The store is usable; [account] is null when browsing public apps without signing in. */
    data class Ready(val account: Account?) : SessionState
}

/** Manual dependency container; one instance per process, owned by [MyPrivateStoreApp]. */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settingsStore = SettingsStore(appContext)
    val packageReader = PackageInfoReader(appContext)
    val updateNotifier = UpdateNotifier(appContext)

    // Debug builds log redacted request lines/headers only; release builds log nothing.
    private val httpLogger: ((String) -> Unit)? = if (BuildConfig.DEBUG) { msg -> Log.d("MPS-HTTP", msg) } else null
    private val apiHttp = HttpClients.createApiClient(HttpClients.GITHUB_API_BASE, httpLogger)
    private val downloadHttp = HttpClients.createDownloadClient(apiHttp, httpLogger)
    private val webHttp = HttpClients.createWebClient(apiHttp, httpLogger)
    val gitHubClient = GitHubClient(apiHttp, downloadHttp)

    val auth = AuthManager(
        store = CredentialStore(appContext, KeystoreTokenCipher()),
        authClient = GitHubAuthClient(webHttp),
        api = gitHubClient,
    )

    val isOnline: () -> Boolean = { deviceIsOnline(appContext) }

    val storeRepository = StoreRepository(
        client = gitHubClient,
        cache = StoreCache(File(appContext.noBackupFilesDir, "store-cache")),
        tokens = auth,
        source = { settingsStore.catalogSource.value },
        isOnline = isOnline,
        supportedAbis = Build.SUPPORTED_ABIS.toList(),
        learnedPackages = { settingsStore.learnedPackages() },
    )
    val iconRepository = IconRepository(gitHubClient, File(appContext.cacheDir, "icons"), auth, { settingsStore.catalogSource.value }, isOnline)
    val apkStorage = ApkStorage(File(appContext.cacheDir, "apks"))
    val downloads = DownloadCoordinator(
        context = appContext,
        client = gitHubClient,
        packages = packageReader,
        storage = apkStorage,
        tokens = auth,
        repository = storeRepository,
        learnPackage = { app, pkg ->
            settingsStore.learnPackage(StoreRepository.learnKey(app.entry), pkg)
            storeRepository.applyLearnedPackages()
        },
        isOnline = isOnline,
        scope = appScope,
    )

    private val _session = MutableStateFlow<SessionState>(SessionState.Loading)
    val session: StateFlow<SessionState> = _session.asStateFlow()
    private val sessionMutex = Mutex()

    init {
        // When a session ends (sign-out, expiry, revocation, account switch) nothing fetched with
        // it may remain visible: drop its cache scope, icons and downloads.
        auth.onSessionEnded = { ended ->
            downloads.clearAll()
            storeRepository.clearScope(ended.scope)
            storeRepository.reset()
            iconRepository.clear()
            settingsStore.lastNotifiedUpdates = null
        }
        appScope.launch {
            auth.account.collect { account ->
                val current = _session.value
                if (current is SessionState.Ready) _session.value = SessionState.Ready(account)
                else if (current is SessionState.NeedsOnboarding && account != null) {
                    settingsStore.onboardingDone = true
                    _session.value = SessionState.Ready(account)
                }
            }
        }
    }

    /** Loads the stored session once. */
    suspend fun ensureSessionLoaded() = sessionMutex.withLock {
        if (_session.value is SessionState.Loading) {
            auth.load()
            val account = auth.account.value
            _session.value = if (account == null && !settingsStore.onboardingDone) {
                SessionState.NeedsOnboarding(auth.notice.value)
            } else {
                SessionState.Ready(account)
            }
        }
    }

    /** "Continue without signing in" on the welcome screen. */
    fun completeOnboarding() {
        settingsStore.onboardingDone = true
        _session.value = SessionState.Ready(auth.account.value)
    }

    suspend fun signOut() = auth.signOut()

    /** Removes the session, settings, caches, downloads, scheduled work and notifications. */
    suspend fun resetAll() = sessionMutex.withLock {
        auth.signOut()
        withContext(Dispatchers.IO) {
            downloads.clearAll()
            UpdateScheduler.cancel(appContext)
            updateNotifier.cancel()
            storeRepository.clearCache()
            storeRepository.reset()
            iconRepository.clear()
            apkStorage.deleteAll()
            settingsStore.clear()
        }
        auth.clearNotice()
        _session.value = SessionState.NeedsOnboarding()
    }
}
