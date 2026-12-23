# GitHub setup

Nothing in this guide requires committing a secret. The only value compiled into Bolt Store is the GitHub
App's **Client ID**, which is public by design.

## 1. Bolt Store repository (catalog + self-updates)

1. Create a repository for this project (e.g. `my-user/myprivatestore`) and push it.
   - **Public** (recommended): the catalog, icons and Bolt Store releases can be read without signing in. It
     contains no secrets. Private app repositories stay private.
   - **Private**: every phone must sign in before anything is shown.
2. Make sure `bolt.catalogRepo` in `gradle.properties` is `my-user/myprivatestore` (or set the repository
   variable `BOLT_CATALOG_REPO`).
3. `catalog.json` lives at the root of the default branch.

## 2. GitHub App for "Sign in with GitHub"

Why a GitHub App and not a classic OAuth App: a GitHub App can be limited to **Contents: Read-only** on exactly
the repositories it is installed on, and its device-flow tokens expire (8 h, refreshed without a client secret).
An OAuth App would need the `repo` scope = read **and write** access to all private repositories.

1. GitHub → **Settings → Developer settings → GitHub Apps → New GitHub App**.
2. Name: e.g. "Bolt Store (my-user)". Homepage URL: your repository URL. Callback URL: not needed.
3. **Enable Device Flow**: ✔.
4. **Webhook → Active**: ✘ (uncheck).
5. **Repository permissions → Contents: Read-only**. (Metadata: Read-only is added automatically.) Nothing else.
   No account/organization permissions.
6. **Where can this app be installed**: "Only on this account".
7. Create it. Keep **Expire user authorization tokens** enabled (default).
8. Copy the **Client ID** (starts with `Iv…`) → `bolt.githubClientId=` in `gradle.properties`, or the repository
   variable `BOLT_GITHUB_CLIENT_ID` for CI builds. **Do not generate or use a client secret or private key** –
   Bolt Store does not need them.
9. **Install App** → your account → *Only select repositories* → select the private app repositories
   (GPSMock, CallRecorder, …) and the catalog repository if it is private.

A signed-in user sees a private app only if the GitHub App is installed on its repository **and** the user can read
that repository. Revoke at any time: GitHub → Settings → Applications → Authorized GitHub Apps.

### Alternative: personal access token

Bolt Store also accepts a **fine-grained PAT** (Settings → Developer settings → Fine-grained tokens) with
*Only select repositories* and **Contents: Read-only**. Use a finite expiry. It is entered on the phone, never
built into the app.

## 3. Per app repository: signing secrets and workflow

1. Create a release keystore **once per app** and back it up (password manager + offline copy). Losing it
   means existing installs can never be updated.
   ```bash
   keytool -genkeypair -v -keystore release.jks -keyalg RSA -keysize 4096 -validity 10000 -alias release
   base64 -w0 release.jks        # macOS: base64 -i release.jks | tr -d '\n'
   ```
   Windows PowerShell: `[Convert]::ToBase64String([IO.File]::ReadAllBytes("release.jks"))`
2. Repository → **Settings → Secrets and variables → Actions → New repository secret**:
   `SIGNING_KEYSTORE_BASE64`, `SIGNING_KEYSTORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`.
3. Copy [`examples/github-actions/release-apk.yml`](examples/github-actions/release-apk.yml) to
   `.github/workflows/release-apk.yml`. Optional variables: `PROJECT_DIR`, `APP_MODULE`, `JAVA_VERSION`.
4. **Settings → Actions → General → Workflow permissions**: the workflow requests `contents: write` itself; if
   your organization forces read-only tokens, allow read and write.

Never commit `*.jks`, `keystore.properties` or passwords. The keystore only exists decoded in the runner's temp
directory for the signing step.

## 4. First release

```bash
# versionName "1.0" in build.gradle → tag v1.0
git tag v1.0
git push origin v1.0
```

Watch **Actions → Release APK**. On success the release page shows `<repo>-v1.0.apk`, and its notes end with an
invisible `<!-- boltstore … -->` marker. Tap **Refresh** in Bolt Store.

## 5. Rate limits

- Without sign-in: 60 API requests per hour per IP address. One refresh costs 1 request for the catalog plus 1 per
  app; release data is reused for 15 minutes unless you tap Refresh.
- Signed in: 5,000 requests per hour per user, and conditional requests answered with `304 Not Modified`
  (Bolt Store sends ETags) do not count.
- When the limit is hit Bolt Store stops issuing requests, shows saved data and the reset time.
