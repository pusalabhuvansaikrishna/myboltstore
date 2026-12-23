package com.myprivatestore.app.data

import android.content.Context
import androidx.core.content.edit
import com.myprivatestore.app.BuildConfig
import com.myprivatestore.app.model.RepoRef
import com.myprivatestore.app.security.InputValidation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/** Where the catalog manifest lives: a file in a GitHub repository (normally the Bolt Store repo). */
data class CatalogSource(val repo: RepoRef, val path: String) {
    val key: String get() = "${repo.key}/$path"
    override fun toString(): String = "$repo/$path"

    companion object {
        const val DEFAULT_PATH = "catalog.json"

        /** Parses "owner/repo" + path; null when invalid. */
        fun of(ownerRepo: String, path: String): CatalogSource? {
            val parts = ownerRepo.trim().removePrefix("https://github.com/").trimEnd('/').split('/')
            if (parts.size != 2) return null
            val (owner, repo) = parts
            if (InputValidation.ownerError(owner) != null || InputValidation.repoError(repo) != null) return null
            val p = path.trim().ifEmpty { DEFAULT_PATH }
            if (!CatalogParser.isValidRepoPath(p)) return null
            return CatalogSource(RepoRef(owner, repo), p)
        }

        /** Build-time default from gradle properties `bolt.catalogRepo` / `bolt.catalogPath`. */
        val buildDefault: CatalogSource? get() = of(BuildConfig.CATALOG_REPO, BuildConfig.CATALOG_PATH)
    }
}

/** Non-secret user preferences. */
data class UserSettings(
    val updateChecksEnabled: Boolean = false,
    val updateIntervalHours: Int = DEFAULT_INTERVAL_HOURS,
    val detailedNotifications: Boolean = false,
) {
    companion object {
        const val DEFAULT_INTERVAL_HOURS = 24
        /** WorkManager's minimum periodic interval is 15 minutes; we offer battery-friendly choices. */
        val INTERVAL_CHOICES = listOf(6, 12, 24, 72)
    }
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<UserSettings> = _settings.asStateFlow()

    private val _catalogSource = MutableStateFlow(readSource())
    /** Effective catalog source: user override, else the build-time default, else null. */
    val catalogSource: StateFlow<CatalogSource?> = _catalogSource.asStateFlow()

    private fun read() = UserSettings(
        updateChecksEnabled = prefs.getBoolean(KEY_ENABLED, false),
        updateIntervalHours = prefs.getInt(KEY_INTERVAL, UserSettings.DEFAULT_INTERVAL_HOURS)
            .takeIf { it in UserSettings.INTERVAL_CHOICES } ?: UserSettings.DEFAULT_INTERVAL_HOURS,
        detailedNotifications = prefs.getBoolean(KEY_DETAILED, false),
    )

    private fun readSource(): CatalogSource? {
        val repo = prefs.getString(KEY_SOURCE_REPO, null)
        val path = prefs.getString(KEY_SOURCE_PATH, null)
        return (if (repo != null) CatalogSource.of(repo, path ?: CatalogSource.DEFAULT_PATH) else null) ?: CatalogSource.buildDefault
    }

    fun update(transform: (UserSettings) -> UserSettings) {
        val next = transform(_settings.value)
        prefs.edit {
            putBoolean(KEY_ENABLED, next.updateChecksEnabled)
            putInt(KEY_INTERVAL, next.updateIntervalHours)
            putBoolean(KEY_DETAILED, next.detailedNotifications)
        }
        _settings.value = next
    }

    /** True when the user changed the catalog source away from the build default. */
    val isCustomSource: Boolean get() = prefs.contains(KEY_SOURCE_REPO)

    fun setCatalogSource(source: CatalogSource?) {
        prefs.edit {
            if (source == null) {
                remove(KEY_SOURCE_REPO); remove(KEY_SOURCE_PATH)
            } else {
                putString(KEY_SOURCE_REPO, source.repo.toString()); putString(KEY_SOURCE_PATH, source.path)
            }
        }
        _catalogSource.value = readSource()
    }

    /** Whether the first-run welcome (sign in / continue without account) was completed. */
    var onboardingDone: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDED, false)
        set(value) = prefs.edit { putBoolean(KEY_ONBOARDED, value) }

    /** Signature of the last update set we notified about, to avoid repeat notifications. */
    var lastNotifiedUpdates: String?
        get() = prefs.getString(KEY_LAST_NOTIFIED, null)
        set(value) = prefs.edit { putString(KEY_LAST_NOTIFIED, value) }

    // ----------------------------------------------------- package names learned from verified APKs

    private val mapSerializer = MapSerializer(String.serializer(), String.serializer())

    @Synchronized
    fun learnedPackages(): Map<String, String> = try {
        prefs.getString(KEY_PACKAGES, null)?.let { CatalogParser.json.decodeFromString(mapSerializer, it) }.orEmpty()
    } catch (_: Exception) {
        emptyMap()
    }

    /** Remembers which package a catalog app installs, so installation state is known next time. */
    @Synchronized
    fun learnPackage(appKey: String, packageName: String) {
        val current = learnedPackages()
        if (current[appKey] == packageName) return
        val next = (current + (appKey to packageName)).entries.toList().takeLast(MAX_LEARNED).associate { it.key to it.value }
        prefs.edit { putString(KEY_PACKAGES, CatalogParser.json.encodeToString(mapSerializer, next)) }
    }

    fun clear() {
        prefs.edit(commit = true) { clear() }
        _settings.value = UserSettings()
        _catalogSource.value = readSource()
    }

    companion object {
        private const val PREFS = "mps_settings"
        private const val KEY_ENABLED = "update_checks_enabled"
        private const val KEY_INTERVAL = "update_interval_hours"
        private const val KEY_DETAILED = "detailed_notifications"
        private const val KEY_LAST_NOTIFIED = "last_notified_updates"
        private const val KEY_SOURCE_REPO = "catalog_repo"
        private const val KEY_SOURCE_PATH = "catalog_path"
        private const val KEY_ONBOARDED = "onboarding_done"
        private const val KEY_PACKAGES = "learned_packages"
        private const val MAX_LEARNED = 500
    }
}
