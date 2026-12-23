# Prepare Your App for Bolt Store

This is the same guide that is built into the app (**Store → book icon** or **Settings → Publishing guide**),
where every snippet has a Copy button. Source of truth: `ui/guide/GuideText.kt`.

## A. How it works

- Each app lives in its own GitHub repository and publishes signed APKs as GitHub Release assets.
- The Bolt Store repository contains catalog.json, a short list of app repositories (name, description, owner/repo, category, icon, visibility).
- Bolt Store reads the catalog, asks GitHub for each repository's newest published release and finds its APK.
- It compares the release with the version installed on this device and shows Download, Update or Open.
- Downloads are verified (size, SHA-256, package, version, signature) and installed only through Android's installer, with your confirmation.

## B. What each app needs

- A stable applicationId (package name) that never changes
- A versionCode that increases with every release
- A signed release APK (not an .aab bundle, not a debug build)
- The same signing key for every future update
- A published (non-draft) GitHub Release in the app's repository with the .apk attached
- One entry for the app in catalog.json in the Bolt Store repository

## C. Versioning

```kotlin
android {
    defaultConfig {
        applicationId = "com.example.myapp"   // never change after the first release
        versionCode = 3                      // +1 for every release
        versionName = "1.2.0"                // the release tag is v1.2.0
    }
}
```

Bolt Store compares `versionCode` when the release declares it (the release workflow does), otherwise the
version name from the tag.

## D. Signing

- Release APKs must be signed, always with the same key.
- Android refuses updates signed with a different key.
- Keep the keystore only in GitHub Actions secrets and a secure backup.

> **Warning:** Never put keystores, keystore passwords or GitHub tokens in any repository. Store them only as GitHub Actions secrets and back up the keystore securely (for example in a password manager plus an offline copy). If the signing key is lost, existing installations cannot be updated; users would have to uninstall and lose app data.

## E. Publish with GitHub Actions (recommended)

Workflow template: [examples/github-actions/release-apk.yml](examples/github-actions/release-apk.yml) ·
secrets: [GITHUB_SETUP.md](GITHUB_SETUP.md#3-per-app-repository-signing-secrets-and-workflow).

```bash
# One-time: add the release workflow (.github/workflows/release-apk.yml) and
# these repository secrets (Settings > Secrets and variables > Actions):
#   SIGNING_KEYSTORE_BASE64   base64 of your release keystore (.jks)
#   SIGNING_KEYSTORE_PASSWORD
#   SIGNING_KEY_ALIAS
#   SIGNING_KEY_PASSWORD

# Every release: bump versionCode/versionName, commit, then tag and push
git tag v1.2.0
git push origin v1.2.0
# The workflow builds, signs, verifies and publishes the APK as a GitHub Release.
```

## F. Publish manually

```bash
# Build and sign
./gradlew assembleRelease

# Publish (GitHub CLI) in the APP's own repository
gh release create v1.2.0 app-release.apk#myapp-v1.2.0.apk \
  --repo OWNER/MYAPP --title "MyApp 1.2.0" --notes "What's new…"

# Optional but recommended: add this invisible line to the release notes so
# Bolt Store knows the exact versionCode before downloading:
<!-- boltstore {"packageName":"com.example.myapp","versionCode":3,"versionName":"1.2.0"} -->
```

## G. Add an app to the store

Add one entry to the `apps` array of `catalog.json` in the Bolt Store repository and commit. Only `owner` and
`repo` are needed to find releases; versions are never written into the catalog. Field reference:
[CATALOG_FORMAT.md](CATALOG_FORMAT.md).

```json
{
  "id": "myapp",
  "name": "MyApp",
  "description": "What the app does.",
  "owner": "your-github-user",
  "repo": "MyApp",
  "packageName": "com.example.myapp",
  "category": "Tools",
  "iconPath": "icons/myapp.png",
  "visibility": "private",
  "order": 10
}
```

A complete `catalog.json`:

```json
{
  "schemaVersion": 2,
  "storeName": "Bolt Store",
  "apps": [
    {
      "id": "myapp",
      "name": "MyApp",
      "description": "What the app does.",
      "owner": "your-github-user",
      "repo": "MyApp",
      "packageName": "com.example.myapp",
      "category": "Tools",
      "iconPath": "icons/myapp.png",
      "visibility": "private",
      "order": 10
    }
  ]
}
```

## H. Updating an app

1. Change the app.
2. Increase versionCode and update versionName.
3. Keep the same applicationId and signing key.
4. Publish a new GitHub Release (push a tag v<versionName> when using the workflow).
5. Tap Refresh in Bolt Store – the app shows Update. The catalog does not need to change.

## I. Common problems

| Symptom | Fix |
|---|---|
| "No published release yet" | Publish a release (not a draft). Pre-releases are ignored unless the catalog entry sets "includePrereleases": true. |
| "No usable APK asset" | Attach a .apk file to the release. .aab bundles and source archives cannot be installed. |
| "Repository not found" | Check owner/repo in catalog.json. For a private repository, sign in with an account that can read it (with the GitHub App installed on that repository). |
| Update not offered | versionCode was probably not increased. Android and Bolt Store refuse same-or-lower versions. |
| "Signed with a different key" | Updates must be signed with the original key. Otherwise the app must be uninstalled first (data loss). |
| "Checksum does not match" | The download was corrupted or the asset was replaced. Refresh and retry; re-upload the APK if it persists. |
| Rate limit reached | Signed-out use is limited to 60 GitHub requests per hour. Sign in to get 5,000. |
| Debug build warning | Distribute a signed release build, not app-debug.apk. |
| Token or keystore committed by mistake | Revoke/rotate it immediately on GitHub and remove it from the repository history. |

## J. Prompt for coding agents

Paste this into a coding agent working on the app you want to publish:

```text
Prepare this Android project for distribution through Bolt Store (a personal app store that installs signed APKs from each app repository's GitHub Releases).

1. Keep the existing applicationId exactly. Never change it for an app that is already installed anywhere.
2. Increase versionCode by at least 1 and set versionName (e.g. 1.2.0). Release tags are v<versionName>.
3. Do not commit keystores, passwords or tokens. Read signing values only from CI secrets or a git-ignored file. If no release key exists, stop and ask me instead of generating one for an already-published app.
4. Add a GitHub Actions workflow triggered by tags v* that: checks out the code, sets up JDK 17 and the Android SDK, runs ./gradlew assembleRelease, signs the APK with apksigner using secrets SIGNING_KEYSTORE_BASE64 / SIGNING_KEYSTORE_PASSWORD / SIGNING_KEY_ALIAS / SIGNING_KEY_PASSWORD, verifies it (apksigner verify, aapt2 dump badging), refuses debuggable builds and tag/versionName mismatches, and creates a GitHub Release with the APK as asset (name <app-id>-v<versionName>.apk) using GITHUB_TOKEN with contents: write.
5. In the release notes append: <!-- boltstore {"packageName":"…","versionCode":N,"versionName":"…","minSdk":N,"sha256":"…","asset":"…"} --> (values read from the built APK).
6. Report the package name, versionCode, signing certificate SHA-256 fingerprint and a catalog.json entry: id, name, description, owner, repo, packageName, category, iconPath (optional), visibility (public/private), order.
```
