package com.myprivatestore.app.installation

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import com.myprivatestore.app.download.Sha256
import com.myprivatestore.app.model.InstalledState
import java.io.File
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/**
 * Reads package metadata from PackageManager for installed packages and downloaded APK files.
 *
 * Package visibility (Android 11+): we do not request QUERY_ALL_PACKAGES. The manifest declares
 * a `<queries>` entry for launcher activities, which makes ordinary apps with a launcher icon
 * visible, and we only ever query the specific package names listed in the catalog. An
 * installed app without a launcher activity may therefore appear as "not installed"; Android's
 * installer still treats the install as an update and enforces signing.
 */
class PackageInfoReader(private val context: Context) {

    private val pm: PackageManager get() = context.packageManager

    fun installedState(packageName: String): InstalledState = try {
        val info = getPackageInfo(packageName, 0)
        InstalledState.Installed(versionCodeOf(info), info.versionName)
    } catch (_: PackageManager.NameNotFoundException) {
        InstalledState.NotInstalled
    } catch (_: RuntimeException) {
        InstalledState.Unknown
    }

    /** Installed package including its signing identity, or null if not installed/visible. */
    fun installedPackage(packageName: String): InstalledPackage? = try {
        val info = getPackageInfo(packageName, signingFlag())
        InstalledPackage(versionCodeOf(info), info.versionName, signerDigests(info))
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    /** Parses an APK file without installing it. Returns null if Android cannot parse it. */
    fun inspectArchive(apk: File): ApkMetadata? {
        val info = try {
            val flags = signingFlag()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(apk.absolutePath, flags)
            }
        } catch (_: RuntimeException) {
            null
        } ?: return null
        val appInfo = info.applicationInfo
        val signatures = signatures(info)
        return ApkMetadata(
            packageName = info.packageName,
            versionCode = versionCodeOf(info),
            versionName = info.versionName,
            minSdk = appInfo?.minSdkVersion ?: 1,
            signerDigests = signatures.map { Sha256.toHex(Sha256.of(it.toByteArray())) }.toSet(),
            debuggable = appInfo != null && (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            debugCertificate = signatures.any(::isDebugCertificate),
        )
    }

    fun launchIntent(packageName: String) = pm.getLaunchIntentForPackage(packageName)

    private fun getPackageInfo(packageName: String, flags: Int): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageInfo(packageName, flags)
        }

    @Suppress("DEPRECATION")
    private fun signingFlag(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES
        else PackageManager.GET_SIGNATURES

    private fun signerDigests(info: PackageInfo): Set<String> =
        signatures(info).map { Sha256.toHex(Sha256.of(it.toByteArray())) }.toSet()

    /**
     * All certificates that identify the signer, including the key-rotation history (API 28+),
     * so a legitimately rotated key still matches the installed app's lineage.
     */
    private fun signatures(info: PackageInfo): List<Signature> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return emptyList()
            val current = signing.apkContentsSigners?.toList().orEmpty()
            val history = if (signing.hasMultipleSigners()) emptyList() else signing.signingCertificateHistory?.toList().orEmpty()
            return (current + history).distinct()
        }
        @Suppress("DEPRECATION")
        return info.signatures?.toList().orEmpty()
    }

    private fun isDebugCertificate(signature: Signature): Boolean = try {
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(signature.toByteArray().inputStream()) as X509Certificate
        cert.subjectX500Principal.name.contains("CN=Android Debug")
    } catch (_: Exception) {
        false
    }

    companion object {
        fun versionCodeOf(info: PackageInfo): Long =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
            else @Suppress("DEPRECATION") info.versionCode.toLong()
    }
}
