package com.droidforge.ide.ai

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
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.droidforge.ide.R
import com.droidforge.ide.ui.AgentActivity

class AgentForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> {
                AntigravityAgentEngine.pause(this)
                updateNotification(this, AntigravityAgentEngine.session.value)
                return START_NOT_STICKY
            }
            ACTION_RESUME -> {
                AntigravityAgentEngine.resumeSession(this, null)
                updateNotification(this, AntigravityAgentEngine.session.value)
                return START_STICKY
            }
            ACTION_STOP -> {
                AntigravityAgentEngine.stop(this)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val notification = buildNotification(this, AntigravityAgentEngine.session.value)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure {
            // Avoid crash if system blocks FGS launch from background
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun acquireWakeLock() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Antigravity::AgentWakeLock").apply {
                setReferenceCounted(false)
                acquire(60 * 60 * 1000L) // Safety cap: 1 hour
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    companion object {
        private const val CHANNEL_ID = "antigravity_agent_channel"
        private const val NOTIFICATION_ID = 4201
        const val ACTION_START = "com.droidforge.ide.ai.START"
        const val ACTION_PAUSE = "com.droidforge.ide.ai.PAUSE"
        const val ACTION_RESUME = "com.droidforge.ide.ai.RESUME"
        const val ACTION_STOP = "com.droidforge.ide.ai.STOP"

        fun startService(context: Context) {
            runCatching {
                val intent = Intent(context, AgentForegroundService::class.java).apply {
                    action = ACTION_START
                }
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun stopService(context: Context) {
            runCatching {
                context.stopService(Intent(context, AgentForegroundService::class.java))
            }
        }

        fun updateNotification(context: Context, session: AgentTaskSession?) {
            runCatching {
                ensureChannel(context)
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, buildNotification(context, session))
            }
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    val channel = NotificationChannel(
                        CHANNEL_ID,
                        "Antigravity AI Agent",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Giữ tác vụ AI tiếp tục chạy nền không bị gián đoạn"
                        setShowBadge(false)
                    }
                    nm.createNotificationChannel(channel)
                }
            }
        }

        private fun buildNotification(context: Context, session: AgentTaskSession?): Notification {
            val openIntent = Intent(context, AgentActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                session?.projectId?.let { putExtra(AgentActivity.EXTRA_PROJECT_ID, it) }
            }
            val openPi = PendingIntent.getActivity(
                context,
                1,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val isPaused = session?.status == TaskStatus.PAUSED
            val toggleIntent = Intent(context, AgentForegroundService::class.java).apply {
                action = if (isPaused) ACTION_RESUME else ACTION_PAUSE
            }
            val togglePi = PendingIntent.getService(
                context,
                2,
                toggleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val stopIntent = Intent(context, AgentForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            val stopPi = PendingIntent.getService(
                context,
                3,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val title = session?.title?.ifBlank { "Antigravity AI Agent" } ?: "Antigravity AI Agent"
            val detail = when {
                session == null -> "Đang chuẩn bị AI Agent…"
                session.cooldownMessage.isNotBlank() -> session.cooldownMessage
                else -> buildString {
                    append(session.status.label)
                    append(" • Bước ${session.stepCount}")
                    if (session.activeProviderName.isNotBlank()) append(" • ${session.activeProviderName}")
                    if (session.failoverCount > 0) append(" • ↻${session.failoverCount}")
                }
            }

            val ongoing = session?.status in setOf(TaskStatus.RUNNING, TaskStatus.PLANNING, TaskStatus.WAITING_COOLDOWN)
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_ai_spark)
                .setContentTitle(title)
                .setContentText(detail)
                .setOngoing(ongoing)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPi)
                .addAction(0, if (isPaused) "Tiếp tục" else "Tạm dừng", togglePi)
                .addAction(0, "Dừng", stopPi)
                .build()
        }
    }
}
