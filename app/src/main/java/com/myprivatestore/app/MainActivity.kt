package com.myprivatestore.app

import android.content.Intent
import android.os.Bundle
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.myprivatestore.app.ui.AppRoot
import com.myprivatestore.app.ui.MainViewModel
import com.myprivatestore.app.ui.theme.MyPrivateStoreTheme

class MainActivity : ComponentActivity() {

    private val container: AppContainer get() = (application as MyPrivateStoreApp).container

    private val mainViewModel: MainViewModel by viewModels {
        viewModelFactory { initializer { MainViewModel(container) } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The UI is always black, so system bar icons must always be light.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            MyPrivateStoreTheme {
                AppRoot(container = container, mainViewModel = mainViewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val appId = intent?.getStringExtra(EXTRA_APP_ID) ?: return
        // Only a lookup key; validated against the catalog before anything is shown.
        if (appId.length in 1..100) mainViewModel.openApp(appId)
        intent.removeExtra(EXTRA_APP_ID)
    }

    companion object {
        const val EXTRA_APP_ID = "com.myprivatestore.app.extra.APP_ID"
    }
}
