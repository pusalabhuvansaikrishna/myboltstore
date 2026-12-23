package com.myprivatestore.app.installation

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

/**
 * Builds the intents for Android's standard, user-confirmed installation flow.
 *
 * - REQUEST_INSTALL_PACKAGES is declared in the manifest because Android requires it for an app
 *   that asks the system package installer to install APKs (sideloading). It does NOT allow
 *   silent installation: the user must enable "Install unknown apps" for Bolt Store and
 *   confirm every installation in the system installer UI.
 * - The APK is shared via FileProvider as a content:// URI with a temporary read grant; file://
 *   URIs are never exposed.
 * - No root, accessibility-service or silent-install workaround is used.
 */
object InstallIntents {

    const val APK_MIME = "application/vnd.android.package-archive"

    fun authority(context: Context) = "${context.packageName}.fileprovider"

    fun canRequestInstalls(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Settings > Install unknown apps > Bolt Store. */
    fun unknownSourcesSettings(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())

    fun contentUri(context: Context, apk: File): Uri = FileProvider.getUriForFile(context, authority(context), apk)

    /**
     * ACTION_INSTALL_PACKAGE is handled only by the system package installer and, with
     * EXTRA_RETURN_RESULT, reports RESULT_OK / RESULT_CANCELED back. It is deprecated in favour
     * of PackageInstaller sessions but remains functional and is the flow that uses a
     * FileProvider content URI. The result is treated only as a hint: success is confirmed
     * by querying PackageManager for the expected package and versionCode.
     */
    @Suppress("DEPRECATION")
    fun installIntent(context: Context, apk: File): Intent =
        Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            setDataAndType(contentUri(context, apk), APK_MIME)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            putExtra(Intent.EXTRA_RETURN_RESULT, true)
        }

    /** Fallback for devices whose installer does not handle ACTION_INSTALL_PACKAGE. */
    fun viewIntent(context: Context, apk: File): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri(context, apk), APK_MIME)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    /**
     * Human-readable reason for a failed installation, from the installer's
     * `android.intent.extra.INSTALL_RESULT` (PackageManager.INSTALL_FAILED_* codes).
     */
    fun describeFailure(installResult: Int?): String = when (installResult) {
        -7 -> "Android refused the update because the new APK is signed with a different key than the installed app (signature mismatch)."
        -4 -> "There is not enough storage on the device to install this app."
        -12 -> "This app requires a newer Android version than this device has."
        -16 -> "This APK does not support this device's processor architecture (ABI)."
        -25 -> "Android refused to install an older version over a newer one (downgrade)."
        -2 -> "The APK is invalid or corrupted."
        -103, -104 -> "The APK's signature could not be verified."
        -115 -> "Installation was cancelled."
        else -> "Android reported that the installation failed (for example a signing conflict, an incompatible device or insufficient storage)."
    }

    const val EXTRA_INSTALL_RESULT = "android.intent.extra.INSTALL_RESULT"
}
