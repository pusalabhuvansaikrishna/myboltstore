package com.myprivatestore.app.ui.signin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.myprivatestore.app.ui.components.AppIcons
import com.myprivatestore.app.ui.components.BannerTone
import com.myprivatestore.app.ui.components.BrandMark
import com.myprivatestore.app.ui.components.MessageBanner
import com.myprivatestore.app.ui.components.SecureWindow

/** Sign-in screen callbacks. */
class SignInActions(
    val onStartDeviceFlow: () -> Unit = {},
    val onCancelDeviceFlow: () -> Unit = {},
    /** Copies the code and opens the verification page in the browser. */
    val onOpenVerification: (code: String, uri: String) -> Unit = { _, _ -> },
    val onContinueWithoutSignIn: () -> Unit = {},
    val onToggleTokenSection: () -> Unit = {},
    val onTokenChange: (String) -> Unit = {},
    val onToggleTokenVisibility: () -> Unit = {},
    val onSignInWithToken: () -> Unit = {},
    val onOpenGuide: () -> Unit = {},
    val onBack: (() -> Unit)? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignInScreen(state: SignInUiState, token: String, actions: SignInActions) {
    // A token can be typed and revealed here: block screenshots/recents thumbnails.
    if (state.tokenSectionOpen) SecureWindow()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (state.fromSettings) "GitHub account" else "Welcome") },
                navigationIcon = {
                    actions.onBack?.let { back -> IconButton(onClick = back) { Icon(AppIcons.Back, contentDescription = "Back") } }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            SignInContent(state, token, actions, Modifier.widthIn(max = 600.dp))
        }
    }
}

@Composable
fun SignInContent(state: SignInUiState, token: String, actions: SignInActions, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BrandMark(size = 56.dp)
            Spacer(Modifier.width(14.dp))
            Column {
                Text("Bolt Store", style = MaterialTheme.typography.headlineSmall)
                Text("Your personal Android app store on GitHub", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        state.notice?.let { MessageBanner(it, BannerTone.WARNING) }
        state.account?.let {
            MessageBanner("You are signed in as @${it.login}. Signing in again replaces this session.", BannerTone.SUCCESS, title = "Signed in")
        }

        Text(
            "Public apps work without an account. Sign in with GitHub to also see apps whose repositories are private. " +
                "Bolt Store only asks for read access, keeps the sign-in encrypted with Android Keystore on this device and only sends it to api.github.com.",
            style = MaterialTheme.typography.bodyMedium,
        )

        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            DeviceFlowCard(state, actions)
        }

        if (!state.fromSettings) {
            OutlinedButton(
                onClick = actions.onContinueWithoutSignIn,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth().testTag("continue_without_signin"),
            ) { Text("Continue without signing in") }
        }

        HorizontalDivider()
        TextButton(onClick = actions.onToggleTokenSection, modifier = Modifier.testTag("token_section_toggle")) {
            Text(if (state.tokenSectionOpen) "Hide personal access token option" else "Use a personal access token instead")
        }
        if (state.tokenSectionOpen) TokenSection(state, token, actions)

        TextButton(onClick = actions.onOpenGuide) {
            Icon(AppIcons.Guide, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("How Bolt Store works")
        }
    }
}

@Composable
private fun DeviceFlowCard(state: SignInUiState, actions: SignInActions) {
    if (!state.deviceFlowAvailable) {
        MessageBanner(
            "\"Sign in with GitHub\" is not configured in this build (no GitHub App client ID). Use a personal access token below, or rebuild with bolt.githubClientId set.",
            BannerTone.INFO,
        )
        return
    }
    when (val flow = state.deviceFlow) {
        DeviceFlowState.Idle, is DeviceFlowState.Failed -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (flow is DeviceFlowState.Failed) MessageBanner(flow.message, BannerTone.ERROR, title = "Sign-in failed")
            Button(
                onClick = actions.onStartDeviceFlow,
                enabled = !state.tokenBusy,
                modifier = Modifier.fillMaxWidth().testTag("signin_github_button"),
            ) {
                Icon(AppIcons.Person, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Sign in with GitHub")
            }
        }
        DeviceFlowState.Requesting, DeviceFlowState.Completing -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
            Text(if (flow == DeviceFlowState.Requesting) "Contacting GitHub…" else "Finishing sign-in…")
        }
        is DeviceFlowState.WaitingForUser -> Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("1. Copy this code", style = MaterialTheme.typography.titleSmall)
                Text(
                    flow.userCode,
                    style = MaterialTheme.typography.headlineMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("device_user_code"),
                )
                Text("2. Enter it on GitHub and authorize Bolt Store", style = MaterialTheme.typography.titleSmall)
                Button(onClick = { actions.onOpenVerification(flow.userCode, flow.verificationUri) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(AppIcons.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Copy code and open GitHub")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Waiting for you to authorize… then return here.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = actions.onCancelDeviceFlow) { Text("Cancel") }
                }
            }
        }
    }
}

@Composable
private fun TokenSection(state: SignInUiState, token: String, actions: SignInActions) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = token,
            onValueChange = actions.onTokenChange,
            label = { Text("Fine-grained personal access token") },
            placeholder = { Text("github_pat_…") },
            singleLine = true,
            isError = state.tokenError != null,
            supportingText = (state.tokenError ?: state.tokenAdvice)?.let { { Text(it) } },
            visualTransformation = if (state.tokenVisible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { actions.onSignInWithToken() }),
            trailingIcon = {
                IconButton(onClick = actions.onToggleTokenVisibility) {
                    Icon(
                        if (state.tokenVisible) AppIcons.VisibilityOff else AppIcons.Visibility,
                        contentDescription = if (state.tokenVisible) "Hide token" else "Show token",
                    )
                }
            },
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth().testTag("token_field"),
        )
        Text(
            "GitHub > Settings > Developer settings > Fine-grained tokens. Repository access: only your app repositories and the Bolt Store repository. Permissions: Contents → Read-only. Set an expiry date.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = actions.onSignInWithToken, enabled = !state.busy, modifier = Modifier.fillMaxWidth().testTag("token_signin_button")) {
            if (state.tokenBusy) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text("Sign in with token")
        }
    }
}
