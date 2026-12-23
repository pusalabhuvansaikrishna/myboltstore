package com.myprivatestore.app.model

/** What PackageManager says about a catalog package on this device. */
sealed interface InstalledState {
    data object NotInstalled : InstalledState
    data class Installed(val versionCode: Long, val versionName: String?) : InstalledState
    /** PackageManager could not answer, or the package name is not known yet. */
    data object Unknown : InstalledState
}

/** A downloaded APK that passed verification and is ready for the system installer. */
data class VerifiedApk(
    val path: String,
    val packageName: String,
    val versionCode: Long,
    val versionName: String?,
)

/** Per-app download/installation pipeline state, owned by the DownloadCoordinator. */
sealed interface DownloadState {
    data object Idle : DownloadState
    data object Resolving : DownloadState
    data class Downloading(val bytes: Long, val totalBytes: Long?, val reconnecting: Boolean = false) : DownloadState {
        val fraction: Float? get() = totalBytes?.takeIf { it > 0 }?.let { (bytes.toFloat() / it).coerceIn(0f, 1f) }
        val percent: Int? get() = fraction?.let { (it * 100).toInt() }
    }
    data object Verifying : DownloadState
    data class ReadyToInstall(val apk: VerifiedApk, val warnings: List<String>) : DownloadState
    /** [resumable] = a partial file was kept and Retry continues where it stopped. */
    data class Failed(val message: String, val validation: Boolean, val resumable: Boolean = false) : DownloadState
    data object Cancelled : DownloadState
    data class PermissionRequired(val apk: VerifiedApk) : DownloadState
    data class InstallRequested(val apk: VerifiedApk) : DownloadState
    data class InstallConfirmed(val versionCode: Long) : DownloadState
    data class InstallFailed(val apk: VerifiedApk?, val message: String) : DownloadState
}

/** The single status shown for an app card. */
enum class AppStatus(val label: String) {
    NOT_INSTALLED("Not installed"),
    UPDATE("Update available"),
    INSTALLED("Installed"),
    LOCAL_NEWER("Installed version is newer"),
    INCOMPATIBLE("Incompatible with this Android version"),
    UNAVAILABLE("No APK available"),
    RESOLVING("Preparing download"),
    DOWNLOADING("Downloading"),
    VERIFYING("Verifying"),
    READY_TO_INSTALL("Downloaded – ready to install"),
    VALIDATION_FAILED("Verification failed"),
    DOWNLOAD_FAILED("Download failed"),
    CANCELLED("Download cancelled"),
    PERMISSION_REQUIRED("Installation permission required"),
    INSTALL_REQUESTED("Installation requested"),
    INSTALL_FAILED("Installation not completed"),
    UNKNOWN("Installation status unknown"),
}

/** The primary button for an app. */
enum class PrimaryAction(val label: String, val enabled: Boolean) {
    DOWNLOAD("Download", true),
    INSTALL("Install", true),
    UPDATE("Update", true),
    OPEN("Open", true),
    CANCEL("Cancel", true),
    RETRY("Retry", true),
    ALLOW("Allow", true),
    NONE_NEWER("Newer installed", false),
    NONE_INCOMPATIBLE("Incompatible", false),
    NONE_UNAVAILABLE("Unavailable", false),
    WAIT("Verifying…", false),
}

/** Pure mapping from catalog/release + device state to status and action. Unit-tested. */
object StatusMapper {

    /**
     * Compares the release with the installed package: versionCode when the release declares
     * one (authoritative, like Android itself), otherwise the version names. Null = not comparable.
     */
    fun compareRelease(release: ReleaseInfo, installed: InstalledState.Installed): Int? {
        release.versionCode?.let { return it.compareTo(installed.versionCode) }
        return VersionNames.compare(release.versionName, installed.versionName)
    }

    fun baseStatus(app: StoreApp, installed: InstalledState, deviceSdk: Int): AppStatus {
        val release = app.release
        val minSdk = release?.minSdk ?: 1
        if (release == null) {
            return if (installed is InstalledState.Installed) AppStatus.INSTALLED else AppStatus.UNAVAILABLE
        }
        return when (installed) {
            is InstalledState.Installed -> {
                val cmp = compareRelease(release, installed)
                when {
                    cmp == null || cmp == 0 -> AppStatus.INSTALLED
                    cmp > 0 -> if (deviceSdk < minSdk) AppStatus.INCOMPATIBLE else AppStatus.UPDATE
                    else -> AppStatus.LOCAL_NEWER
                }
            }
            InstalledState.NotInstalled -> if (deviceSdk < minSdk) AppStatus.INCOMPATIBLE else AppStatus.NOT_INSTALLED
            InstalledState.Unknown -> if (deviceSdk < minSdk) AppStatus.INCOMPATIBLE else AppStatus.UNKNOWN
        }
    }

    fun status(app: StoreApp, installed: InstalledState, download: DownloadState, deviceSdk: Int): AppStatus {
        val base = baseStatus(app, installed, deviceSdk)
        val current = base == AppStatus.INSTALLED || base == AppStatus.LOCAL_NEWER
        return when (download) {
            DownloadState.Idle -> base
            DownloadState.Resolving -> AppStatus.RESOLVING
            is DownloadState.Downloading -> AppStatus.DOWNLOADING
            DownloadState.Verifying -> AppStatus.VERIFYING
            // A stale pipeline state must not hide that the target version is now installed.
            is DownloadState.ReadyToInstall -> if (installedAtLeast(installed, download.apk)) base else AppStatus.READY_TO_INSTALL
            is DownloadState.Failed -> if (download.validation) AppStatus.VALIDATION_FAILED else AppStatus.DOWNLOAD_FAILED
            DownloadState.Cancelled -> if (current) base else AppStatus.CANCELLED
            is DownloadState.PermissionRequired -> AppStatus.PERMISSION_REQUIRED
            is DownloadState.InstallRequested -> if (installedAtLeast(installed, download.apk)) base else AppStatus.INSTALL_REQUESTED
            is DownloadState.InstallConfirmed -> base
            is DownloadState.InstallFailed -> if (download.apk != null && installedAtLeast(installed, download.apk)) base else AppStatus.INSTALL_FAILED
        }
    }

    private fun installedAtLeast(installed: InstalledState, apk: VerifiedApk) =
        installed is InstalledState.Installed && installed.versionCode >= apk.versionCode

    fun action(status: AppStatus, installed: InstalledState): PrimaryAction = when (status) {
        AppStatus.NOT_INSTALLED, AppStatus.UNKNOWN -> PrimaryAction.DOWNLOAD
        AppStatus.UPDATE -> PrimaryAction.UPDATE
        AppStatus.INSTALLED -> if (installed is InstalledState.Installed) PrimaryAction.OPEN else PrimaryAction.DOWNLOAD
        AppStatus.LOCAL_NEWER -> if (installed is InstalledState.Installed) PrimaryAction.OPEN else PrimaryAction.NONE_NEWER
        AppStatus.INCOMPATIBLE -> PrimaryAction.NONE_INCOMPATIBLE
        AppStatus.UNAVAILABLE -> PrimaryAction.NONE_UNAVAILABLE
        AppStatus.RESOLVING, AppStatus.DOWNLOADING -> PrimaryAction.CANCEL
        AppStatus.VERIFYING -> PrimaryAction.WAIT
        AppStatus.READY_TO_INSTALL, AppStatus.INSTALL_REQUESTED, AppStatus.INSTALL_FAILED -> PrimaryAction.INSTALL
        AppStatus.PERMISSION_REQUIRED -> PrimaryAction.ALLOW
        AppStatus.VALIDATION_FAILED, AppStatus.DOWNLOAD_FAILED, AppStatus.CANCELLED -> PrimaryAction.RETRY
    }
}
