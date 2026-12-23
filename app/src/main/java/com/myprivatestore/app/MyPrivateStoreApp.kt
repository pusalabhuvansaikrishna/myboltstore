package com.myprivatestore.app

import android.app.Application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MyPrivateStoreApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.updateNotifier.ensureChannel()
        // Remove interrupted downloads and verified APKs older than the retention period.
        // Safe here because no download can be running before the process has started.
        container.appScope.launch(Dispatchers.IO) { container.apkStorage.cleanupStale() }
    }
}
