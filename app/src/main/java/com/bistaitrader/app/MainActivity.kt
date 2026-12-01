package com.bistaitrader.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.bistaitrader.app.background.SessionWatchService
import com.bistaitrader.app.ui.AppRoot
import com.bistaitrader.app.ui.theme.BistTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as BistApp).container
        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent { BistTheme(darkTheme = true) { AppRoot(container) } }
    }

    override fun onStart() {
        super.onStart()
        // The 1-minute watcher may only be started from the foreground; resume it during the session.
        val c = (application as BistApp).container
        lifecycleScope.launch { SessionWatchService.startIfInSession(this@MainActivity, c.settings.current()) }
    }
}
