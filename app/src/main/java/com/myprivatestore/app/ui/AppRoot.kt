package com.myprivatestore.app.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.myprivatestore.app.AppContainer
import com.myprivatestore.app.SessionState
import com.myprivatestore.app.ui.components.BrandMark
import com.myprivatestore.app.ui.components.copyToClipboard
import com.myprivatestore.app.installation.InstallIntents
import com.myprivatestore.app.ui.components.openLink
import com.myprivatestore.app.ui.details.AppDetailsScreen
import com.myprivatestore.app.ui.details.DetailsActions
import com.myprivatestore.app.ui.signin.SignInActions
import com.myprivatestore.app.ui.signin.SignInScreen
import com.myprivatestore.app.ui.signin.SignInViewModel
import com.myprivatestore.app.ui.store.StoreActions
import com.myprivatestore.app.ui.guide.GuideScreen
import com.myprivatestore.app.ui.settings.SettingsActions
import com.myprivatestore.app.ui.settings.SettingsScreen
import com.myprivatestore.app.ui.settings.SettingsViewModel
import com.myprivatestore.app.ui.store.StoreScreen
import com.myprivatestore.app.ui.store.StoreViewModel
import com.myprivatestore.app.ui.store.UiCommand
import kotlinx.coroutines.launch

@Composable
fun AppRoot(container: AppContainer, mainViewModel: MainViewModel) {
    val session by mainViewModel.session.collectAsStateWithLifecycle()
    val backStack by mainViewModel.backStack.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    BackHandler(enabled = backStack.size > 1) { mainViewModel.back() }

    val destination = backStack.lastOrNull()
    if (session == SessionState.Loading || destination == null) {
        Splash()
        return
    }

    // Activity-scoped store state shared by list and details; exists once onboarding is done.
    val storeViewModel: StoreViewModel? = if (session is SessionState.Ready) {
        viewModel(factory = viewModelFactory { initializer { StoreViewModel(container) } })
    } else null
    val commandHandler = storeViewModel?.let { rememberCommandHandler(it) }

    if (storeViewModel != null) {
        LifecycleResumeEffect(storeViewModel) {
            storeViewModel.onResume()
            onPauseOrDispose { }
        }
        LaunchedEffect(storeViewModel) {
            storeViewModel.messageFlow.collect { snackbarHostState.showSnackbar(it) }
        }
    }

    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val onCopy: (String, String) -> Unit = { label, text ->
        copyToClipboard(context, label, text)
        scope.launch { snackbarHostState.showSnackbar("Copied $label to clipboard") }
    }

    Surface(color = MaterialTheme.colorScheme.background) {
        when (destination) {
            is Destination.SignIn -> {
                val vm: SignInViewModel = viewModel(
                    key = "signin-${destination.fromSettings}",
                    factory = viewModelFactory { initializer { SignInViewModel(container, destination.fromSettings) } },
                )
                val state by vm.state.collectAsStateWithLifecycle()
                val token by vm.token.collectAsStateWithLifecycle()
                val onSignedIn: () -> Unit = { if (destination.fromSettings) mainViewModel.back() }
                SignInScreen(
                    state = state,
                    token = token,
                    actions = SignInActions(
                        onStartDeviceFlow = { vm.startDeviceFlow(onSignedIn) },
                        onCancelDeviceFlow = vm::cancelDeviceFlow,
                        onOpenVerification = { code, uri ->
                            copyToClipboard(context, "GitHub code", code)
                            if (!openLink(context, uri)) scope.launch { snackbarHostState.showSnackbar("Open $uri in a browser and enter the code.") }
                        },
                        onContinueWithoutSignIn = vm::continueWithoutSignIn,
                        onToggleTokenSection = vm::toggleTokenSection,
                        onTokenChange = vm::onTokenChange,
                        onToggleTokenVisibility = vm::toggleTokenVisibility,
                        onSignInWithToken = { vm.signInWithToken(onSignedIn) },
                        onOpenGuide = { mainViewModel.navigate(Destination.Guide) },
                        onBack = if (destination.fromSettings) ({ mainViewModel.back() }) else null,
                    ),
                )
            }
            Destination.Store -> if (storeViewModel != null && commandHandler != null) {
                val state by storeViewModel.uiState.collectAsStateWithLifecycle()
                StoreScreen(
                    state = state,
                    snackbarHostState = snackbarHostState,
                    iconLoader = storeViewModel.iconLoader,
                    actions = StoreActions(
                        onRefresh = storeViewModel::refresh,
                        onOpenApp = { mainViewModel.navigate(Destination.Details(it)) },
                        onPrimaryAction = { commandHandler(storeViewModel.onPrimaryAction(it)) },
                        onOpenSettings = { mainViewModel.navigate(Destination.Settings) },
                        onOpenGuide = { mainViewModel.navigate(Destination.Guide) },
                        onSignIn = { mainViewModel.navigate(Destination.SignIn(fromSettings = true)) },
                        onQueryChange = storeViewModel::onQueryChange,
                        onCategorySelected = storeViewModel::onCategorySelected,
                    ),
                )
            } else Splash()
            is Destination.Details -> if (storeViewModel != null && commandHandler != null) {
                val state by storeViewModel.uiState.collectAsStateWithLifecycle()
                AppDetailsScreen(
                    item = state.allItems.firstOrNull { it.app.id == destination.appId },
                    snackbarHostState = snackbarHostState,
                    iconLoader = storeViewModel.iconLoader,
                    actions = DetailsActions(
                        onBack = { mainViewModel.back() },
                        onPrimaryAction = { commandHandler(storeViewModel.onPrimaryAction(it)) },
                        onCancel = storeViewModel::cancel,
                        onDismiss = storeViewModel::dismiss,
                        onDownloadAgain = storeViewModel::download,
                        onLinkFailed = { storeViewModel.showMessage("No browser is available to open the link.") },
                    ),
                )
            } else Splash()
            Destination.Guide -> GuideScreen(
                snackbarHostState = snackbarHostState,
                onBack = { mainViewModel.back() },
                onCopy = onCopy,
            )
            Destination.Settings -> {
                val vm: SettingsViewModel = viewModel(
                    factory = viewModelFactory { initializer { SettingsViewModel(container, context.applicationContext) } },
                )
                val state by vm.uiState.collectAsStateWithLifecycle()
                LaunchedEffect(vm) { vm.messageFlow.collect { snackbarHostState.showSnackbar(it) } }
                LifecycleResumeEffect(vm) {
                    vm.refreshStorage()
                    onPauseOrDispose { }
                }
                val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                    vm.onNotificationPermissionResult()
                }
                SettingsScreen(
                    state = state,
                    snackbarHostState = snackbarHostState,
                    actions = SettingsActions(
                        onBack = { mainViewModel.back() },
                        onSignIn = { mainViewModel.navigate(Destination.SignIn(fromSettings = true)) },
                        onSignOut = vm::signOut,
                        onSaveCatalogSource = vm::saveCatalogSource,
                        onResetCatalogSource = vm::resetCatalogSource,
                        onClearSourceError = vm::clearSourceError,
                        onClearCache = vm::clearCache,
                        onDeleteApks = vm::deleteDownloadedApks,
                        onResetAll = vm::resetAll,
                        onOpenGuide = { mainViewModel.navigate(Destination.Guide) },
                        onUpdateChecksChange = { enabled ->
                            vm.setUpdateChecks(enabled)
                            if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onIntervalChange = vm::setInterval,
                        onDetailedChange = vm::setDetailedNotifications,
                    ),
                )
            }
        }
    }
}

/**
 * Launches the "Install unknown apps" settings page and the system installer with
 * activity-result launchers, so Bolt Store regains control (and re-checks PackageManager)
 * when the user comes back.
 */
@Composable
private fun rememberCommandHandler(vm: StoreViewModel): (UiCommand?) -> Unit {
    val context = LocalContext.current
    val installerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val installResult = result.data?.takeIf { it.hasExtra(InstallIntents.EXTRA_INSTALL_RESULT) }?.getIntExtra(InstallIntents.EXTRA_INSTALL_RESULT, 1)
        vm.pendingInstallAppId?.let { vm.onInstallerResult(it, result.resultCode, installResult) }
    }
    fun launchInstaller(cmd: UiCommand.LaunchInstaller) {
        try {
            installerLauncher.launch(cmd.intent)
        } catch (_: ActivityNotFoundException) {
            try {
                installerLauncher.launch(cmd.fallback)
            } catch (_: ActivityNotFoundException) {
                vm.onInstallerUnavailable(cmd.appId)
            }
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val appId = vm.pendingInstallAppId ?: return@rememberLauncherForActivityResult
        (vm.onPermissionResult(appId) as? UiCommand.LaunchInstaller)?.let(::launchInstaller)
    }
    return { command ->
        when (command) {
            is UiCommand.OpenPermissionSettings -> try {
                permissionLauncher.launch(command.intent)
            } catch (_: ActivityNotFoundException) {
                vm.showMessage("Open Settings > Apps > Special app access > Install unknown apps > Bolt Store and allow it.")
            }
            is UiCommand.LaunchInstaller -> launchInstaller(command)
            is UiCommand.OpenApp -> try {
                context.startActivity(command.intent)
            } catch (_: ActivityNotFoundException) {
                vm.showMessage("The app could not be opened.")
            }
            null -> Unit
        }
    }
}

@Composable
private fun Splash() {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BrandMark(size = 72.dp, contentDescription = "Bolt Store")
        Spacer(Modifier.height(24.dp))
        CircularProgressIndicator()
    }
}
