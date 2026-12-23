package com.myprivatestore.app.model

import com.myprivatestore.app.TestFixtures.release
import com.myprivatestore.app.TestFixtures.storeApp
import com.myprivatestore.app.network.GitHubError
import org.junit.Assert.assertEquals
import org.junit.Test

class StatusMapperTest {

    private val sdk = 34
    private fun installed(code: Long, name: String? = "1.0.0") = InstalledState.Installed(code, name)
    private fun base(app: StoreApp, inst: InstalledState) = StatusMapper.baseStatus(app, inst, sdk)

    @Test
    fun `not installed shows Download`() {
        val s = base(storeApp(), InstalledState.NotInstalled)
        assertEquals(AppStatus.NOT_INSTALLED, s)
        assertEquals(PrimaryAction.DOWNLOAD, StatusMapper.action(s, InstalledState.NotInstalled))
    }

    @Test
    fun `versionCode decides update, current and newer`() {
        val app = storeApp(release(versionCode = 2))
        assertEquals(AppStatus.UPDATE, base(app, installed(1)))
        assertEquals(PrimaryAction.UPDATE, StatusMapper.action(AppStatus.UPDATE, installed(1)))
        assertEquals(AppStatus.INSTALLED, base(app, installed(2)))
        assertEquals(PrimaryAction.OPEN, StatusMapper.action(AppStatus.INSTALLED, installed(2)))
        assertEquals(AppStatus.LOCAL_NEWER, base(app, installed(3)))
    }

    @Test
    fun `versionCode wins over version names`() {
        // Same versionName but higher code is still an update.
        assertEquals(AppStatus.UPDATE, base(storeApp(release(versionCode = 5, versionName = "1.0.0")), installed(4, "1.0.0")))
    }

    @Test
    fun `without versionCode the version names are compared`() {
        val app = storeApp(release(versionCode = null, versionName = "1.2.0", minSdk = null))
        assertEquals(AppStatus.UPDATE, base(app, installed(9, "1.1.5")))
        assertEquals(AppStatus.INSTALLED, base(app, installed(9, "1.2")))
        assertEquals(AppStatus.LOCAL_NEWER, base(app, installed(9, "1.10.0")))
        // Not comparable: treated as installed (Open), never a forced update.
        assertEquals(AppStatus.INSTALLED, base(app, installed(9, "nightly")))
    }

    @Test
    fun `incompatible android version`() {
        val app = storeApp(release(minSdk = 35))
        assertEquals(AppStatus.INCOMPATIBLE, base(app, InstalledState.NotInstalled))
        assertEquals(AppStatus.INCOMPATIBLE, base(app, installed(1)))
        assertEquals(PrimaryAction.NONE_INCOMPATIBLE, StatusMapper.action(AppStatus.INCOMPATIBLE, InstalledState.NotInstalled))
    }

    @Test
    fun `no release means unavailable unless installed`() {
        val app = StoreApp(storeApp().entry, null, GitHubError.NoApkAsset())
        assertEquals(AppStatus.UNAVAILABLE, base(app, InstalledState.NotInstalled))
        assertEquals(PrimaryAction.NONE_UNAVAILABLE, StatusMapper.action(AppStatus.UNAVAILABLE, InstalledState.NotInstalled))
        assertEquals(AppStatus.INSTALLED, base(app, installed(1)))
    }

    @Test
    fun `pipeline states override the base status`() {
        val app = storeApp()
        val apk = VerifiedApk("/x.apk", "com.gpsmock.app", 2, "1.1.0")
        fun s(d: DownloadState, inst: InstalledState = InstalledState.NotInstalled) = StatusMapper.status(app, inst, d, sdk)
        assertEquals(AppStatus.DOWNLOADING, s(DownloadState.Downloading(1, 4)))
        assertEquals(PrimaryAction.CANCEL, StatusMapper.action(AppStatus.DOWNLOADING, InstalledState.NotInstalled))
        assertEquals(AppStatus.READY_TO_INSTALL, s(DownloadState.ReadyToInstall(apk, emptyList())))
        assertEquals(PrimaryAction.INSTALL, StatusMapper.action(AppStatus.READY_TO_INSTALL, InstalledState.NotInstalled))
        // Once Android reports the version, stale pipeline states no longer hide it.
        assertEquals(AppStatus.INSTALLED, s(DownloadState.ReadyToInstall(apk, emptyList()), installed(2)))
        assertEquals(AppStatus.INSTALLED, s(DownloadState.InstallRequested(apk), installed(2)))
        assertEquals(AppStatus.VALIDATION_FAILED, s(DownloadState.Failed("x", validation = true)))
        assertEquals(AppStatus.DOWNLOAD_FAILED, s(DownloadState.Failed("x", validation = false, resumable = true)))
        assertEquals(PrimaryAction.RETRY, StatusMapper.action(AppStatus.DOWNLOAD_FAILED, InstalledState.NotInstalled))
        assertEquals(AppStatus.PERMISSION_REQUIRED, s(DownloadState.PermissionRequired(apk)))
        assertEquals(PrimaryAction.ALLOW, StatusMapper.action(AppStatus.PERMISSION_REQUIRED, InstalledState.NotInstalled))
    }

    @Test
    fun `download percentage`() {
        assertEquals(50, DownloadState.Downloading(2, 4).percent)
        assertEquals(null, DownloadState.Downloading(2, null).percent)
    }
}
