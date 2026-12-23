# Security model

## Assets

1. The user's **GitHub session** (device-flow user token + refresh token, or a fine-grained PAT): read access to
   the repositories the GitHub App is installed on.
2. **Integrity of installed apps** (the right APK, from the right signer, not downgraded).
3. **Privacy** of private repositories (names, descriptions, release notes) – including towards other accounts on
   the same phone.
4. **Signing keys** of every distributed app (only in GitHub Actions secrets).

## Trust boundaries

```
 User ──(enters code on github.com)──▶ GitHub ──device flow──▶ Bolt Store
 Bolt Store ──HTTPS + Bearer (only if signed in)──▶ api.github.com   (catalog, releases, assets)
       │                                                  │ 302 (signed URL)
       │◀──────────────HTTPS, no credentials───── GitHub asset storage
       └──content:// (temporary grant)──▶ Android package installer ──▶ PackageManager

 App repository ──tag v*──▶ GitHub Actions (GITHUB_TOKEN, SIGNING_* secrets) ──▶ GitHub Release
```

- Transport: TLS to GitHub hosts only (system CAs, user CAs not trusted, cleartext disabled).
- `catalog.json` decides **which repositories** are shown. Each app repository's releases decide **what is installed**.
- Android's package installer is the final authority on signatures and installation.

## Decisions

| Decision | Reason |
|---|---|
| OAuth **device flow** with a **GitHub App**; only the public Client ID is built in | No client secret can leak from the APK; GitHub explicitly allows refreshing device-flow tokens without a secret. The App's permission is limited to Contents: Read-only on the repositories it is installed on. |
| No embedded tokens; PAT only as an optional manual alternative | Credentials in an APK are extractable by anyone who has the APK. |
| Expiring tokens (8 h) refreshed 5 min before expiry; if refresh is impossible the session ends with a notice | Limits the value of a stolen access token; expired sessions never silently fall back to stale private data. |
| Session = AES-256-GCM ciphertext (Android Keystore key) in private prefs; backups/device-transfer excluded | Non-exportable key; restored ciphertext would be useless. On decryption failure the session and key are deleted. |
| **Per-account cache scopes** (`anon`, `u<userId>`) | Catalog/release data fetched with an account is never shown to another account or to signed-out use. Sign-out, account switch and session expiry delete that scope, downloaded APKs, icons and notifications. |
| `private` catalog entries are neither requested nor shown while signed out | Private repository names/notes never reach a signed-out session (a hint shows only how many are hidden). |
| Tokens never in UI, saved state, logs, URLs or exceptions | Masked `toString()`, no `SavedStateHandle`, fixed error strings, debug log redacts `Authorization`, no HTTP logger in release. `FLAG_SECURE` on the token screen. |
| `CredentialHostGuard` | Any request with `Authorization` to an origin other than `https://api.github.com` fails closed. |
| No automatic redirects | API redirects are re-validated; asset and icon redirects must be HTTPS to allow-listed GitHub hosts and are fetched without credentials. |
| Catalog only names repositories; icons are repo paths or allow-listed GitHub URLs | Metadata cannot steer traffic to arbitrary hosts. |
| Release/APK selection by rules, never "first asset" | Debug/unsigned assets, drafts and (by default) pre-releases are skipped. |
| SHA-256 from GitHub's server-computed asset `digest` and/or the release marker; conflict = reject | Detects corrupted or swapped files. |
| Archive parse before install: package, versionCode, minSdk, signer lineage vs installed app, optional certificate pin, no downgrade | Mismatches are rejected before the installer; Android still enforces signatures. |
| Resumable downloads re-hash the existing prefix | A resumed file is verified as a whole. |
| FileProvider limited to the app's APK directory, temporary read grant | No `file://` exposure, no storage permission. |
| `REQUEST_INSTALL_PACKAGES`, no silent install, guided "Install unknown apps" | Legitimate sideloading through the user-confirmed system installer. |
| CI signs with secrets decoded to the runner temp dir, passwords via `env:` | Secrets never on command lines/logs; refuses debug-signed or debuggable builds; publishes only with `GITHUB_TOKEN` of the same repo. |

## Residual risks

- **Rooted/compromised device**: code running as the app can use the Keystore key and recover the session.
- **Repository compromise**: whoever can push tags to an app repository can publish a release. First installs
  establish trust in the signer; later updates are protected by Android's signature check (and optional pins).
- **Catalog repository compromise**: could point an entry at another repository. Package-name and signature checks
  stop it from *replacing* an installed app; a new app would still need the user's confirmation.
- **Publisher key compromise**: a stolen signing key allows valid-looking malicious updates.
- **Unlocked device access**: anyone using the unlocked phone can use the store with the signed-in account.
- **Cached metadata** is unencrypted in app-private, no-backup storage (no credentials).
- **Package visibility**: apps without launcher activities may appear "not installed" (display only).
- **Deprecated install intent**: `ACTION_INSTALL_PACKAGE` still works; an `ACTION_VIEW` fallback exists.
