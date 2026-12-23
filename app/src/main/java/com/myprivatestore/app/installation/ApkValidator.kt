package com.myprivatestore.app.installation

import com.myprivatestore.app.download.Sha256

/** Metadata read from a downloaded APK by PackageInfoReader. */
data class ApkMetadata(
    val packageName: String,
    val versionCode: Long,
    val versionName: String?,
    val minSdk: Int,
    /** SHA-256 digests (hex) of every signer / certificate-history entry. Empty if unsigned. */
    val signerDigests: Set<String>,
    val debuggable: Boolean,
    val debugCertificate: Boolean,
)

/** Version and signing identity of an installed package. */
data class InstalledPackage(
    val versionCode: Long,
    val versionName: String?,
    val signerDigests: Set<String>,
)

/** What the catalog and the GitHub release say the APK must be. Null = not declared. */
data class ApkExpectations(
    val sizeBytes: Long?,
    /** Lower-case hex SHA-256 (GitHub asset digest or workflow metadata). */
    val sha256: String?,
    val packageName: String?,
    val versionCode: Long?,
    /** Pinned signing-certificate SHA-256 from the catalog. */
    val signingCertificateSha256: String?,
)

sealed interface ApkValidationResult {
    data class Valid(val metadata: ApkMetadata, val warnings: List<String>) : ApkValidationResult
    data class Invalid(val reason: String) : ApkValidationResult
}

/**
 * Pure validation of a downloaded APK against the release/catalog expectations, the device and
 * (for updates) the installed package. Android's package installer remains the final authority;
 * this check rejects bad files early and never hands a mismatching APK to the installer.
 */
object ApkValidator {

    fun validate(
        expect: ApkExpectations,
        fileSize: Long,
        sha256: ByteArray,
        metadata: ApkMetadata?,
        installed: InstalledPackage?,
        deviceSdk: Int,
    ): ApkValidationResult {
        if (fileSize <= 0) return invalid("The downloaded file is empty.")
        if (expect.sizeBytes != null && expect.sizeBytes > 0 && expect.sizeBytes != fileSize) {
            return invalid("The downloaded file is $fileSize bytes, but GitHub lists the asset as ${expect.sizeBytes} bytes. The download was incomplete or corrupted.")
        }
        if (expect.sha256 != null && !Sha256.matches(sha256, expect.sha256)) {
            return invalid("The SHA-256 checksum of the download does not match the one published for this release. The file may be corrupted or replaced.")
        }
        if (metadata == null) return invalid("Android could not parse the file as an APK. It may be corrupted, an .aab bundle, or not an Android app.")
        if (expect.packageName != null && metadata.packageName != expect.packageName) {
            return invalid("The APK's package name \"${metadata.packageName}\" does not match the expected \"${expect.packageName}\".")
        }
        if (expect.versionCode != null && metadata.versionCode != expect.versionCode) {
            return invalid("The APK's versionCode ${metadata.versionCode} does not match versionCode ${expect.versionCode} declared by the release.")
        }
        if (deviceSdk < metadata.minSdk) {
            return invalid("This app requires Android API ${metadata.minSdk}; this device has API $deviceSdk.")
        }
        if (metadata.signerDigests.isEmpty()) {
            return invalid("The APK is not signed or its signature could not be verified. Publish a signed release APK.")
        }
        if (expect.signingCertificateSha256 != null && expect.signingCertificateSha256 !in metadata.signerDigests) {
            return invalid("The APK is not signed with the certificate pinned in the catalog (signingCertificateSha256). It was rejected.")
        }
        if (installed != null) {
            if (metadata.versionCode == installed.versionCode) {
                return invalid("This version (versionCode ${metadata.versionCode}) is already installed. The release may have been published without increasing versionCode.")
            }
            if (metadata.versionCode < installed.versionCode) {
                return invalid("Downgrades are not allowed: the installed versionCode ${installed.versionCode} is newer than ${metadata.versionCode}.")
            }
            if (installed.signerDigests.isNotEmpty() && installed.signerDigests.intersect(metadata.signerDigests).isEmpty()) {
                return invalid("The APK is signed with a different key than the installed app. Android would refuse this update (signature mismatch). Uninstall the app first only if you accept losing its data.")
            }
        }
        val warnings = buildList {
            if (expect.sha256 == null) add("No checksum was published for this asset, so integrity was checked by size, package and signature only.")
            if (metadata.debuggable) add("This APK is a debuggable build. Publishers should distribute release builds.")
            if (metadata.debugCertificate) add("This APK is signed with an Android debug certificate, which is not suitable for distribution.")
            if (installed != null && installed.signerDigests.isEmpty()) {
                add("The installed app's signing identity could not be read; Android will verify it during installation.")
            }
        }
        return ApkValidationResult.Valid(metadata, warnings)
    }

    private fun invalid(reason: String) = ApkValidationResult.Invalid(reason)
}
