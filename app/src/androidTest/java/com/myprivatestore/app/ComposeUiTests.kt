package com.myprivatestore.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.myprivatestore.app.auth.Account
import com.myprivatestore.app.model.ApkAssetInfo
import com.myprivatestore.app.model.AppStatus
import com.myprivatestore.app.model.CatalogApp
import com.myprivatestore.app.model.DownloadState
import com.myprivatestore.app.model.InstalledState
import com.myprivatestore.app.model.ReleaseInfo
import com.myprivatestore.app.model.ReleaseMetadata
import com.myprivatestore.app.model.RepoRef
import com.myprivatestore.app.model.StatusMapper
import com.myprivatestore.app.model.StoreApp
import com.myprivatestore.app.model.Visibility
import com.myprivatestore.app.security.AuthMethod
import com.myprivatestore.app.ui.guide.GuideContent
import com.myprivatestore.app.ui.guide.GuideText
import com.myprivatestore.app.ui.settings.SettingsActions
import com.myprivatestore.app.ui.settings.SettingsContent
import com.myprivatestore.app.ui.settings.SettingsUiState
import com.myprivatestore.app.ui.signin.SignInActions
import com.myprivatestore.app.ui.signin.SignInContent
import com.myprivatestore.app.ui.signin.SignInUiState
import com.myprivatestore.app.ui.store.AppItem
import com.myprivatestore.app.ui.store.StoreActions
import com.myprivatestore.app.ui.store.StoreContent
import com.myprivatestore.app.ui.store.StoreUiState
import com.myprivatestore.app.ui.theme.MyPrivateStoreTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** UI tests with hand-built state only: no network, no GitHub account needed. */
@RunWith(AndroidJUnit4::class)
class ComposeUiTests {

    @get:Rule
    val compose = createComposeRule()

    private fun storeApp(id: String, versionCode: Long, visibility: Visibility = Visibility.PUBLIC): StoreApp {
        val entry = CatalogApp(
            id = id, name = "App $id", description = "Description of $id", repository = RepoRef("octo", id),
            packageName = "com.example.$id", category = "Tools", iconPath = null, iconUrl = null,
            visibility = visibility, order = 1, includePrereleases = false, apkAssetPattern = null,
            signingCertificateSha256 = null,
        )
        val release = ReleaseInfo(
            id = versionCode, tag = "v1.$versionCode", name = "v1.$versionCode", publishedAt = "2026-12-01T00:00:00Z",
            htmlUrl = null, notes = "", prerelease = false,
            asset = ApkAssetInfo(versionCode, "$id.apk", 12_345_678, "a".repeat(64)),
            metadata = ReleaseMetadata(packageName = "com.example.$id", versionCode = versionCode, versionName = "1.$versionCode", minSdk = 21),
        )
        return StoreApp(entry, release, releaseError = null)
    }

    private fun item(app: StoreApp, installed: InstalledState): AppItem {
        val status = StatusMapper.status(app, installed, DownloadState.Idle, 34)
        return AppItem(app, installed, DownloadState.Idle, status, StatusMapper.action(status, installed))
    }

    @Test
    fun storeListRendersInstallUpdateAndOpenButtons() {
        val items = listOf(
            item(storeApp("fresh", 3), InstalledState.NotInstalled),
            item(storeApp("outdated", 5, Visibility.PRIVATE), InstalledState.Installed(4, "1.4")),
            item(storeApp("current", 2), InstalledState.Installed(2, "1.2")),
        )
        val state = StoreUiState(loading = false, storeName = "Test Store", hasCatalog = true, items = items, allItems = items, updateCount = 1)
        val clicked = mutableListOf<String>()
        compose.setContent {
            MyPrivateStoreTheme { StoreContent(state, null, StoreActions(onPrimaryAction = { clicked += it.app.id })) }
        }
        compose.onNodeWithText("App fresh").assertIsDisplayed()
        compose.onNodeWithTag("primary_action_fresh").assertTextContains("Install")
        compose.onNodeWithTag("primary_action_outdated").assertTextContains("Update")
        compose.onNodeWithTag("primary_action_current").assertTextContains("Open")
        compose.onNodeWithText(AppStatus.UPDATE.label).assertIsDisplayed()
        compose.onNodeWithText("1 update available").assertIsDisplayed()
        compose.onNodeWithTag("primary_action_outdated").performClick()
        assertEquals(listOf("outdated"), clicked)
    }

    @Test
    fun storeShowsCachedBannerAndEmptyState() {
        val state = StoreUiState(loading = false, hasCatalog = true, fromCache = true, fetchedAtMillis = 0L)
        compose.setContent { MyPrivateStoreTheme { StoreContent(state, null, StoreActions()) } }
        compose.onNodeWithText("Showing saved catalog").assertIsDisplayed()
        compose.onNodeWithText("This store has no apps yet").assertIsDisplayed()
    }

    @Test
    fun storeHintsAboutHiddenPrivateApps() {
        var signIns = 0
        val state = StoreUiState(loading = false, hasCatalog = true, hiddenPrivateCount = 2)
        compose.setContent { MyPrivateStoreTheme { StoreContent(state, null, StoreActions(onSignIn = { signIns++ })) } }
        compose.onNodeWithText("Sign in").performClick()
        assertEquals(1, signIns)
    }

    @Test
    fun signInShowsDeviceFlowAndContinueWithoutAccount() {
        var continued = 0
        var started = 0
        compose.setContent {
            MyPrivateStoreTheme {
                SignInContent(
                    SignInUiState(deviceFlowAvailable = true), "",
                    SignInActions(onContinueWithoutSignIn = { continued++ }, onStartDeviceFlow = { started++ }),
                )
            }
        }
        compose.onNodeWithTag("signin_github_button").performScrollTo().performClick()
        compose.onNodeWithTag("continue_without_signin").performScrollTo().performClick()
        assertEquals(1, started)
        assertEquals(1, continued)
    }

    @Test
    fun signInTokenSectionShowsValidationError() {
        compose.setContent {
            MyPrivateStoreTheme {
                SignInContent(
                    SignInUiState(tokenSectionOpen = true, tokenError = "The token must not contain spaces or line breaks."),
                    "not a token", SignInActions(),
                )
            }
        }
        compose.onNodeWithTag("token_field").performScrollTo()
        compose.onNodeWithText("The token must not contain spaces or line breaks.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Show token").assertExists()
    }

    @Test
    fun guideCopyButtonsCopyTheExpectedText() {
        val copies = mutableMapOf<String, String>()
        compose.setContent { MyPrivateStoreTheme { GuideContent(onCopy = { label, text -> copies[label] = text }) } }
        val expected = mapOf(
            "versioning example" to GuideText.VERSIONING_SNIPPET,
            "release steps" to GuideText.RELEASE_WORKFLOW,
            "catalog entry" to GuideText.SAMPLE_APP_ENTRY,
            "catalog.json" to GuideText.SAMPLE_CATALOG,
            "coding-agent prompt" to GuideText.AGENT_PROMPT,
        )
        expected.keys.forEach { label ->
            compose.onNodeWithTag("guide_list").performScrollToNode(hasText("Copy $label"))
            compose.onNodeWithText("Copy $label").performClick()
        }
        expected.forEach { (label, text) -> assertEquals(text, copies[label]) }
        assertTrue(GuideText.AGENT_PROMPT.contains("applicationId"))
    }

    @Test
    fun settingsSignOutRequiresConfirmation() {
        var signOuts = 0
        val state = SettingsUiState(account = Account("octo", 1, AuthMethod.DEVICE_FLOW), appVersion = "1.1.0 (2)")
        compose.setContent { MyPrivateStoreTheme { SettingsContent(state, SettingsActions(onSignOut = { signOuts++ })) } }
        compose.onNodeWithText("@octo").assertIsDisplayed()
        compose.onNodeWithTag("signout_button").performScrollTo().performClick()
        compose.onNodeWithText("Sign out?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, signOuts)

        compose.onNodeWithTag("signout_button").performScrollTo().performClick()
        compose.onNodeWithTag("confirm_signout").performClick()
        assertEquals(1, signOuts)
    }
}
