package com.myprivatestore.app.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * Wire model of the catalog manifest (`catalog.json`, schemaVersion 2). The catalog only
 * *registers* application repositories; versions, APKs and release notes are discovered from
 * each repository's GitHub Releases.
 *
 * Every field is nullable so the validator, not the deserializer, decides what is acceptable.
 * `apps` is kept as raw [JsonElement]s so one malformed entry does not hide the others.
 */
@Serializable
data class StoreCatalogDto(
    val schemaVersion: Int? = null,
    val storeName: String? = null,
    val updatedAt: String? = null,
    val apps: List<JsonElement>? = null,
)

/** Wire model of a single entry inside `apps`. */
@Serializable
data class CatalogAppDto(
    val id: String? = null,
    val name: String? = null,
    val description: String? = null,
    val owner: String? = null,
    val repo: String? = null,
    val packageName: String? = null,
    val category: String? = null,
    val iconPath: String? = null,
    val iconUrl: String? = null,
    val visibility: String? = null,
    val order: Int? = null,
    val includePrereleases: Boolean? = null,
    val apkAssetPattern: String? = null,
    val signingCertificateSha256: String? = null,
)

/**
 * PUBLIC: shown to everyone. PRIVATE: shown only when signed in (the repository is private).
 * HIDDEN: registered but not shown (e.g. temporarily withdrawn).
 */
enum class Visibility { PUBLIC, PRIVATE, HIDDEN }

/** A catalog entry that passed validation. All values are safe to use. */
data class CatalogApp(
    val id: String,
    val name: String,
    val description: String,
    val repository: RepoRef,
    /** Expected Android applicationId; verified against the APK when present. */
    val packageName: String?,
    val category: String,
    /** Repository-relative icon path inside the catalog repository. */
    val iconPath: String?,
    /** HTTPS icon URL on an allowlisted GitHub host. */
    val iconUrl: String?,
    val visibility: Visibility,
    val order: Int,
    val includePrereleases: Boolean,
    /** Optional regex that the APK asset name must fully match. */
    val apkAssetPattern: String?,
    /** Optional pin: lower-case SHA-256 of the publisher's signing certificate. */
    val signingCertificateSha256: String?,
)

/** An entry that was rejected. [label] is a safe identifier for display (id or index). */
data class InvalidCatalogEntry(
    val index: Int,
    val label: String,
    val reasons: List<String>,
)

/** A catalog whose header is valid. Individual apps may still have been rejected. */
data class ValidatedCatalog(
    val schemaVersion: Int,
    val storeName: String,
    val updatedAt: String?,
    val apps: List<CatalogApp>,
    val invalidEntries: List<InvalidCatalogEntry>,
    val warnings: List<String>,
) {
    val isPartial: Boolean get() = invalidEntries.isNotEmpty()
    val isEmpty: Boolean get() = apps.isEmpty()
}
