package org.wirl

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Keeps dictation allowed while the user is in another app. Android only lets an app use the microphone in
 * the background while a microphone foreground service is running, and this is what that service is.
 */
class DictationService : Service() {
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.dictation_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // The keyboard's Send and Cancel, tapped on the notification while Say listens in another app.
        when (intent?.action) {
            ACTION_SEND -> { WirlKeyboardService.active?.sendFromNotification(); return START_NOT_STICKY }
            ACTION_CANCEL -> { WirlKeyboardService.active?.cancelFromNotification(); return START_NOT_STICKY }
        }
        val keyboard = intent?.getBooleanExtra(EXTRA_KEYBOARD, false) == true
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_wirl_glyph)
            .setContentTitle(getString(R.string.dictation_notification_title))
            .setContentText(getString(if (keyboard) R.string.keyboard_listening_notification_text else R.string.dictation_notification_text))
            .setOngoing(true)
            .setSilent(true)
        if (keyboard) {
            builder.addAction(0, getString(R.string.keyboard_listening_send), action(ACTION_SEND, 1))
            builder.addAction(0, getString(R.string.keyboard_listening_cancel), action(ACTION_CANCEL, 2))
        }
        val notification: Notification = builder.build()
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            // Without this the app would crash. Stopping lets the bubble report the mic as blocked.
            Log.e("Wirl", "Couldn't start the microphone service", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun action(name: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, DictationService::class.java).setAction(name),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        private const val CHANNEL_ID = "dictation"
        private const val NOTIFICATION_ID = 2
        private const val EXTRA_KEYBOARD = "keyboard"
        const val ACTION_SEND = "org.wirl.action.KEYBOARD_SEND"
        const val ACTION_CANCEL = "org.wirl.action.KEYBOARD_CANCEL"

        /** Started by the Wirl keyboard: Say's notification has Send (to the clipboard) and Cancel. An Ask's has neither. */
        fun forKeyboard(context: android.content.Context, asking: Boolean): Intent =
            Intent(context, DictationService::class.java).putExtra(EXTRA_KEYBOARD, !asking)
    }
}
