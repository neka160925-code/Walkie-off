package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.RemoteInput
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles inline quick-reply (RemoteInput) and one-tap "Auto-escucha: ON/OFF" actions
 * directly from both incoming message notifications and the persistent Mesh service notification
 * without opening the app UI.
 */
class NotificationReplyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appContext = context.applicationContext
        val controller = RadioRuntimeController.getInstance(appContext)

        when (action) {
            RadioNotificationHelper.ACTION_TOGGLE_AUTO_LISTEN -> {
                val pendingResult = goAsync()
                receiverScope.launch {
                    try {
                        controller.toggleLiveRadioAutoPlay()
                        MeshRadioService.refreshNotification(appContext)
                    } catch (e: Throwable) {
                        Log.w(TAG, "Error alternando Auto-escucha desde notificación: ${e.message}")
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            RadioNotificationHelper.ACTION_QUICK_REPLY -> {
                val replyText = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(RadioNotificationHelper.KEY_TEXT_REPLY)
                    ?.toString()
                    ?.trim()
                    .orEmpty()

                val notificationId = intent.getIntExtra(
                    RadioNotificationHelper.EXTRA_NOTIFICATION_ID,
                    RadioNotificationHelper.SERVICE_NOTIFICATION_ID
                )
                val isPersistentService = intent.getBooleanExtra(
                    RadioNotificationHelper.EXTRA_IS_PERSISTENT_SERVICE,
                    notificationId == RadioNotificationHelper.SERVICE_NOTIFICATION_ID
                )
                val replyChannel = intent.getIntExtra(RadioNotificationHelper.EXTRA_REPLY_CHANNEL, -1)
                    .takeIf { it in 1..5 }
                val targetNodeId = intent.getStringExtra(RadioNotificationHelper.EXTRA_REPLY_TARGET_NODE_ID)
                    ?.takeIf { it.isNotBlank() }
                val targetCallsign = intent.getStringExtra(RadioNotificationHelper.EXTRA_REPLY_TARGET_CALLSIGN)
                    ?.takeIf { it.isNotBlank() }
                val originalTitle = intent.getStringExtra(RadioNotificationHelper.EXTRA_ORIGINAL_TITLE)
                    .orEmpty()

                if (replyText.isBlank()) {
                    // Always repost notification to dismiss the RemoteInput spinner if empty
                    if (isPersistentService) {
                        MeshRadioService.refreshNotification(appContext)
                    }
                    return
                }

                val pendingResult = goAsync()
                receiverScope.launch {
                    try {
                        val result = controller.sendQuickReplyFromNotification(
                            rawText = replyText,
                            channelOverride = replyChannel,
                            targetNodeId = targetNodeId,
                            targetCallsign = targetCallsign
                        )

                        val confirmationText = if (result.sentImmediately) {
                            appContext.getString(
                                R.string.notif_reply_sent_confirm,
                                result.targetLabel,
                                result.messageText
                            )
                        } else {
                            appContext.getString(
                                R.string.notif_reply_queued_confirm,
                                result.targetLabel,
                                result.messageText
                            )
                        }

                        if (isPersistentService) {
                            controller.recordQuickReplyConfirmation(confirmationText)
                            MeshRadioService.refreshNotification(appContext)
                        } else {
                            RadioNotificationHelper.showQuickReplyConfirmedNotification(
                                context = appContext,
                                notificationId = notificationId,
                                title = originalTitle.ifBlank { result.targetLabel },
                                confirmationText = confirmationText,
                                channel = result.channel,
                                targetNodeId = result.targetNodeId,
                                targetCallsign = result.targetCallsign
                            )
                        }
                    } catch (e: Throwable) {
                        Log.e(TAG, "Error enviando respuesta rápida por Mesh: ${e.message}")
                        if (isPersistentService) {
                            MeshRadioService.refreshNotification(appContext)
                        }
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "NotificationReplyRcvr"
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }
}
