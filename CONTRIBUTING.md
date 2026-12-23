# Contributing

Thanks for helping improve Bolt Store. Please keep the app **small, dependency-light and secure**.

## Ground rules

- **Never commit secrets**: no tokens, OAuth client secrets, keystores, passwords, `local.properties`, APK/AAB files. `.gitignore`
  covers the common cases – check `git status` before committing.
- Tests must use **fakes or MockWebServer** and obviously fake tokens (see `TestFixtures.FAKE_TOKEN`).
  Never use a real token in tests, examples or bug reports.
- Do not add analytics, ads, Firebase, WebView, or large libraries (image loaders, DI frameworks, navigation
  libraries) without a strong justification.
- Do not add `QUERY_ALL_PACKAGES`, silent-install, root or accessibility-based installation paths.
- Never place the token in a URL, log, exception message or UI text. Map errors to fixed messages in
  `GitHubError`.
- Do not take download URLs from `catalog.json`. Resolve releases and assets through the GitHub API.

## Development

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug   # Linux/macOS
gradlew.bat testDebugUnitTest lintDebug assembleDebug # Windows
./gradlew connectedDebugAndroidTest                   # with a device/emulator
```

- Business rules (catalog validation, release/APK selection, status mapping, APK validation, error mapping) are pure Kotlin – add
  unit tests for every rule change.
- Network behaviour belongs in `GitHubClientTest` (MockWebServer).
- UI changes should keep content descriptions, font scaling and the black + lime (`#C1E328`) brand theme and its contrast intact; add Compose
  tests for new flows where practical.
- Catalog format changes that are not backwards compatible require a new `schemaVersion`, an update to
  `CatalogParser`, `catalog.schema.json`, `catalog.json`, `docs/CATALOG_FORMAT.md` and the in-app guide.

## Pull requests

- Describe the change and its security impact.
- Include test results (`testDebugUnitTest`, `lintDebug`).
- Keep commits focused; avoid unrelated reformatting.
