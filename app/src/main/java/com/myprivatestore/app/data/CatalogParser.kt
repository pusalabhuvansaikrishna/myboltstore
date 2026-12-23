package com.myprivatestore.app.data

import com.myprivatestore.app.model.CatalogApp
import com.myprivatestore.app.model.CatalogAppDto
import com.myprivatestore.app.model.InvalidCatalogEntry
import com.myprivatestore.app.model.RepoRef
import com.myprivatestore.app.model.StoreCatalogDto
import com.myprivatestore.app.model.ValidatedCatalog
import com.myprivatestore.app.model.Visibility
import com.myprivatestore.app.network.GitHubError
import com.myprivatestore.app.network.GitHubIconPolicy
import com.myprivatestore.app.security.InputValidation
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.regex.PatternSyntaxException

/**
 * Parses and validates the catalog manifest (`catalog.json`, schemaVersion 2).
 *
 * The catalog only registers application repositories (owner/repo + display data). Versions,
 * APKs and release notes come from each repository's GitHub Releases, so publishing a new
 * version never requires editing the catalog.
 *
 * Whole-catalog problems throw a [GitHubError] subtype. Problems with a single app only reject
 * that app and are reported in [ValidatedCatalog.invalidEntries].
 *
 * The catalog cannot make the app contact arbitrary hosts: repositories are addressed through the
 * GitHub API, icons either through the Contents API or from allowlisted GitHub content hosts.
 */
object CatalogParser {

    const val SUPPORTED_SCHEMA_VERSION = 2
    const val DEFAULT_STORE_NAME = "Bolt Store"
    const val DEFAULT_CATEGORY = "Apps"
    const val DEFAULT_ORDER = 1000
    const val MAX_CATALOG_BYTES = 2L * 1024 * 1024
    const val MAX_APPS = 500

    private const val MAX_NAME = 100
    private const val MAX_DESCRIPTION = 4_000
    private const val MAX_STORE_NAME = 60
    private const val MAX_CATEGORY = 40
    private const val MAX_PATTERN = 200
    private const val MAX_PATH = 255

    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = false
        coerceInputValues = false
        explicitNulls = false
    }

    private val ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,99}$")
    private val PACKAGE_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val PATH_SEGMENT_REGEX = Regex("^[A-Za-z0-9._-]+$")

    fun parse(bytes: ByteArray): ValidatedCatalog {
        if (bytes.size > MAX_CATALOG_BYTES) {
            throw GitHubError.MalformedCatalog("the catalog file is larger than 2 MB.")
        }
        return parse(bytes.toString(Charsets.UTF_8))
    }

    fun parse(text: String): ValidatedCatalog {
        val dto = try {
            json.decodeFromString(StoreCatalogDto.serializer(), text)
        } catch (_: SerializationException) {
            throw GitHubError.MalformedCatalog("it is not valid JSON or has fields with the wrong type.")
        } catch (_: IllegalArgumentException) {
            throw GitHubError.MalformedCatalog("it is not valid JSON.")
        }

        val schemaVersion = dto.schemaVersion
            ?: throw GitHubError.MalformedCatalog("\"schemaVersion\" is missing.")
        if (schemaVersion == 1) {
            throw GitHubError.MalformedCatalog(
                "schemaVersion 1 (store.json with pinned releases) is no longer supported. Publish a schemaVersion 2 catalog.json that lists app repositories (see docs/CATALOG_FORMAT.md)."
            )
        }
        if (schemaVersion != SUPPORTED_SCHEMA_VERSION) {
            throw GitHubError.UnsupportedSchema(schemaVersion, SUPPORTED_SCHEMA_VERSION)
        }
        val rawApps = dto.apps ?: throw GitHubError.MalformedCatalog("the \"apps\" array is missing.")
        if (rawApps.size > MAX_APPS) throw GitHubError.MalformedCatalog("it lists more than $MAX_APPS apps.")

        val warnings = mutableListOf<String>()
        val storeName = dto.storeName?.trim()?.takeIf { it.isNotEmpty() }?.let {
            if (it.length > MAX_STORE_NAME || it.any(Char::isISOControl)) {
                warnings += "storeName is too long or contains control characters; using default."
                null
            } else it
        } ?: DEFAULT_STORE_NAME

        val updatedAt = dto.updatedAt?.trim()?.takeIf { it.isNotEmpty() }?.let {
            try {
                Instant.parse(it); it
            } catch (_: DateTimeParseException) {
                warnings += "updatedAt is not an ISO-8601 UTC timestamp and was ignored."
                null
            }
        }

        val candidates = mutableListOf<Pair<Int, CatalogApp>>()
        val invalid = mutableListOf<InvalidCatalogEntry>()
        rawApps.forEachIndexed { index, element ->
            when (val result = validateEntry(index, element)) {
                is EntryResult.Valid -> candidates += index to result.app
                is EntryResult.Invalid -> invalid += result.entry
            }
        }

        // ids and declared package names must be unique; every duplicate is rejected because the
        // intended entry is ambiguous.
        val dupIds = candidates.groupBy { it.second.id.lowercase() }.filterValues { it.size > 1 }.keys
        val dupPackages = candidates.mapNotNull { it.second.packageName }.groupBy { it }.filterValues { it.size > 1 }.keys
        val apps = mutableListOf<CatalogApp>()
        for ((index, app) in candidates) {
            val reasons = buildList {
                if (app.id.lowercase() in dupIds) add("Duplicate id \"${app.id}\".")
                if (app.packageName != null && app.packageName in dupPackages) add("Duplicate packageName \"${app.packageName}\".")
            }
            if (reasons.isEmpty()) apps += app else invalid += InvalidCatalogEntry(index, app.id, reasons)
        }

        return ValidatedCatalog(
            schemaVersion = schemaVersion,
            storeName = storeName,
            updatedAt = updatedAt,
            apps = apps.sortedWith(compareBy<CatalogApp> { it.order }.thenBy { it.name.lowercase() }),
            invalidEntries = invalid.sortedBy { it.index },
            warnings = warnings,
        )
    }

    private sealed interface EntryResult {
        data class Valid(val app: CatalogApp) : EntryResult
        data class Invalid(val entry: InvalidCatalogEntry) : EntryResult
    }

    private fun safeLabel(index: Int, element: JsonElement): String {
        val id = ((element as? JsonObject)?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content
        return if (id != null && ID_REGEX.matches(id)) id else "entry #${index + 1}"
    }

    private fun validateEntry(index: Int, element: JsonElement): EntryResult {
        val label = safeLabel(index, element)
        if (element !is JsonObject) {
            return EntryResult.Invalid(InvalidCatalogEntry(index, label, listOf("Entry is not a JSON object.")))
        }
        val dto = try {
            json.decodeFromJsonElement(CatalogAppDto.serializer(), element)
        } catch (_: SerializationException) {
            return EntryResult.Invalid(InvalidCatalogEntry(index, label, listOf("One or more fields have the wrong type.")))
        } catch (_: IllegalArgumentException) {
            return EntryResult.Invalid(InvalidCatalogEntry(index, label, listOf("One or more fields have the wrong type.")))
        }
        val reasons = validateFields(dto)
        if (reasons.isNotEmpty()) return EntryResult.Invalid(InvalidCatalogEntry(index, label, reasons))

        return EntryResult.Valid(
            CatalogApp(
                id = dto.id!!.trim(),
                name = dto.name!!.trim(),
                description = dto.description?.trim().orEmpty(),
                repository = RepoRef(dto.owner!!.trim(), dto.repo!!.trim()),
                packageName = dto.packageName?.trim()?.takeIf { it.isNotEmpty() },
                category = dto.category?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_CATEGORY,
                iconPath = dto.iconPath?.trim()?.takeIf { it.isNotEmpty() },
                iconUrl = dto.iconUrl?.trim()?.takeIf { it.isNotEmpty() },
                visibility = parseVisibility(dto.visibility)!!,
                order = dto.order ?: DEFAULT_ORDER,
                includePrereleases = dto.includePrereleases ?: false,
                apkAssetPattern = dto.apkAssetPattern?.trim()?.takeIf { it.isNotEmpty() },
                signingCertificateSha256 = dto.signingCertificateSha256?.let(::normalizeCertDigest),
            )
        )
    }

    private fun parseVisibility(value: String?): Visibility? = when (value?.trim()?.lowercase()) {
        null, "", "public" -> Visibility.PUBLIC
        "private" -> Visibility.PRIVATE
        "hidden" -> Visibility.HIDDEN
        else -> null
    }

    /** Accepts `AB:CD:…` (keytool style) or plain hex; returns lower-case hex. */
    fun normalizeCertDigest(value: String): String = value.trim().replace(":", "").lowercase()

    /** Returns a list of human-readable problems; empty when the entry is valid. */
    fun validateFields(dto: CatalogAppDto): List<String> = buildList {
        val id = dto.id?.trim()
        when {
            id.isNullOrEmpty() -> add("\"id\" is required.")
            !ID_REGEX.matches(id) -> add("\"id\" may only contain letters, digits, '.', '_' and '-' (max 100).")
        }
        val name = dto.name?.trim()
        when {
            name.isNullOrEmpty() -> add("\"name\" is required.")
            name.length > MAX_NAME || name.any(Char::isISOControl) -> add("\"name\" is too long or has control characters.")
        }
        if ((dto.description?.length ?: 0) > MAX_DESCRIPTION) add("\"description\" is longer than $MAX_DESCRIPTION characters.")

        val owner = dto.owner?.trim()
        when {
            owner.isNullOrEmpty() -> add("\"owner\" (GitHub user or organization) is required.")
            InputValidation.ownerError(owner) != null -> add("\"owner\" is not a valid GitHub user or organization name.")
        }
        val repo = dto.repo?.trim()
        when {
            repo.isNullOrEmpty() -> add("\"repo\" (repository name) is required.")
            InputValidation.repoError(repo) != null -> add("\"repo\" is not a valid repository name.")
        }
        dto.packageName?.trim()?.takeIf { it.isNotEmpty() }?.let {
            if (!isValidPackageName(it)) add("\"packageName\" is not a valid Android package name.")
        }
        dto.category?.trim()?.let {
            if (it.length > MAX_CATEGORY || it.any(Char::isISOControl)) add("\"category\" is too long or has control characters.")
        }
        dto.iconPath?.trim()?.takeIf { it.isNotEmpty() }?.let {
            if (!isValidRepoPath(it)) add("\"iconPath\" must be a relative path inside the catalog repository (no URLs or '..').")
        }
        dto.iconUrl?.trim()?.takeIf { it.isNotEmpty() }?.let {
            if (!isAllowedIconUrl(it)) add("\"iconUrl\" must be an https URL on a GitHub content host (e.g. raw.githubusercontent.com).")
        }
        if (parseVisibility(dto.visibility) == null) add("\"visibility\" must be \"public\", \"private\" or \"hidden\".")
        dto.order?.let { if (it !in -100_000..100_000) add("\"order\" is out of range.") }
        dto.apkAssetPattern?.trim()?.takeIf { it.isNotEmpty() }?.let {
            if (it.length > MAX_PATTERN) add("\"apkAssetPattern\" is too long.")
            else try {
                Regex(it)
            } catch (_: PatternSyntaxException) {
                add("\"apkAssetPattern\" is not a valid regular expression.")
            }
        }
        dto.signingCertificateSha256?.let {
            if (!SHA256_REGEX.matches(normalizeCertDigest(it))) add("\"signingCertificateSha256\" must be a SHA-256 fingerprint (64 hex characters, colons allowed).")
        }
    }

    fun isValidSha256(value: String): Boolean = SHA256_REGEX.matches(value)

    fun isValidPackageName(value: String): Boolean = value.length <= 255 && PACKAGE_REGEX.matches(value)

    fun isAllowedIconUrl(value: String): Boolean {
        val url = value.toHttpUrlOrNull() ?: return false
        return GitHubIconPolicy.isAllowedDownloadTarget(url)
    }

    /** A repository-relative path such as `icons/app.png`. Rejects URLs, absolute paths and traversal. */
    fun isValidRepoPath(path: String): Boolean {
        if (path.isEmpty() || path.length > MAX_PATH || path.startsWith("/") || path.contains("://") || path.contains('\\')) return false
        val segments = path.split('/')
        return segments.all { it.isNotEmpty() && it != "." && it != ".." && PATH_SEGMENT_REGEX.matches(it) }
    }
}
