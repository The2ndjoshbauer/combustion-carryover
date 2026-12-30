package inc.combustion.example.details

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import inc.combustion.example.MainActivity
import inc.combustion.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object PullAlarmManager {
    private const val ALARM_CHANNEL_ID = "Apogee.PullAlarm.Channel.v1"
    private const val ALARM_CHANNEL_NAME = "Apogee Pull Alerts"
    private const val PULL_NOTIFICATION_ID = 4201

    private var lastChimeTimestampMs: Long = 0L
    private var lastNotificationTimestampMs: Long = 0L
    private var lastNotificationKey: String = ""

    private fun ensureAlarmChannel(context: Context): NotificationManager? {
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val existing = mgr.getNotificationChannel(ALARM_CHANNEL_ID)
            if (existing == null) {
                val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                val audioAttrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val channel = NotificationChannel(
                    ALARM_CHANNEL_ID,
                    ALARM_CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "High-priority alerts when meat reaches pull zone or resting peak"
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 280, 140, 380)
                    setSound(alarmUri, audioAttrs)
                    lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
                }
                mgr.createNotificationChannel(channel)
            }
        }
        return mgr
    }

    /**
     * Posts a high-priority system alarm notification so pull alerts fire with sound and vibration
     * even when the phone is locked or the app is in the background.
     */
    fun postPullNotification(
        context: Context,
        title: String,
        body: String,
        alertKey: String,
        isUrgent: Boolean,
        force: Boolean = false
    ) {
        val now = System.currentTimeMillis()
        val cooldownMs = if (isUrgent) 25_000L else 90_000L
        if (!force && alertKey == lastNotificationKey && (now - lastNotificationTimestampMs) < cooldownMs) {
            return
        }
        lastNotificationKey = alertKey
        lastNotificationTimestampMs = now

        try {
            val mgr = ensureAlarmChannel(context) ?: return
            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                PULL_NOTIFICATION_ID,
                launchIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

            val builder = NotificationCompat.Builder(context, ALARM_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_flame_24)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(pendingIntent)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(if (isUrgent) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_STATUS)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .setOnlyAlertOnce(!isUrgent)

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                builder.setSound(alarmUri, AudioManager.STREAM_ALARM)
                builder.setVibrate(longArrayOf(0, 280, 140, 380))
            }

            mgr.notify(PULL_NOTIFICATION_ID, builder.build())
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS denied by user
        } catch (_: Exception) {
        }
    }

    fun cancelPullNotification(context: Context) {
        try {
            val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            mgr?.cancel(PULL_NOTIFICATION_ID)
        } catch (_: Exception) {
        }
        lastNotificationKey = ""
    }

    fun triggerPullChime(context: Context, scope: CoroutineScope, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastChimeTimestampMs < 20_000L) return
        lastChimeTimestampMs = now

        // Haptic double-pulse
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val mgr = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                mgr?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator?.hasVibrator() == true) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(
                        VibrationEffect.createWaveform(longArrayOf(0, 250, 120, 350), -1)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(500)
                }
            }
        } catch (_: Exception) {
        }

        // 3-note audible chime on STREAM_ALARM
        scope.launch(Dispatchers.Default) {
            var toneGen: ToneGenerator? = null
            try {
                toneGen = ToneGenerator(AudioManager.STREAM_ALARM, 95)
                repeat(3) { idx ->
                    toneGen.startTone(ToneGenerator.TONE_PROP_BEEP2, 220)
                    if (idx < 2) delay(300L)
                }
                delay(280L)
            } catch (_: Exception) {
            } finally {
                try {
                    toneGen?.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun resetCooldown() {
        lastChimeTimestampMs = 0L
        lastNotificationTimestampMs = 0L
        lastNotificationKey = ""
    }
}
