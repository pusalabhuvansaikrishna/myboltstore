# Privacy

Bolt Store does not include analytics, advertising, crash-reporting or tracking SDKs, and does not use Firebase.

## Network traffic

The app talks only to GitHub, and only for operations you request or enable:

| Request | Purpose | When |
|---|---|---|
| `POST https://github.com/login/device/code`, `POST https://github.com/login/oauth/access_token` | Sign in with GitHub (device flow) and refresh the session | Sign-in; shortly before the 8-hour token expires |
| `GET https://api.github.com/user` | Show which account is signed in | After sign-in |
| `GET https://api.github.com/repos/{owner}/{repo}/contents/{catalogPath}` | Read the catalog (ETag conditional request) | Start, Refresh, optional periodic check |
| `GET https://api.github.com/repos/{owner}/{repo}` | Diagnose "catalog missing" vs "no access" | Only after a 404 on the catalog |
| `GET https://api.github.com/repos/{owner}/{repo}/releases` | Latest release of each app in the catalog | Refresh (reused for 15 minutes), before a download |
| `GET https://api.github.com/repos/{owner}/{repo}/contents/{iconPath}` or an allow-listed GitHub icon URL | App icons (cached on device) | Store list |
| `GET https://api.github.com/repos/{owner}/{repo}/releases/assets/{id}` and GitHub's signed storage redirect | Download the APK | When you tap Install/Update |

Private repositories are only queried while you are signed in. GitHub receives your token (if signed in), your IP
address and the user agent `BoltStore`, as with any GitHub API client; GitHub's privacy statement applies. Nothing
is sent to the developers of Bolt Store or to any other party.

## Data stored on the device

| Data | Where | Protection / lifetime |
|---|---|---|
| GitHub session (tokens, login, user id) | App-private SharedPreferences (ciphertext only) | AES-256-GCM, Android Keystore key, excluded from backup; deleted on sign-out/expiry |
| Catalog source, preferences, learned package names | App-private SharedPreferences | Excluded from backup; removed by **Sign out and remove all Bolt Store data** |
| Last catalog and release data + ETags | App-private no-backup storage, **separate per account** | Account data deleted on sign-out, switch or expiry |
| App icons | App cache (≤ 8 MB, 7 days) | Deleted on sign-out or **Clear cache** |
| Downloaded APKs | App storage `apks/` | Deleted after confirmed install, after 24 h, on demand, or on sign-out |

The app queries PackageManager only for the package names in the catalog (to show installed versions). It does not
request `QUERY_ALL_PACKAGES` and does not upload any information about installed apps.

## Notifications

Update notifications are off by default. When enabled they are generic ("App updates are available") unless you turn
on **Detailed notifications**; the lock-screen version is always generic. Repository names are never shown.

## Removing your data

**Settings → Sign out** removes the session, its Keystore key and everything cached for that account.
**Settings → Reset everything** additionally removes settings, all caches, downloads and scheduled checks.
Uninstalling removes everything. To revoke access on GitHub's side: Settings → Applications → Authorized GitHub Apps.
