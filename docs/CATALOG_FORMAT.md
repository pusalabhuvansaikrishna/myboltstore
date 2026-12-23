# catalog.json – catalog format (schemaVersion 2)

The catalog **registers app repositories**. It contains no versions, hashes or file names – those come from
each repository's latest GitHub Release, so publishing a new version never requires editing the catalog.

Location: `bolt.catalogRepo` / `bolt.catalogPath` at build time (default `catalog.json` at the root of the
Bolt Store repository's default branch), changeable on the phone under **Settings → Catalog**.
JSON schema: [`catalog.schema.json`](../catalog.schema.json). The committed catalog is validated by the unit
test `ShippedCatalogTest`.

## Top level

| Field | Required | Meaning |
|---|---|---|
| `schemaVersion` | yes | Must be `2`. (`1` = old `store.json` format with pinned releases; rejected with a migration message.) |
| `storeName` | no | Title shown in the app (≤ 60 chars). Default "Bolt Store". |
| `updatedAt` | no | Informational timestamp. |
| `apps` | yes | Array of entries (≤ 500). |

## App entry

| Field | Required | Meaning |
|---|---|---|
| `id` | yes | Stable id, `[A-Za-z0-9][A-Za-z0-9._-]{0,99}`, unique (case-insensitive). Used for local files and learned data – never reuse it for another app. |
| `name` | yes | Display name (≤ 100). |
| `description` | no | Shown in list and details (≤ 4000). |
| `owner` | yes | GitHub user/organization of the app repository. |
| `repo` | yes | Repository name (no `.git`). |
| `packageName` | recommended | Expected `applicationId`. Lets Bolt Store detect the installed version before the first download, and every APK is rejected if its package differs. Unique across the catalog. |
| `category` | no | Category filter chip (≤ 40). Default "Apps". |
| `iconPath` | no | Relative path of an icon (PNG/JPEG/WebP, ≤ 512 KB) **in the catalog repository**, e.g. `icons/geox.png`. No `..`, no URLs. |
| `iconUrl` | no | Alternative: `https://` URL on raw.githubusercontent.com, github.com, avatars.githubusercontent.com or user-images.githubusercontent.com. Fetched without credentials. |
| `visibility` | no | `public` (default) · `private` – only shown and queried when signed in; use it for private repositories · `hidden` – ignored. |
| `order` | no | Ascending sort key (default 1000), then name. |
| `includePrereleases` | no | Also consider releases marked *pre-release*. Drafts are never used. Default `false`. |
| `apkAssetPattern` | no | Regex the APK asset name must fully match (for releases with several APKs). |
| `signingCertificateSha256` | no | Pin of the signing certificate SHA-256 (`apksigner verify --print-certs`; colons allowed). APKs signed by another key are rejected even on first install. |

Unknown fields are ignored (forward compatibility).

## Example

```json
{
  "schemaVersion": 2,
  "storeName": "Bolt Store",
  "apps": [
    {
      "id": "geox",
      "name": "GeoX",
      "description": "Mock-location tool.",
      "owner": "my-user",
      "repo": "GPSMock",
      "packageName": "com.gpsmock.app",
      "category": "Tools",
      "iconPath": "icons/geox.png",
      "visibility": "private",
      "order": 10
    }
  ]
}
```

## Validation behaviour

- The catalog is rejected as a whole only if it is not JSON, too large (> 2 MB), has the wrong `schemaVersion` or no `apps` array.
- An invalid entry (bad owner, duplicate id/package, invalid regex, …) is **skipped**; the others are shown with a
  "some entries were skipped" banner and per-entry reasons.
- If the catalog cannot be refreshed, the last valid copy is shown (cached per account).

## How the release is chosen

1. `GET /repos/{owner}/{repo}/releases?per_page=15` (newest first, ETag-cached for 15 minutes unless you refresh).
2. Drafts are skipped; pre-releases unless `includePrereleases`.
3. The first release (by publish date) with a usable APK wins. APK selection: the asset named in the release
   metadata marker → `apkAssetPattern` → assets not named `debug`/`unsigned` → an asset matching the device ABI →
   a universal APK. Non-`.apk` assets are ignored.
4. Version: `versionName`/`versionCode`/`minSdk`/`packageName` from the marker
   `<!-- boltstore {...} -->` in the release body (written by the workflow); otherwise the version name is derived
   from the tag (`v1.2.0` → `1.2.0`) and compared with the installed versionName.
5. Integrity: GitHub's server-computed asset `digest` (SHA-256) and/or the marker's `sha256`; if both exist they must agree.

## Checks performed on download

Size → SHA-256 → APK parses → package name (catalog / marker) → versionCode (marker) → minSdk vs device →
APK is signed → certificate pin (if set) → same signer as the installed app → not a downgrade.
Only then is Android's installer opened, and the user confirms the installation.
