package com.myprivatestore.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import com.myprivatestore.app.data.CatalogSource
import com.myprivatestore.app.security.AuthMethod
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.myprivatestore.app.data.UserSettings
import com.myprivatestore.app.ui.components.AppIcons
import com.myprivatestore.app.ui.components.BannerTone
import com.myprivatestore.app.ui.components.BrandMark
import com.myprivatestore.app.ui.components.LabeledValue
import com.myprivatestore.app.ui.components.MessageBanner
import com.myprivatestore.app.ui.components.SectionTitle
import com.myprivatestore.app.util.Formatters

/** All user-triggered settings operations. */
class SettingsActions(
    val onBack: () -> Unit = {},
    val onSignIn: () -> Unit = {},
    val onSignOut: () -> Unit = {},
    val onSaveCatalogSource: (ownerRepo: String, path: String, onSaved: () -> Unit) -> Unit = { _, _, _ -> },
    val onResetCatalogSource: () -> Unit = {},
    val onClearSourceError: () -> Unit = {},
    val onClearCache: () -> Unit = {},
    val onDeleteApks: () -> Unit = {},
    val onResetAll: () -> Unit = {},
    val onOpenGuide: () -> Unit = {},
    val onUpdateChecksChange: (Boolean) -> Unit = {},
    val onIntervalChange: (Int) -> Unit = {},
    val onDetailedChange: (Boolean) -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(state: SettingsUiState, snackbarHostState: SnackbarHostState, actions: SettingsActions) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = actions.onBack) { Icon(AppIcons.Back, contentDescription = "Back") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            SettingsContent(state, actions, Modifier.widthIn(max = 720.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsContent(state: SettingsUiState, actions: SettingsActions, modifier: Modifier = Modifier) {
    var confirmSignOut by rememberSaveable { mutableStateOf(false) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    var editSource by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionTitle("GitHub account")
        val account = state.account
        if (account != null) {
            Column {
                LabeledValue("Signed in as", "@${account.login}")
                LabeledValue(
                    "Method",
                    if (account.method == AuthMethod.DEVICE_FLOW) "Sign in with GitHub (encrypted with Android Keystore)"
                    else "Personal access token (encrypted with Android Keystore)",
                )
                state.rateLimitRemaining?.let { LabeledValue("API requests left", "$it this hour") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = actions.onSignIn) { Text("Switch account") }
                OutlinedButton(onClick = { confirmSignOut = true }, modifier = Modifier.testTag("signout_button")) { Text("Sign out") }
            }
        } else {
            state.authNotice?.let { MessageBanner(it, BannerTone.WARNING) }
            Text(
                "Not signed in. Public apps are available; sign in to see apps in private repositories and to raise GitHub's rate limit.",
                style = MaterialTheme.typography.bodyMedium,
            )
            state.rateLimitRemaining?.let { LabeledValue("API requests left", "$it this hour") }
            Button(onClick = actions.onSignIn, modifier = Modifier.testTag("signin_button")) { Text("Sign in with GitHub") }
        }

        HorizontalDivider()
        SectionTitle("Catalog")
        Column {
            LabeledValue("Repository", state.catalogSource?.repo?.toString() ?: "Not configured")
            LabeledValue("File", state.catalogSource?.path ?: "—")
            LabeledValue("Source", if (state.customSource) "Changed on this device" else "Built-in default")
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { actions.onClearSourceError(); editSource = true }, modifier = Modifier.testTag("edit_catalog_button")) { Text("Change catalog") }
            if (state.customSource) OutlinedButton(onClick = actions.onResetCatalogSource) { Text("Use default") }
        }
        Text(
            "The catalog lists your app repositories. Bolt Store reads each repository's latest GitHub Release to find versions and APKs.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        HorizontalDivider()
        SectionTitle("Storage")
        Column {
            LabeledValue("Cached catalog, releases and icons", Formatters.bytes(state.storage.cacheBytes + state.storage.iconBytes))
            LabeledValue("Downloaded APKs", Formatters.bytes(state.storage.apkBytes))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = actions.onClearCache) { Text("Clear cache") }
            OutlinedButton(onClick = actions.onDeleteApks) { Text("Delete downloaded APKs") }
        }
        Text(
            "APKs are kept in Bolt Store's private storage, deleted after Android confirms the installation, and automatically after 24 hours.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        HorizontalDivider()
        SectionTitle("Update checks")
        SwitchRow(
            title = "Check for updates periodically",
            subtitle = "Off by default. Checks the latest GitHub releases; nothing is downloaded automatically. Runs on any network when the battery is not low.",
            checked = state.settings.updateChecksEnabled,
            onChange = actions.onUpdateChecksChange,
            tag = "update_checks_switch",
        )
        if (state.settings.updateChecksEnabled) {
            Text("Check every", style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UserSettings.INTERVAL_CHOICES.forEach { hours ->
                    FilterChip(
                        selected = state.settings.updateIntervalHours == hours,
                        onClick = { actions.onIntervalChange(hours) },
                        label = { Text(if (hours % 24 == 0 && hours > 24) "${hours / 24} days" else "$hours hours") },
                    )
                }
            }
            SwitchRow(
                title = "Detailed notifications",
                subtitle = "Show app names in notifications. The lock screen always shows a generic message.",
                checked = state.settings.detailedNotifications,
                onChange = actions.onDetailedChange,
            )
            if (!state.notificationsAllowed) {
                MessageBanner("Notifications are turned off for Bolt Store, so updates cannot be announced. Enable them in Android settings.", BannerTone.WARNING)
            }
        }

        HorizontalDivider()
        SectionTitle("Publishing")
        OutlinedButton(onClick = actions.onOpenGuide) {
            Icon(AppIcons.Guide, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("How to publish and add apps")
        }

        HorizontalDivider()
        SectionTitle("Security and privacy")
        Text(
            "• No token, password or client secret is built into Bolt Store. \"Sign in with GitHub\" uses GitHub's device flow with read-only access; the session is stored encrypted with a key held by Android Keystore and only sent to api.github.com over HTTPS.\n" +
                "• Private apps and anything fetched while signed in are kept separately per account and deleted when you sign out or the session expires.\n" +
                "• On a rooted or compromised device a stored session may still be recoverable. Revoke it on GitHub (Settings > Applications) if you suspect that.\n" +
                "• No analytics, ads or tracking. Network traffic goes only to GitHub.\n" +
                "• Every APK is checked against the release (size, SHA-256, package, version, signature) and Android's installer always asks for confirmation. Being on GitHub does not by itself make an app safe.",
            style = MaterialTheme.typography.bodyMedium,
        )

        HorizontalDivider()
        SectionTitle("About Bolt Store")
        Row(verticalAlignment = Alignment.CenterVertically) {
            BrandMark(size = 40.dp)
            Spacer(Modifier.width(12.dp))
            Column {
                Text("Bolt Store", style = MaterialTheme.typography.titleMedium)
                Text("Version ${state.appVersion}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("app_version"))
            }
        }
        Text(
            "A lightweight personal app store for Android apps published as GitHub Releases.",
            style = MaterialTheme.typography.bodyMedium,
        )

        HorizontalDivider()
        Button(
            onClick = { confirmReset = true },
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
            modifier = Modifier.fillMaxWidth().testTag("reset_button"),
        ) { Text("Sign out and remove all Bolt Store data") }
        Spacer(Modifier.padding(bottom = 16.dp))
    }

    if (editSource) {
        CatalogSourceDialog(state, actions, onDismiss = { editSource = false })
    }
    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out?") },
            text = { Text("Private apps and data fetched with this account are removed from this device. Public apps stay available. To fully revoke access, also remove Bolt Store under GitHub > Settings > Applications.") },
            confirmButton = {
                TextButton(onClick = { confirmSignOut = false; actions.onSignOut() }, modifier = Modifier.testTag("confirm_signout")) {
                    Text("Sign out", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } },
        )
    }
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Remove all data?") },
            text = { Text("This signs out and removes settings, the cached catalog, icons and downloaded APKs, and stops update checks. Installed apps are not affected.") },
            confirmButton = {
                TextButton(onClick = { confirmReset = false; actions.onResetAll() }, modifier = Modifier.testTag("confirm_reset")) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }, modifier = Modifier.testTag("cancel_reset")) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CatalogSourceDialog(state: SettingsUiState, actions: SettingsActions, onDismiss: () -> Unit) {
    var repo by rememberSaveable { mutableStateOf(state.catalogSource?.repo?.toString().orEmpty()) }
    var path by rememberSaveable { mutableStateOf(state.catalogSource?.path ?: CatalogSource.DEFAULT_PATH) }
    val testing = state.sourceEdit.testing
    AlertDialog(
        onDismissRequest = { if (!testing) onDismiss() },
        title = { Text("Catalog location") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = repo, onValueChange = { repo = it.take(140) }, singleLine = true, enabled = !testing,
                    label = { Text("Repository (owner/repo)") }, placeholder = { Text("octocat/bolt-store") },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                    modifier = Modifier.testTag("catalog_repo_field"),
                )
                OutlinedTextField(
                    value = path, onValueChange = { path = it.take(255) }, singleLine = true, enabled = !testing,
                    label = { Text("File path") },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                )
                if (testing) Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Loading catalog…")
                }
                state.sourceEdit.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = { actions.onSaveCatalogSource(repo, path, onDismiss) }, enabled = !testing) { Text("Test and save") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !testing) { Text("Cancel") } },
    )
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    tag: String? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
