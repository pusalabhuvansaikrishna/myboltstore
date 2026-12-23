# Bolt Store

A lightweight, security-focused **personal Android app store powered by GitHub Releases**.

Bolt Store reads a small catalog (`catalog.json`) that lists **app repositories**. For every app it asks the
GitHub REST API for the **latest published release**, finds the APK asset, shows name, version, date, size
and release notes, compares it with the version installed on the phone, and – when you tap
**Install / Update** – downloads the APK with progress, verifies it and hands it to Android's **standard
package installer**. It never installs silently.

- **Public repositories work without an account.** Apps in **private** repositories appear after
  **Sign in with GitHub** (OAuth device flow – no client secret in the APK, no password typed into the app).
- Sessions are encrypted with an **Android Keystore** key and only ever sent to GitHub.
- Adding an app = adding one entry to `catalog.json`. Publishing a version = pushing a tag `v<versionName>`;
  a GitHub Actions workflow builds, signs and publishes the APK.
- No analytics, ads, Firebase, WebView or tracking.

---

## Contents

- [How it works](#how-it-works)
- [Features](#features)
- [Architecture](#architecture)
- [Build, test and run](#build-test-and-run)
- [One-time GitHub setup](#one-time-github-setup)
- [Publishing an app version](#publishing-an-app-version)
- [Adding another app](#adding-another-app)
- [Releasing Bolt Store itself](#releasing-bolt-store-itself)
- [Android permissions](#android-permissions)
- [Security limitations](#security-limitations)
- [Troubleshooting](#troubleshooting)
- [Further documentation](#further-documentation)

## How it works

```
 Bolt Store repository (this one)             App repositories (one per app)
 ├── catalog.json   ── lists ───────────────▶ owner/GPSMock       Releases: v1.0 ─ gpsmock-v1.0.apk
 ├── icons/geox.png                           owner/CallRecorder  Releases: v1.0 ─ callrecorder-v1.0.apk
 └── Releases: v1.1.0 ─ myprivatestore-v1.1.0.apk (Bolt Store updates itself like any other app)
```

1. On start/refresh the app fetches `catalog.json` (default: `bolt.catalogRepo` in `gradle.properties`;
   changeable under **Settings → Catalog**) with an ETag conditional request.
2. For every visible entry it calls `GET /repos/{owner}/{repo}/releases` (also ETag-cached) and picks the newest
   **published, non-draft** release (pre-releases only if `includePrereleases`) that contains an `.apk` asset.
   The asset is selected by name (metadata → `apkAssetPattern` → not debug/unsigned → device ABI → universal) –
   never "the first asset".
3. The publishing workflow embeds an invisible marker in the release notes
   (`<!-- boltstore {"packageName":…,"versionCode":…,"minSdk":…,"sha256":…} -->`). With it Bolt Store knows the
   exact `versionCode` before downloading and can show **Update** reliably. Without it, version names are compared.
4. Download → size/SHA-256 check (GitHub's asset `digest`, or the marker) → APK parse (package, versionCode,
   minSdk, signature vs. installed app, optional certificate pin) → Android installer.

## Features

- Store list with icons, versions, status, download progress (%), **search**, **category filter**, a **Refresh** button, update count, dark theme, layout capped for tablets/landscape.
- Details screen: icon, description, latest + installed version, publish date, size, release notes, links to the GitHub repository and release page, SHA-256, primary action (Install / Update / Open / Retry / Cancel).
- Download: resumable (HTTP Range) after network interruptions, automatic retries, storage-space check, cancel, verification, app-private storage, cleanup after install.
- Update detection via `PackageManager` versionCode/versionName; signature mismatch, downgrade and minSdk problems are detected **before** the installer opens.
- Offline mode: last catalog and release data are cached per account and shown with a clear "saved" banner.
- Optional periodic background update check (WorkManager) with generic notifications.
- One broken repository (not found, no release, no APK, no access) never breaks the rest of the store.

## Architecture

Single `:app` module, manual dependency injection (`AppContainer`), no navigation or DI framework.

```
com.myprivatestore.app
├── MyPrivateStoreApp / AppContainer   process-wide singletons, session state (Loading / NeedsOnboarding / Ready)
├── auth/           AuthManager – device flow, PAT sign-in, token refresh, expiry, sign-out (TokenProvider)
├── model/          Catalog / release / GitHub DTOs, StoreApp, AppStatus + StatusMapper, VersionNames
├── data/           CatalogParser (schemaVersion 2), ReleaseResolver (release + APK selection), StoreCache (per-account), SettingsStore
├── security/       KeystoreTokenCipher (AES-256-GCM), CredentialStore (encrypted AuthSession), Redactor, InputValidation
├── network/        GitHubClient (REST, ETag, Range), GitHubAuthClient (device flow), HttpClients (host guard), RedirectPolicy, ErrorMapping
├── repository/     StoreRepository (catalog + parallel release resolution, offline fallback), IconRepository
├── download/       DownloadCoordinator (download → verify → install state machine), StreamingFileWriter (resume), ApkStorage
├── installation/   PackageInfoReader, ApkValidator (pure checks), InstallIntents (FileProvider, result codes)
├── update/         UpdateCheckWorker, UpdateScheduler, UpdateNotifier
└── ui/             Compose screens: signin, store, details, guide, settings; theme; components
```

Business rules (catalog validation, release/APK selection, status mapping, APK checks, error mapping, device-flow
parsing) are pure Kotlin and covered by JVM unit tests (MockWebServer for network code).

## Build, test and run

Requirements: Android Studio with AGP 9.4 support (Gradle 9.6.0, AGP 9.4.1, Kotlin 2.4.21), JDK 17+,
SDK Platform 37; devices with Android 8.0+ (minSdk 26).

```bash
./gradlew testDebugUnitTest            # JVM unit tests (also validates the committed catalog.json)
./gradlew assembleDebug                # app/build/outputs/apk/debug/app-debug.apk
./gradlew lintDebug
./gradlew connectedDebugAndroidTest    # Compose UI + Keystore tests on a device/emulator
./gradlew assembleRelease              # unsigned unless MPS_RELEASE_* signing values are provided
```

Non-secret build configuration (`gradle.properties`, `-P…`, or environment variables):

| Property | Env variable | Meaning |
|---|---|---|
| `bolt.githubClientId` | `BOLT_GITHUB_CLIENT_ID` | Public Client ID of your GitHub App (enables **Sign in with GitHub**). Empty → only token sign-in. |
| `bolt.githubScope` | `BOLT_GITHUB_SCOPE` | Leave empty for a GitHub App. |
| `bolt.catalogRepo` | `BOLT_CATALOG_REPO` | `owner/repo` that holds `catalog.json`. |
| `bolt.catalogPath` | `BOLT_CATALOG_PATH` | Path of the catalog in that repo (default `catalog.json`). |

The **client secret is never used** – the device flow and token refresh work without it for GitHub Apps.

## One-time GitHub setup

See [docs/GITHUB_SETUP.md](docs/GITHUB_SETUP.md) for screenshots-level detail. In short:

1. Push this project to a GitHub repository (e.g. `owner/myprivatestore`). Keep it **public** if the store
   should work without sign-in (it contains no secrets); if it is private, every user must sign in.
2. Create a **GitHub App** (Settings → Developer settings → GitHub Apps → New): enable **Device Flow**,
   disable webhooks, Repository permissions **Contents: Read-only** (Metadata read-only is automatic), nothing else.
   Install it on the repositories Bolt Store should read (the app repositories, plus the catalog repo if private).
3. Put the App's **Client ID** in `bolt.githubClientId` (or the repository variable `BOLT_GITHUB_CLIENT_ID`).
4. In every app repository add the four signing secrets (see below) and the workflow `.github/workflows/release-apk.yml`
   ([template](docs/examples/github-actions/release-apk.yml)).

| Secret (per repository) | Content |
|---|---|
| `SIGNING_KEYSTORE_BASE64` | `base64 -w0 release.jks` of the app's **release** keystore |
| `SIGNING_KEYSTORE_PASSWORD` | keystore password |
| `SIGNING_KEY_ALIAS` | key alias |
| `SIGNING_KEY_PASSWORD` | key password |

Publishing uses only the automatic `GITHUB_TOKEN` of the same repository – no personal tokens in CI.

## Publishing an app version

1. Increase `versionCode` and set `versionName` in the app's `build.gradle(.kts)`. Commit.
2. Optionally add `release-notes/v<versionName>.md` (otherwise the commit message is used).
3. `git tag v<versionName> && git push origin v<versionName>`
4. The **Release APK** workflow builds, signs with the release key, refuses debug-signed/debuggable builds,
   checks that the tag matches `versionName` and that `versionCode` increased, and publishes the release.
5. In Bolt Store tap **Refresh** – the new version appears with an **Update** button.

## Adding another app

1. Prepare the app repository as above (release keystore, secrets, workflow) and publish a first release.
2. Add an entry to [`catalog.json`](catalog.json) – only `id`, `name`, `owner`, `repo` are required; `packageName`
   is strongly recommended. Optionally add `icons/<id>.png` and reference it with `iconPath`.
3. If the repository is private, set `"visibility": "private"` and install the GitHub App on it.
4. Commit and push. Phones pick it up on the next refresh. No app update is needed.

Field reference: [docs/CATALOG_FORMAT.md](docs/CATALOG_FORMAT.md) · JSON schema: [catalog.schema.json](catalog.schema.json).

## Releasing Bolt Store itself

`.github/workflows/release.yml` publishes Bolt Store from this repository exactly like an app: bump
`versionCode`/`versionName` in `app/build.gradle.kts`, push tag `v<versionName>`. It also runs the unit tests and
injects `BOLT_GITHUB_CLIENT_ID` / `BOLT_CATALOG_REPO` from repository **variables**. The `bolt-store` entry in
`catalog.json` makes the store offer its own updates. The very first install is done manually (download the APK
from the GitHub release page on the phone, allow the browser to install unknown apps once).

Local signed build (optional, values never committed):

```bash
export MPS_RELEASE_STORE_FILE=/secure/place/boltstore-release.jks
export MPS_RELEASE_STORE_PASSWORD=…  MPS_RELEASE_KEY_ALIAS=…  MPS_RELEASE_KEY_PASSWORD=…
./gradlew assembleRelease
```

## Android permissions

| Permission | Why |
|---|---|
| `INTERNET` | GitHub API and downloads |
| `ACCESS_NETWORK_STATE` | Offline detection, avoid futile requests |
| `REQUEST_INSTALL_PACKAGES` | Hand verified APKs to the system installer (user must allow "Install unknown apps" once and confirm every install) |
| `POST_NOTIFICATIONS` | Optional update notifications (Android 13+, asked only when enabled) |

Package visibility uses a launcher-intent `<queries>` entry, not `QUERY_ALL_PACKAGES`.

## Security limitations

- On a **rooted or compromised device** code running as the app can read the in-memory token. Use the
  read-only GitHub App and sign out / revoke if in doubt (GitHub → Settings → Applications).
- **GitHub hosting does not prove an APK is safe.** Checksums prove integrity, not trustworthiness. Anyone with
  write access to an app repository can publish a release. Pin `signingCertificateSha256` for extra protection.
- Android's signature check protects **update identity** only if the first install came from the right signer.
- The cached catalog and release metadata (names, notes) are stored unencrypted in app-private, no-backup storage,
  separated per account and deleted on sign-out.

Details: [SECURITY.md](SECURITY.md) · [docs/SECURITY_MODEL.md](docs/SECURITY_MODEL.md) · [PRIVACY.md](PRIVACY.md).

## Troubleshooting

| Message / symptom | Fix |
|---|---|
| "Some apps in this store are private" | Sign in with a GitHub account that the GitHub App is installed for. |
| "Repository not found" for a private app | Install the GitHub App on that repository (GitHub → Settings → Applications → Configure). |
| "No published release" | Push a `v…` tag and check the Actions run; drafts are ignored, pre-releases only with `includePrereleases`. |
| "No APK asset" | The release has no `.apk` file, or none matches `apkAssetPattern`. |
| Workflow: "Missing repository secrets" | Add the four `SIGNING_*` secrets; nothing was published. |
| Workflow: "Tag … does not match versionName" | Tag must be exactly `v` + `versionName`. |
| "signed with a different key" | The installed app was signed with another key (e.g. a debug build). Uninstall it first (data loss) or publish with the original key. |
| "GitHub rate limit" | Unauthenticated: 60 requests/hour per IP. Sign in to raise it, or wait for the time shown. |
| "Your GitHub session expired" | Sign in again; private data from the old session was removed. |
| Installer: "App not installed" | Signature conflict, downgrade, insufficient storage, or incompatible ABI – Bolt Store shows the reason when Android reports it. |

## Further documentation

- [docs/CATALOG_FORMAT.md](docs/CATALOG_FORMAT.md) – `catalog.json` fields and validation
- [docs/GITHUB_SETUP.md](docs/GITHUB_SETUP.md) – GitHub App, repositories, secrets, first release
- [docs/PREPARE_YOUR_APP.md](docs/PREPARE_YOUR_APP.md) – publishing guide (same as the in-app guide)
- [docs/SECURITY_MODEL.md](docs/SECURITY_MODEL.md) – threat model and design decisions
- [SECURITY.md](SECURITY.md) · [PRIVACY.md](PRIVACY.md) · [CONTRIBUTING.md](CONTRIBUTING.md)
