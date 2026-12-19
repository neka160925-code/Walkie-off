package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.data.UserPreferencesRepository
import com.example.permissions.PermissionHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val repo = UserPreferencesRepository(context.applicationContext)
                val prefs = repo.readCurrentPreferences()
                if (prefs.autoStartOnBoot &&
                    !prefs.userStoppedRadio &&
                    PermissionHelper.hasCoreRadioPermissions(context.applicationContext)
                ) {
                    MeshRadioService.start(context.applicationContext)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
