package com.florentcm.ntfytv.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.florentcm.ntfytv.R
import com.florentcm.ntfytv.data.ConfigStore
import com.florentcm.ntfytv.data.NtfyMessage
import com.florentcm.ntfytv.data.RuntimeState
import com.florentcm.ntfytv.data.TopicSubscription
import com.florentcm.ntfytv.ntfy.NtfyStreamClient
import com.florentcm.ntfytv.overlay.OverlayManager
import com.florentcm.ntfytv.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.UUID

class NtfyService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val streamClient = NtfyStreamClient()
    private val activeJobs = mutableMapOf<String, Job>()

    private lateinit var configStore: ConfigStore
    private lateinit var overlayManager: OverlayManager

    override fun onCreate() {
        super.onCreate()
        configStore = ConfigStore.getInstance(this)
        overlayManager = OverlayManager(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAllStreams()
                overlayManager.clearAll()
                RuntimeState.setServiceRunning(false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_TEST -> {
                val testMsg = NtfyMessage(
                    id = UUID.randomUUID().toString(),
                    timeEpochSec = System.currentTimeMillis() / 1000L,
                    topic = "ntfy-tv-test",
                    title = "Test Notification",
                    message = "ntfy TV is ready! Notifications will appear here over any app.",
                    priority = intent.getIntExtra(EXTRA_PRIORITY, 3),
                    tags = listOf("tv", "test")
                )
                RuntimeState.recordMessage(testMsg)
                overlayManager.showNotification(testMsg, configStore.getSettings())
                if (!RuntimeState.serviceRunning.value) {
                    stopSelf()
                }
                return START_NOT_STICKY
            }

            else -> {
                startAsForeground()
                RuntimeState.setServiceRunning(true)
                syncSubscriptions()
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        stopAllStreams()
        overlayManager.clearAll()
        RuntimeState.setServiceRunning(false)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startAsForeground() {
        val enabledCount = configStore.getSubscriptions().count { it.enabled }
        val text = if (enabledCount == 0) {
            "Running — add a topic to start receiving alerts"
        } else {
            "Listening to $enabledCount ntfy topic${if (enabledCount == 1) "" else "s"}"
        }
        val notification = buildForegroundNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(FOREGROUND_NOTIFICATION_ID, notification)
        }
    }

    private fun syncSubscriptions() {
        val enabledSubs = configStore.getSubscriptions().filter { it.enabled && it.topic.isNotBlank() }
        val activeIds = enabledSubs.map { it.id }.toSet()

        // Cancel all existing jobs and restart cleanly so edited URLs/auth take effect immediately
        stopAllStreams()
        RuntimeState.pruneStatuses(activeIds)

        enabledSubs.forEach { sub ->
            startStream(sub)
        }

        // Refresh foreground notification count
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val count = enabledSubs.size
        val text = if (count == 0) {
            "Running — add a topic to start receiving alerts"
        } else {
            "Listening to $count ntfy topic${if (count == 1) "" else "s"}"
        }
        nm.notify(FOREGROUND_NOTIFICATION_ID, buildForegroundNotification(text))
    }

    private fun startStream(subscription: TopicSubscription) {
        val job = serviceScope.launch {
            streamClient.streamTopic(
                subscription = subscription,
                onStatus = { status ->
                    RuntimeState.updateTopicStatus(status)
                },
                onMessage = { msg ->
                    RuntimeState.recordMessage(msg)
                    overlayManager.showNotification(msg, configStore.getSettings())
                }
            )
        }
        activeJobs[subscription.id] = job
    }

    private fun stopAllStreams() {
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.service_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.service_channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildForegroundNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_small)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(contentText)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pendingIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "ntfy_tv_listener"
        private const val FOREGROUND_NOTIFICATION_ID = 1001

        const val ACTION_START = "com.florentcm.ntfytv.action.START"
        const val ACTION_RELOAD = "com.florentcm.ntfytv.action.RELOAD"
        const val ACTION_STOP = "com.florentcm.ntfytv.action.STOP"
        const val ACTION_TEST = "com.florentcm.ntfytv.action.TEST"
        const val EXTRA_PRIORITY = "extra_priority"

        fun start(context: Context) {
            val intent = Intent(context, NtfyService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun reload(context: Context) {
            if (!RuntimeState.serviceRunning.value) return
            val intent = Intent(context, NtfyService::class.java).apply {
                action = ACTION_RELOAD
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, NtfyService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun sendTest(context: Context, priority: Int = 3) {
            val intent = Intent(context, NtfyService::class.java).apply {
                action = ACTION_TEST
                putExtra(EXTRA_PRIORITY, priority)
            }
            context.startService(intent)
        }
    }
}
