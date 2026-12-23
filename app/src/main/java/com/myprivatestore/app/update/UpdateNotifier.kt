package com.myprivatestore.app.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.myprivatestore.app.MainActivity
import com.myprivatestore.app.R
import com.myprivatestore.app.model.StoreApp

/**
 * Posts "updates available" notifications.
 *
 * Privacy: by default the notification text is generic ("App updates are available") and the
 * lock-screen (public) version is always generic. App names are shown only when the user enables
 * "Detailed notifications". Repository names are never included.
 */
class UpdateNotifier(private val context: Context) {

    fun ensureChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "App updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Notifies when apps in Bolt Store have new releases."
            lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
        }
        context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    fun canNotify(): Boolean =
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun notifyUpdates(updates: List<StoreApp>, detailed: Boolean) {
        if (updates.isEmpty() || !canNotify()) return
        ensureChannel()
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (updates.size == 1) putExtra(MainActivity.EXTRA_APP_ID, updates.single().id)
        }
        val pending = PendingIntent.getActivity(
            context, REQUEST_CODE, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val generic = if (updates.size == 1) "An app update is available" else "${updates.size} app updates are available"
        val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_bolt)
            .setContentTitle("Bolt Store")
            .setContentText("App updates are available")
            .build()
        val text = if (detailed) updates.joinToString { "${it.name} ${it.release?.versionName.orEmpty()}".trim() } else "Open Bolt Store to review."
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_bolt)
            .setContentTitle(generic)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Permission revoked between the check and the call.
        }
    }

    fun cancel() = NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)

    companion object {
        const val CHANNEL_ID = "app_updates"
        private const val NOTIFICATION_ID = 1001
        private const val REQUEST_CODE = 1
    }
}
