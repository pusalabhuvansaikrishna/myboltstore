# Security Policy

## Never share real secrets

**Never include a real GitHub token, OAuth client secret, keystore, keystore password or signing key in an
issue, pull request, log, screenshot, test or commit.** Use obviously fake placeholders such as
`github_pat_EXAMPLE_NOT_REAL`. If you paste a real secret by mistake, revoke/rotate it immediately – deleting the
message is not enough.

Bolt Store needs **no client secret** and **no private key** of the GitHub App. If you generated them, delete them
in the GitHub App settings.

## Reporting a vulnerability

Report security issues privately (GitHub "Report a vulnerability" / private security advisory) rather than in a
public issue. Include steps to reproduce, affected versions and impact. Do not include real credentials.

## Revoking access

- **Sign in with GitHub (device flow):** GitHub → Settings → Applications → **Authorized GitHub Apps** → Revoke.
  Then in Bolt Store **Settings → Sign out** (removes the session, its Keystore key and all data cached for it).
- **Personal access token:** GitHub → Settings → Developer settings → Fine-grained tokens → Delete; then sign out.
- **Stop a repository from being readable:** GitHub → Settings → Applications → Installed GitHub Apps →
  Configure → remove the repository.
- Review the repository's releases and Actions runs for unexpected changes.

If a token was committed to git, revoke it first, then remove it from history.

## Recommended permissions

- GitHub App: **Repository → Contents: Read-only** (+ Metadata read-only, automatic), installed only on the
  repositories the store should read. No webhooks, no other permissions, no client secret.
- PAT alternative: fine-grained, only selected repositories, **Contents: Read-only**, finite expiration.
- Never use a classic token or an OAuth App with `repo` scope on phones: it can read **and write** every private
  repository.
- CI publishes with the workflow's own `GITHUB_TOKEN` (`contents: write`, same repository only).

## What Bolt Store protects – and what it cannot

| Protection | Limit |
|---|---|
| No credentials are compiled into the APK; sign-in uses GitHub's device flow (no password typed into the app). | Anyone with the device unlocked can use the store with the signed-in account. |
| The session is encrypted at rest with an AES-256-GCM key in **Android Keystore**; backups and device transfers are excluded. | **Bolt Store cannot protect secrets on a rooted or compromised device.** |
| Tokens are only sent to `https://api.github.com` (and to github.com's OAuth endpoints during sign-in/refresh); a guard blocks credentialed requests elsewhere; asset redirects are fetched without credentials. | TLS relies on the system trust store; no certificate pinning. |
| Data cached for an account is separated per account and deleted on sign-out, switch or expiry. | Cached public metadata is not encrypted (app-private storage). |
| Tokens are never logged; errors use fixed strings; `FLAG_SECURE` on the token screen. | Third-party keyboards see what you type; use a trusted keyboard. |

## APK trust

- **GitHub hosting alone does not prove that an APK is safe.** Anyone who can push a tag to an app repository can
  publish a release.
- **Hash verification proves integrity, not trustworthiness.**
- **Android signing protects update identity.** Once installed, Android only accepts updates from the same key.
  Bolt Store checks this (and downgrades, package name, minSdk, optional certificate pin) before opening the
  installer. The first installation establishes trust in the signer – install only from publishers you trust.
- Keep signing keys only in GitHub Actions secrets plus a secure offline backup. Losing a key prevents updates;
  leaking it allows malicious updates.
