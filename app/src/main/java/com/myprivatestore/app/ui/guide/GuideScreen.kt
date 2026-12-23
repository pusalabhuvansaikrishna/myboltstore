package com.myprivatestore.app.ui.guide

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.myprivatestore.app.ui.components.AppIcons
import com.myprivatestore.app.ui.components.BannerTone
import com.myprivatestore.app.ui.components.CopyableBlock
import com.myprivatestore.app.ui.components.MessageBanner
import com.myprivatestore.app.ui.components.SectionTitle

/** "Prepare Your App": how to publish an app through Bolt Store. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuideScreen(
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onCopy: (label: String, text: String) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Publishing guide") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = "Back") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        GuideContent(onCopy = onCopy, contentPadding = padding)
    }
}

@Composable
fun GuideContent(onCopy: (label: String, text: String) -> Unit, contentPadding: PaddingValues = PaddingValues()) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("guide_list"),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Text(
                "How Bolt Store finds your apps, and how to publish and add new ones. Every command and template can be copied.",
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        item { Section("A. How it works") { Bullets(GuideText.howItWorks) } }
        item { Section("B. What each app needs") { Bullets(GuideText.requirements) } }
        item {
            Section("C. Versioning") {
                CopyableBlock("versioning example", GuideText.VERSIONING_SNIPPET, onCopy)
                Para("Bolt Store compares versionCode when the release declares it (the release workflow does), otherwise the version name from the tag.")
            }
        }
        item {
            Section("D. Signing") {
                Bullets(
                    listOf(
                        "Release APKs must be signed, always with the same key.",
                        "Android refuses updates signed with a different key.",
                        "Keep the keystore only in GitHub Actions secrets and a secure backup.",
                    )
                )
                MessageBanner(GuideText.SECURITY_NOTE, BannerTone.WARNING)
            }
        }
        item {
            Section("E. Publish with GitHub Actions (recommended)") {
                CopyableBlock("release steps", GuideText.RELEASE_WORKFLOW, onCopy)
            }
        }
        item {
            Section("F. Publish manually") {
                CopyableBlock("manual release", GuideText.MANUAL_RELEASE, onCopy)
            }
        }
        item {
            Section("G. Add an app to the store") {
                Para("Add one entry to the apps array of catalog.json in the Bolt Store repository and commit. Only owner and repo are needed to find releases; versions are never written into the catalog.")
                CopyableBlock("catalog entry", GuideText.SAMPLE_APP_ENTRY, onCopy)
                Para("A complete catalog.json:")
                CopyableBlock("catalog.json", GuideText.SAMPLE_CATALOG, onCopy)
            }
        }
        item {
            Section("H. Updating an app") {
                GuideText.updateSteps.forEachIndexed { i, step -> Para("${i + 1}. $step") }
            }
        }
        item {
            Section("I. Common problems") {
                GuideText.commonFailures.forEach { (title, fix) ->
                    Column {
                        Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text(fix, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        item {
            Section("J. Prompt for coding agents") {
                Para("Paste this into a coding agent working on the app you want to publish:")
                CopyableBlock("coding-agent prompt", GuideText.AGENT_PROMPT, onCopy)
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(title)
        content()
    }
}

@Composable
private fun Para(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun Bullets(items: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items.forEach { item ->
            Row {
                Text("•", modifier = Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyMedium)
                Text(item, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
