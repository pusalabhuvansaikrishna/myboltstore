package com.myprivatestore.app.update

import android.content.Context
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.myprivatestore.app.MyPrivateStoreApp
import com.myprivatestore.app.model.AppStatus
import com.myprivatestore.app.model.InstalledState
import com.myprivatestore.app.model.StatusMapper
import com.myprivatestore.app.model.StoreApp
import com.myprivatestore.app.network.GitHubError
import com.myprivatestore.app.repository.CatalogState
import java.util.concurrent.TimeUnit

/**
 * Periodic update check. It refreshes the catalog and the latest GitHub release of each app (all
 * conditional requests, so unchanged data costs little quota) and never downloads APKs.
 */
class UpdateCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as MyPrivateStoreApp).container
        container.ensureSessionLoaded()
        val settings = container.settingsStore.settings.value
        if (!settings.updateChecksEnabled) return Result.success()

        return when (val state = container.storeRepository.refresh(force = true)) {
            is CatalogState.Loaded -> {
                if (state.refreshError?.kind == GitHubError.Kind.NETWORK) return Result.retry()
                val updates = findUpdates(state.apps) { container.packageReader.installedState(it) }
                val signature = updates.sortedBy { it.id }.joinToString(",") { "${it.id}:${it.release?.tag}" }
                if (updates.isEmpty()) {
                    container.settingsStore.lastNotifiedUpdates = null
                } else if (signature != container.settingsStore.lastNotifiedUpdates) {
                    container.updateNotifier.notifyUpdates(updates, settings.detailedNotifications)
                    container.settingsStore.lastNotifiedUpdates = signature
                }
                Result.success()
            }
            is CatalogState.Failed -> if (state.error.kind == GitHubError.Kind.NETWORK) Result.retry() else Result.success()
            else -> Result.success()
        }
    }

    companion object {
        /** Installed apps whose latest release is newer than the installed version. */
        fun findUpdates(apps: List<StoreApp>, installed: (String) -> InstalledState): List<StoreApp> =
            apps.filter { app ->
                val pkg = app.packageName ?: return@filter false
                StatusMapper.baseStatus(app, installed(pkg), Build.VERSION.SDK_INT) == AppStatus.UPDATE
            }
    }
}

object UpdateScheduler {
    private const val WORK_NAME = "catalog_update_check"

    fun schedule(context: Context, intervalHours: Int) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(intervalHours.toLong(), TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }
}
