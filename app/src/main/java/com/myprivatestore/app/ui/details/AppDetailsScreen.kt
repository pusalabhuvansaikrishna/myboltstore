package com.myprivatestore.app.ui.details

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.myprivatestore.app.model.AppStatus
import com.myprivatestore.app.model.CatalogApp
import com.myprivatestore.app.model.DownloadState
import com.myprivatestore.app.model.InstalledState
import com.myprivatestore.app.model.Visibility
import com.myprivatestore.app.ui.components.AppIconImage
import com.myprivatestore.app.ui.components.AppIcons
import com.myprivatestore.app.ui.components.Badge
import com.myprivatestore.app.ui.components.BannerTone
import com.myprivatestore.app.ui.components.LabeledValue
import com.myprivatestore.app.ui.components.MessageBanner
import com.myprivatestore.app.ui.components.SectionTitle
import com.myprivatestore.app.ui.components.openLink
import com.myprivatestore.app.ui.store.AppItem
import com.myprivatestore.app.ui.store.DownloadProgress
import com.myprivatestore.app.ui.store.PrimaryActionButton
import com.myprivatestore.app.ui.store.StatusText
import com.myprivatestore.app.util.Formatters

/** Details-screen callbacks. */
class DetailsActions(
    val onBack: () -> Unit = {},
    val onPrimaryAction: (AppItem) -> Unit = {},
    val onCancel: (String) -> Unit = {},
    val onDismiss: (String) -> Unit = {},
    val onDownloadAgain: (String) -> Unit = {},
    val onLinkFailed: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppDetailsScreen(
    item: AppItem?,
    snackbarHostState: SnackbarHostState,
    iconLoader: (suspend (CatalogApp) -> ImageBitmap?)?,
    actions: DetailsActions,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(item?.app?.name ?: "App details") },
                navigationIcon = { IconButton(onClick = actions.onBack) { Icon(AppIcons.Back, contentDescription = "Back") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        if (item == null) {
            Column(Modifier.padding(padding).fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("This app is not in the current catalog. It may have been removed, or it is private and you are not signed in.")
                Button(onClick = actions.onBack) { Text("Back to store") }
            }
            return@Scaffold
        }
        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            DetailsContent(item, iconLoader, actions, Modifier.widthIn(max = 720.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailsContent(
    item: AppItem,
    iconLoader: (suspend (CatalogApp) -> ImageBitmap?)?,
    actions: DetailsActions,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val app = item.app
    val entry = app.entry
    val release = app.release
    val open: (String) -> Unit = { url -> if (!openLink(context, url)) actions.onLinkFailed() }
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppIconImage(entry, iconLoader, 72.dp)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(entry.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                app.packageName?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Badge(entry.category)
                    Badge(if (entry.visibility == Visibility.PRIVATE) "Private" else "Public", if (entry.visibility == Visibility.PRIVATE) AppIcons.Lock else null)
                }
                StatusText(item.status)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            PrimaryActionButton(item, onClick = { actions.onPrimaryAction(item) })
            if (item.status == AppStatus.INSTALLED && release != null && item.download == DownloadState.Idle) {
                TextButton(onClick = { actions.onDownloadAgain(app.id) }) { Text("Reinstall latest") }
            }
        }
        DownloadProgress(item.download)
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            PipelineMessage(item, actions)
        }

        if (release == null) {
            app.releaseError?.let { MessageBanner(it.userMessage, BannerTone.WARNING, title = "No installable release") }
        } else if (app.releaseError != null) {
            MessageBanner("Showing saved release information. ${app.releaseError.userMessage}", BannerTone.WARNING)
        }

        if (entry.description.isNotBlank()) Text(entry.description, style = MaterialTheme.typography.bodyLarge)

        HorizontalDivider()
        SectionTitle("Information")
        Column {
            LabeledValue("Latest version", release?.let { r -> r.versionName + (r.versionCode?.let { " (versionCode $it)" } ?: "") } ?: "—")
            LabeledValue(
                "Installed version",
                when (val inst = item.installed) {
                    is InstalledState.Installed -> "${inst.versionName ?: "?"} (versionCode ${inst.versionCode})"
                    InstalledState.NotInstalled -> "Not installed"
                    InstalledState.Unknown -> if (app.packageName == null) "Not installed (or unknown until first download)" else "Unknown"
                },
            )
            release?.let { r ->
                LabeledValue("Release", r.name + if (r.prerelease) " (pre-release)" else "")
                r.publishedAt?.let { LabeledValue("Released", Formatters.isoDate(it)) }
                LabeledValue("APK size", Formatters.bytes(r.asset.size))
                LabeledValue("APK file", r.asset.name)
                r.minSdk?.let { LabeledValue("Minimum Android", Formatters.androidVersion(it)) }
            }
            LabeledValue("This device", Formatters.androidVersion(Build.VERSION.SDK_INT))
            LabeledValue("Repository", entry.repository.toString())
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { open(entry.repository.htmlUrl) }) {
                Icon(AppIcons.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("GitHub repository")
            }
            release?.htmlUrl?.let { url ->
                OutlinedButton(onClick = { open(url) }) {
                    Icon(AppIcons.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Release page")
                }
            }
        }

        if (release != null && release.notes.isNotBlank()) {
            HorizontalDivider()
            SectionTitle("What's new")
            Text(release.notes, style = MaterialTheme.typography.bodyMedium)
        }

        HorizontalDivider()
        if (item.status == AppStatus.UPDATE || item.installed is InstalledState.Installed) {
            MessageBanner(
                "Android keeps this app's data during an update only when the package name is unchanged and the new APK is signed with the same key as the installed app. Bolt Store checks this before opening the installer.",
                BannerTone.INFO,
                title = "About updates",
            )
        }
        MessageBanner(
            "Bolt Store downloads the APK from the GitHub release, checks its size and SHA-256 checksum, that Android can parse it, its package name and version, and that its signature matches the installed app. " +
                "This proves the file is the one published in the release – not that the app is trustworthy. Android's installer always asks for your confirmation.",
            BannerTone.INFO,
            title = "What is verified",
        )
        release?.expectedSha256?.let {
            Text("SHA-256: $it", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PipelineMessage(item: AppItem, actions: DetailsActions) {
    val id = item.app.id
    when (val d = item.download) {
        DownloadState.Resolving -> MessageBanner("Getting the latest release from GitHub…", BannerTone.INFO,
            action = { TextButton(onClick = { actions.onCancel(id) }) { Text("Cancel") } })
        is DownloadState.Downloading -> MessageBanner(
            if (d.reconnecting) "The connection was interrupted. Retrying and resuming where the download stopped…" else "Downloading from GitHub over HTTPS.",
            BannerTone.INFO,
            action = { TextButton(onClick = { actions.onCancel(id) }) { Text("Cancel download") } })
        DownloadState.Verifying -> MessageBanner("Checking size, SHA-256, package name, version and signature…", BannerTone.INFO)
        is DownloadState.ReadyToInstall -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MessageBanner("Verification succeeded. Tap Install and confirm in Android's installer.", BannerTone.SUCCESS, title = "Ready to install")
            d.warnings.forEach { MessageBanner(it, BannerTone.WARNING) }
        }
        is DownloadState.Failed -> MessageBanner(
            d.message + if (d.resumable) " Retry continues where the download stopped." else "",
            BannerTone.ERROR,
            title = if (d.validation) "Verification failed – the APK was deleted" else "Download failed",
            action = {
                Row {
                    TextButton(onClick = { actions.onPrimaryAction(item) }) { Text("Retry") }
                    TextButton(onClick = { actions.onDismiss(id) }) { Text("Dismiss") }
                }
            },
        )
        DownloadState.Cancelled -> MessageBanner("The download was cancelled and the partial file deleted.", BannerTone.INFO,
            action = { TextButton(onClick = { actions.onDismiss(id) }) { Text("Dismiss") } })
        is DownloadState.PermissionRequired -> MessageBanner(
            "Android requires your permission before Bolt Store can open the installer. Go to Settings > Install unknown apps > Bolt Store > Allow from this source, then return here.",
            BannerTone.WARNING,
            title = "Installation permission required",
            action = { OutlinedButton(onClick = { actions.onPrimaryAction(item) }) { Text("Open settings") } },
        )
        is DownloadState.InstallRequested -> MessageBanner("Confirm the installation in Android's installer. Bolt Store will check the result when you return.", BannerTone.INFO, title = "Installation requested")
        is DownloadState.InstallConfirmed -> MessageBanner("Android confirms versionCode ${d.versionCode} is installed. The temporary APK was deleted.", BannerTone.SUCCESS, title = "Installed")
        is DownloadState.InstallFailed -> MessageBanner(
            d.message,
            BannerTone.ERROR,
            title = "Installation not completed",
            action = { TextButton(onClick = { actions.onDismiss(id) }) { Text("Dismiss") } },
        )
        DownloadState.Idle -> Unit
    }
}
