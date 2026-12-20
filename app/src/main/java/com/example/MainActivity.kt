package com.example

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.service.RadioNotificationHelper
import com.example.service.RadioRuntimeController
import com.example.ui.RadioLinkScreen
import com.example.ui.theme.RadioLinkTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        handleNotificationIntent(intent)
        setContent {
            RadioLinkTheme {
                RadioLinkScreen()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationIntent(intent)
    }

    private fun handleNotificationIntent(intent: Intent?) {
        if (intent == null) return
        val channel = intent.getIntExtra(RadioNotificationHelper.EXTRA_OPEN_CHANNEL, -1)
            .takeIf { it in 1..5 }
        val privateNodeId = intent.getStringExtra(RadioNotificationHelper.EXTRA_OPEN_PRIVATE_NODE_ID)
        val privateCallsign = intent.getStringExtra(RadioNotificationHelper.EXTRA_OPEN_PRIVATE_CALLSIGN)
        val openPttView = intent.getBooleanExtra(RadioNotificationHelper.EXTRA_OPEN_PTT_VIEW, false)

        if (channel != null || !privateNodeId.isNullOrBlank() || openPttView) {
            RadioRuntimeController.getInstance(applicationContext)
                .openFromNotification(
                    channel = channel,
                    privateNodeId = privateNodeId,
                    privateCallsign = privateCallsign,
                    openPttView = openPttView
                )
        }
    }
}
