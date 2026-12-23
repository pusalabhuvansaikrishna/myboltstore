package com.myprivatestore.app.download

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import com.myprivatestore.app.installation.ApkExpectations
import com.myprivatestore.app.installation.ApkValidationResult
import com.myprivatestore.app.installation.ApkValidator
import com.myprivatestore.app.installation.InstallIntents
import com.myprivatestore.app.installation.PackageInfoReader
import com.myprivatestore.app.model.DownloadState
import com.myprivatestore.app.model.InstalledState
import com.myprivatestore.app.model.StoreApp
import com.myprivatestore.app.model.VerifiedApk
import com.myprivatestore.app.network.GitHubClient
import com.myprivatestore.app.network.GitHubError
import com.myprivatestore.app.network.RangeNotSatisfiableException
import com.myprivatestore.app.repository.StoreRepository
import com.myprivatestore.app.repository.TokenProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** What the UI must do next to continue an installation. */
sealed interface InstallStep {
    /** Open Settings > Install unknown apps for Bolt Store. */
    data class OpenPermissionSettings(val intent: Intent) : InstallStep
    /** Launch the system package installer; [fallback] is used if [intent] cannot be resolved. */
    data class LaunchInstaller(val intent: Intent, val fallback: Intent) : InstallStep
    data object Nothing : InstallStep
}

/**
 * Owns the download → verify → install pipeline for every app. Lives in the application
 * container (not in a ViewModel), so downloads and their state survive configuration changes
 * and screen navigation.
 *
 * Why not android.app.DownloadManager: for private repositories the download needs the GitHub
 * token on the first request but must NOT carry it across GitHub's redirect to its storage host,
 * the file must stay in app-private storage, and it is hashed while streaming. DownloadManager
 * can do none of these reliably. Instead this pipeline streams with OkHttp, resumes interrupted
 * downloads with HTTP Range requests, retries transient network failures automatically and
 * checks free space first.
 */
class DownloadCoordinator(
    private val context: Context,
    private val client: GitHubClient,
    private val packages: PackageInfoReader,
    private val storage: ApkStorage,
    private val tokens: TokenProvider,
    private val repository: StoreRepository,
    private val learnPackage: (StoreApp, String) -> Unit,
    private val isOnline: () -> Boolean,
    private val scope: CoroutineScope,
    private val retryDelaysMillis: List<Long> = listOf(2_000, 5_000, 10_000),
) {
    private val _states = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val states: StateFlow<Map<String, DownloadState>> = _states.asStateFlow()

    private val jobs = HashMap<String, Job>()
    private val lock = Any()

    /** App id whose installer/permission screen is currently open (survives activity recreation). */
    @Volatile
    var pendingAppId: String? = null
        private set

    fun state(appId: String): DownloadState = _states.value[appId] ?: DownloadState.Idle

    private fun set(appId: String, state: DownloadState) = _states.update { it + (appId to state) }

    fun isActive(appId: String): Boolean = synchronized(lock) { jobs[appId]?.isActive == true }

    /** Starts (or resumes) a download unless one is already running for this app. Returns false if ignored. */
    fun start(app: StoreApp): Boolean = synchronized(lock) {
        if (jobs[app.id]?.isActive == true) return false
        set(app.id, DownloadState.Resolving)
        val job = scope.launch { runPipeline(app.id) }
        jobs[app.id] = job
        job.invokeOnCompletion { synchronized(lock) { if (jobs[app.id] === job) jobs.remove(app.id) } }
        true
    }

    fun cancel(appId: String) {
        synchronized(lock) { jobs[appId] }?.cancel()
    }

    /** Returns an app to its idle state (e.g. after reading an error) and deletes its files. */
    fun dismiss(appId: String) {
        if (isActive(appId)) return
        storage.deleteFor(appId)
        _states.update { it - appId }
    }

    private suspend fun runPipeline(appId: String) {
        try {
            if (!isOnline()) throw GitHubError.NetworkUnavailable()
            // 1. Re-read the latest release, so a just-published version or a replaced asset is used.
            val app = repository.refreshApp(appId) ?: return fail(appId, "This app is no longer in the catalog.", false)
            val release = app.release ?: throw (app.releaseError ?: GitHubError.NoApkAsset())
            val asset = release.asset
            release.minSdk?.let { min ->
                if (Build.VERSION.SDK_INT < min) {
                    return fail(appId, "This app requires Android API $min; this device has API ${Build.VERSION.SDK_INT}.", true)
                }
            }
            val installed = app.packageName?.let { withContext(Dispatchers.IO) { packages.installedPackage(it) } }
            val declaredCode = release.versionCode
            if (installed != null && declaredCode != null && installed.versionCode >= declaredCode) {
                return fail(appId, "The installed version (versionCode ${installed.versionCode}) is already the same as or newer than the latest release.", true)
            }

            // 2. Space check (part files of other assets of this app are removed first).
            val part = storage.partFile(appId, asset.id)
            val apk = storage.apkFile(appId, asset.id)
            withContext(Dispatchers.IO) {
                storage.deleteFor(appId, keepAssetId = asset.id)
                apk.delete()
                val remaining = (asset.size - part.length().coerceAtMost(asset.size)).coerceAtLeast(0)
                if (storage.usableBytes() < remaining + STORAGE_MARGIN_BYTES) throw GitHubError.InsufficientStorage(remaining + STORAGE_MARGIN_BYTES)
            }

            // 3. Download with resume + automatic retries.
            val token = tokens.currentToken()
            val total = asset.size.takeIf { it > 0 }
            val maxBytes = total ?: MAX_APK_BYTES
            var attempt = 0
            var downloaded: StreamResult? = null
            while (downloaded == null) {
                val resumeFrom = withContext(Dispatchers.IO) {
                    val len = if (part.isFile) part.length() else 0L
                    if (len > 0 && total != null && len < total) len else { part.delete(); 0L }
                }
                set(appId, DownloadState.Downloading(resumeFrom, total))
                try {
                    downloaded = withContext(Dispatchers.IO) {
                        client.downloadAsset(app.entry.repository, asset.id, token, resumeFrom) { source, _, partial ->
                            StreamingFileWriter.write(source, part, maxBytes, if (partial) resumeFrom else 0) { bytes ->
                                set(appId, DownloadState.Downloading(bytes, total))
                            }
                        }
                    }
                } catch (_: RangeNotSatisfiableException) {
                    withContext(Dispatchers.IO) { part.delete() }
                    if (attempt++ >= retryDelaysMillis.size) throw GitHubError.NetworkFailure()
                } catch (e: GitHubError.InvalidToken) {
                    if (token != null) tokens.onUnauthorized(token)
                    throw e
                } catch (e: GitHubError) {
                    val transient = e.kind == GitHubError.Kind.NETWORK || e.kind == GitHubError.Kind.SERVER
                    if (!transient || attempt >= retryDelaysMillis.size) throw e
                    set(appId, DownloadState.Downloading(part.length(), total, reconnecting = true))
                    delay(retryDelaysMillis[attempt++])
                }
            }
            val result: StreamResult = requireNotNull(downloaded)

            // 4. Verify.
            set(appId, DownloadState.Verifying)
            val validation = withContext(Dispatchers.IO) {
                if (!part.renameTo(apk)) throw LocalStorageException()
                val metadata = packages.inspectArchive(apk)
                val currentInstalled = (metadata?.packageName ?: app.packageName)?.let { packages.installedPackage(it) }
                ApkValidator.validate(
                    expect = ApkExpectations(
                        sizeBytes = total,
                        sha256 = release.expectedSha256,
                        packageName = app.entry.packageName ?: release.packageName,
                        versionCode = release.versionCode,
                        signingCertificateSha256 = app.entry.signingCertificateSha256,
                    ),
                    fileSize = apk.length(),
                    sha256 = result.sha256,
                    metadata = metadata,
                    installed = currentInstalled,
                    deviceSdk = Build.VERSION.SDK_INT,
                )
            }
            when (validation) {
                is ApkValidationResult.Valid -> {
                    val m = validation.metadata
                    learnPackage(app, m.packageName)
                    set(appId, DownloadState.ReadyToInstall(VerifiedApk(apk.absolutePath, m.packageName, m.versionCode, m.versionName), validation.warnings))
                }
                is ApkValidationResult.Invalid -> fail(appId, validation.reason, true)
            }
        } catch (e: CancellationException) {
            storage.deleteFor(appId)
            set(appId, DownloadState.Cancelled)
            throw e
        } catch (e: GitHubError) {
            val resumable = e.kind == GitHubError.Kind.NETWORK || e.kind == GitHubError.Kind.SERVER
            fail(appId, e.userMessage, validation = e.kind == GitHubError.Kind.SECURITY, keepPartial = resumable)
        } catch (_: SizeLimitExceededException) {
            fail(appId, "The download was larger than the size GitHub lists for this asset and was rejected.", true)
        } catch (_: LocalStorageException) {
            fail(appId, "The APK could not be saved. Free up storage space and try again.", false)
        } catch (_: java.io.IOException) {
            fail(appId, "The APK could not be saved. Free up storage space and try again.", false)
        } catch (_: SecurityException) {
            fail(appId, "Android refused access while verifying the APK.", true)
        }
    }

    /** Records a failure. Verified/invalid files are deleted; a partial file is kept for resume when useful. */
    private fun fail(appId: String, message: String, validation: Boolean, keepPartial: Boolean = false) {
        if (keepPartial) {
            storage.apkFileNamesFor(appId).forEach { it.delete() }
        } else {
            storage.deleteFor(appId)
        }
        set(appId, DownloadState.Failed(message, validation, resumable = keepPartial))
    }

    // ---------------------------------------------------------------- installation

    private fun apkOf(state: DownloadState): VerifiedApk? = when (state) {
        is DownloadState.ReadyToInstall -> state.apk
        is DownloadState.PermissionRequired -> state.apk
        is DownloadState.InstallRequested -> state.apk
        is DownloadState.InstallFailed -> state.apk
        else -> null
    }

    /** Decides the next installation step for a verified APK. */
    fun prepareInstall(appId: String): InstallStep {
        val apk = apkOf(state(appId))
        val file = apk?.path?.let(::File)
        if (apk == null || file == null || !file.isFile || file.length() <= 0) {
            set(appId, DownloadState.Failed("The verified APK is no longer available. Download it again.", false))
            return InstallStep.Nothing
        }
        pendingAppId = appId
        if (!InstallIntents.canRequestInstalls(context)) {
            set(appId, DownloadState.PermissionRequired(apk))
            return InstallStep.OpenPermissionSettings(InstallIntents.unknownSourcesSettings(context))
        }
        set(appId, DownloadState.InstallRequested(apk))
        return InstallStep.LaunchInstaller(InstallIntents.installIntent(context, file), InstallIntents.viewIntent(context, file))
    }

    /** Called when the user returns from the "Install unknown apps" settings screen. */
    fun onPermissionResult(appId: String): InstallStep {
        pendingAppId = null
        return if (InstallIntents.canRequestInstalls(context)) prepareInstall(appId) else InstallStep.Nothing
    }

    /**
     * Called when the system installer returns. Success is only reported if PackageManager
     * confirms it. [installResult] is the installer's `android.intent.extra.INSTALL_RESULT`.
     */
    fun onInstallerResult(appId: String, resultCode: Int, installResult: Int?) {
        pendingAppId = null
        val apk = apkOf(state(appId))
        if (apk != null && confirmInstalled(appId, apk)) return
        val message = when {
            resultCode == Activity.RESULT_FIRST_USER -> InstallIntents.describeFailure(installResult)
            else -> "Installation was cancelled or has not completed. If you confirmed it, the status will update shortly."
        }
        set(appId, DownloadState.InstallFailed(apk, message))
    }

    fun onInstallerUnavailable(appId: String) {
        pendingAppId = null
        set(appId, DownloadState.InstallFailed(apkOf(state(appId)), "No system package installer was found on this device."))
    }

    /**
     * Re-checks PackageManager for apps waiting on installation (e.g. on resume). Marks the
     * install confirmed and deletes the temporary APK once the expected version is installed.
     */
    fun reconcile() {
        _states.value.forEach { (appId, state) -> apkOf(state)?.let { confirmInstalled(appId, it) } }
    }

    private fun confirmInstalled(appId: String, apk: VerifiedApk): Boolean {
        val installed = packages.installedState(apk.packageName)
        if (installed is InstalledState.Installed && installed.versionCode >= apk.versionCode) {
            storage.deleteFor(appId)
            set(appId, DownloadState.InstallConfirmed(installed.versionCode))
            return true
        }
        return false
    }

    /** Cancels everything and forgets all state (used when the account changes). */
    fun clearAll() {
        synchronized(lock) {
            jobs.values.forEach { it.cancel() }
            jobs.clear()
        }
        pendingAppId = null
        _states.value = emptyMap()
        storage.deleteAll()
    }

    fun storageBytes(): Long = storage.sizeBytes()

    /** Deletes downloaded APKs that are not currently being downloaded. */
    fun deleteDownloadedApks() {
        if (synchronized(lock) { jobs.values.any { it.isActive } }) return
        storage.deleteAll()
        _states.update { map -> map.filterValues { apkOf(it) == null && !(it is DownloadState.Failed && it.resumable) } }
    }

    companion object {
        /** Hard upper bound when the release does not declare a size. */
        const val MAX_APK_BYTES = 2L * 1024 * 1024 * 1024
        /** Head-room kept free on the device besides the APK itself. */
        const val STORAGE_MARGIN_BYTES = 20L * 1024 * 1024
    }
}
