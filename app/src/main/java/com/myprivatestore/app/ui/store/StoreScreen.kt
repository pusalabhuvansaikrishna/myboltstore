package com.myprivatestore.app.ui.store

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.myprivatestore.app.model.AppStatus
import com.myprivatestore.app.model.CatalogApp
import com.myprivatestore.app.model.DownloadState
import com.myprivatestore.app.model.PrimaryAction
import com.myprivatestore.app.model.Visibility
import com.myprivatestore.app.network.GitHubError
import com.myprivatestore.app.ui.components.AppIconImage
import com.myprivatestore.app.ui.components.AppIcons
import com.myprivatestore.app.ui.components.Badge
import com.myprivatestore.app.ui.components.BannerTone
import com.myprivatestore.app.ui.components.BrandMark
import com.myprivatestore.app.ui.components.MessageBanner
import com.myprivatestore.app.util.Formatters

/** Store-screen callbacks. */
class StoreActions(
    val onRefresh: () -> Unit = {},
    val onOpenApp: (String) -> Unit = {},
    val onPrimaryAction: (AppItem) -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    val onOpenGuide: () -> Unit = {},
    val onSignIn: () -> Unit = {},
    val onQueryChange: (String) -> Unit = {},
    val onCategorySelected: (String?) -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoreScreen(
    state: StoreUiState,
    snackbarHostState: SnackbarHostState,
    iconLoader: (suspend (CatalogApp) -> ImageBitmap?)?,
    actions: StoreActions,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { Box(Modifier.padding(start = 12.dp, end = 4.dp)) { BrandMark(size = 32.dp) } },
                title = { Text(state.storeName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                actions = {
                    IconButton(onClick = actions.onRefresh, enabled = !state.loading, modifier = Modifier.testTag("refresh_button")) {
                        Icon(AppIcons.Refresh, contentDescription = "Refresh catalog")
                    }
                    IconButton(onClick = actions.onOpenSettings) { Icon(AppIcons.Settings, contentDescription = "Settings") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = state.loading && state.hasCatalog,
            onRefresh = actions.onRefresh,
            modifier = Modifier.padding(padding).fillMaxSize(),
        ) {
            StoreContent(state, iconLoader, actions)
        }
    }
}

@Composable
fun StoreContent(
    state: StoreUiState,
    iconLoader: (suspend (CatalogApp) -> ImageBitmap?)?,
    actions: StoreActions,
) {
    when {
        !state.hasCatalog && state.fatalError != null -> ErrorState(state.fatalError, actions.onRefresh, actions.onOpenSettings, actions.onSignIn, state.account == null)
        !state.hasCatalog -> Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator()
            Spacer(Modifier.height(16.dp))
            Text("Loading catalog…")
        }
        // Centred, width-limited list so tablets and landscape phones stay readable.
        else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 720.dp).fillMaxSize().testTag("app_list"),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "search") { SearchBar(state, actions) }
                if (state.categories.size > 1) {
                    item(key = "categories") { CategoryChips(state, actions.onCategorySelected) }
                }
                state.authNotice?.let { notice ->
                    item(key = "auth_notice") {
                        MessageBanner(notice, BannerTone.WARNING, title = "Sign in again",
                            action = { TextButton(onClick = actions.onSignIn) { Text("Sign in with GitHub") } })
                    }
                }
                if (state.account == null && state.authNotice == null && state.hiddenPrivateCount > 0) {
                    item(key = "private_hint") {
                        MessageBanner(
                            "Some apps in this store are private. Sign in with a GitHub account that can access them to see them.",
                            BannerTone.INFO,
                            action = { TextButton(onClick = actions.onSignIn) { Text("Sign in") } },
                        )
                    }
                }
                if (state.fromCache || (state.refreshError != null && state.refreshError.kind != GitHubError.Kind.AUTH)) {
                    item(key = "cached") { CachedBanner(state, actions.onOpenSettings) }
                }
                if (state.invalidEntries.isNotEmpty() || state.warnings.isNotEmpty()) {
                    item(key = "partial") { PartialCatalogBanner(state) }
                }
                if (state.updateCount > 0 && state.filters == StoreFilters()) {
                    item(key = "updates") {
                        Text(
                            if (state.updateCount == 1) "1 update available" else "${state.updateCount} updates available",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                if (state.isEmptyStore) {
                    item(key = "empty") { EmptyStore(actions.onOpenGuide) }
                } else if (state.items.isEmpty()) {
                    item(key = "no_match") {
                        Text("No apps match your search.", style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 24.dp))
                    }
                }
                items(state.items, key = { it.app.id }) { item ->
                    AppCard(item, iconLoader, onClick = { actions.onOpenApp(item.app.id) }, onPrimaryAction = { actions.onPrimaryAction(item) })
                }
            }
        }
    }
}

@Composable
private fun SearchBar(state: StoreUiState, actions: StoreActions) {
    OutlinedTextField(
        value = state.filters.query,
        onValueChange = actions.onQueryChange,
        placeholder = { Text("Search apps") },
        leadingIcon = { Icon(AppIcons.Search, contentDescription = null) },
        trailingIcon = if (state.filters.query.isNotEmpty()) {
            { IconButton(onClick = { actions.onQueryChange("") }) { Icon(AppIcons.Close, contentDescription = "Clear search") } }
        } else null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        modifier = Modifier.fillMaxWidth().testTag("search_field"),
    )
}

@Composable
private fun CategoryChips(state: StoreUiState, onSelect: (String?) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item { FilterChip(selected = state.filters.category == null, onClick = { onSelect(null) }, label = { Text("All") }) }
        items(state.categories) { c ->
            FilterChip(
                selected = state.filters.category == c,
                onClick = { onSelect(if (state.filters.category == c) null else c) },
                label = { Text(c) },
            )
        }
    }
}

@Composable
private fun CachedBanner(state: StoreUiState, onOpenSettings: () -> Unit) {
    val time = state.fetchedAtMillis?.let { " from ${Formatters.dateTime(it)}" }.orEmpty()
    val err = state.refreshError
    val title = when (err?.kind) {
        GitHubError.Kind.NETWORK -> "Offline – showing saved information"
        GitHubError.Kind.RATE_LIMIT -> "GitHub rate limit – showing saved information"
        null -> "Showing saved catalog"
        else -> "Could not refresh everything"
    }
    MessageBanner(
        title = title,
        text = (if (state.fromCache) "This catalog was saved$time and may not be current. " else "") + (err?.userMessage ?: ""),
        tone = if (err?.kind == GitHubError.Kind.ACCESS || err?.kind == GitHubError.Kind.CATALOG) BannerTone.ERROR else BannerTone.WARNING,
        action = if (err?.kind == GitHubError.Kind.CATALOG || err?.kind == GitHubError.Kind.NOT_FOUND) {
            { TextButton(onClick = onOpenSettings) { Text("Open settings") } }
        } else null,
    )
}

@Composable
private fun PartialCatalogBanner(state: StoreUiState) {
    var expanded by remember { mutableStateOf(false) }
    val count = state.invalidEntries.size
    MessageBanner(
        title = if (count > 0) "$count catalog entr${if (count == 1) "y was" else "ies were"} skipped" else "Catalog warnings",
        text = if (expanded) {
            (state.invalidEntries.map { e -> "${e.label}: ${e.reasons.joinToString(" ")}" } + state.warnings).joinToString("\n")
        } else "catalog.json contains entries that failed validation. Valid apps are still shown.",
        tone = BannerTone.WARNING,
        action = { TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide details" else "Show details") } },
    )
}

@Composable
private fun EmptyStore(onOpenGuide: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BrandMark(size = 72.dp)
        Text("This store has no apps yet", style = MaterialTheme.typography.titleMedium)
        Text(
            "Register an app repository in catalog.json, then refresh.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onOpenGuide) { Text("How to add an app") }
    }
}

@Composable
private fun ErrorState(error: GitHubError, onRetry: () -> Unit, onOpenSettings: () -> Unit, onSignIn: () -> Unit, signedOut: Boolean) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            if (error.kind == GitHubError.Kind.NETWORK) AppIcons.CloudOff else AppIcons.Warning,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            when (error.kind) {
                GitHubError.Kind.AUTH, GitHubError.Kind.ACCESS -> "Sign-in problem"
                GitHubError.Kind.RATE_LIMIT -> "Rate limited"
                GitHubError.Kind.NETWORK -> "Network problem"
                GitHubError.Kind.CATALOG, GitHubError.Kind.NOT_FOUND -> "Catalog problem"
                else -> "Could not load the store"
            },
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(8.dp))
        Text(error.userMessage, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onRetry) { Text("Retry") }
            if (signedOut && (error.kind == GitHubError.Kind.NOT_FOUND || error.kind == GitHubError.Kind.AUTH)) {
                OutlinedButton(onClick = onSignIn) { Text("Sign in") }
            }
            if (error.kind != GitHubError.Kind.NETWORK && error.kind != GitHubError.Kind.RATE_LIMIT) {
                OutlinedButton(onClick = onOpenSettings) { Text("Settings") }
            }
        }
    }
}

@Composable
fun AppCard(
    item: AppItem,
    iconLoader: (suspend (CatalogApp) -> ImageBitmap?)?,
    onClick: () -> Unit,
    onPrimaryAction: () -> Unit,
) {
    val app = item.app
    val entry = app.entry
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth().testTag("app_card_${app.id}")) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIconImage(entry, iconLoader, 56.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(entry.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (entry.visibility == Visibility.PRIVATE) {
                            Spacer(Modifier.width(6.dp))
                            Badge("Private", AppIcons.Lock)
                        }
                    }
                    if (entry.description.isNotBlank()) {
                        Text(entry.description, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    VersionLine(item)
                    StatusText(item.status)
                }
                Spacer(Modifier.width(8.dp))
                PrimaryActionButton(item, onPrimaryAction)
            }
            DownloadProgress(item.download)
        }
    }
}

@Composable
private fun VersionLine(item: AppItem) {
    val release = item.app.release
    val text = when {
        release != null -> buildString {
            append("v").append(release.versionName.removePrefix("v"))
            append(" · ").append(Formatters.bytes(release.asset.size))
            if (release.prerelease) append(" · pre-release")
        }
        item.app.releaseLoading -> "Checking GitHub for the latest release…"
        item.app.releaseError != null -> item.app.releaseError.userMessage
        else -> null
    } ?: return
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = if (release == null && item.app.releaseError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun StatusText(status: AppStatus) {
    if (status == AppStatus.UNAVAILABLE) return
    val color = when (status) {
        AppStatus.UPDATE, AppStatus.READY_TO_INSTALL, AppStatus.INSTALLED -> MaterialTheme.colorScheme.primary
        AppStatus.VALIDATION_FAILED, AppStatus.DOWNLOAD_FAILED, AppStatus.INSTALL_FAILED, AppStatus.INCOMPATIBLE -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(status.label, style = MaterialTheme.typography.labelMedium, color = color, modifier = Modifier.testTag("status_${status.name}"))
}

@Composable
fun PrimaryActionButton(item: AppItem, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val action = item.action
    val description = "${action.label} ${item.app.name}"
    val tag = Modifier.testTag("primary_action_${item.app.id}").semantics { contentDescription = description }
    when (action) {
        PrimaryAction.DOWNLOAD, PrimaryAction.UPDATE, PrimaryAction.INSTALL, PrimaryAction.ALLOW ->
            Button(onClick = onClick, modifier = modifier.then(tag)) { Text(action.label) }
        PrimaryAction.CANCEL, PrimaryAction.RETRY ->
            OutlinedButton(onClick = onClick, modifier = modifier.then(tag)) { Text(action.label) }
        else -> FilledTonalButton(onClick = onClick, enabled = action.enabled, modifier = modifier.then(tag)) { Text(action.label) }
    }
}

@Composable
fun DownloadProgress(download: DownloadState) {
    when (download) {
        is DownloadState.Downloading -> Column(Modifier.padding(top = 10.dp)) {
            val fraction = download.fraction
            if (fraction != null) {
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Text(
                buildString {
                    if (download.reconnecting) append("Connection lost – retrying… ")
                    download.percent?.let { append(it).append("% · ") }
                    append(Formatters.bytes(download.bytes))
                    download.totalBytes?.let { append(" of ").append(Formatters.bytes(it)) }
                },
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(top = 4.dp).testTag("download_progress"),
            )
        }
        DownloadState.Resolving, DownloadState.Verifying ->
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp))
        else -> Unit
    }
}
