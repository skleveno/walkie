package com.scott.walkie

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class ListenService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var vm: AppViewModel
    private var floater: FloatingButtonController? = null
    private var started = false
    private var lastKey = ""

    override fun onCreate() {
        super.onCreate()
        vm = (application as WalkieApp).vm
        createListenChannel(this)
        floater = FloatingButtonController(this, vm)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                vm.setListenInBackground(false)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_STATUS -> {
                vm.setStatus(if (vm.state.value.status == "busy") "available" else "busy")
            }
            ACTION_TOGGLE_FLOAT -> {
                val next = !vm.state.value.floatingButton
                vm.setFloatingButton(next)
                if (next && !Settings.canDrawOverlays(this)) {
                    val open = Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra("screen", "settings")
                    runCatching { startActivity(open) }
                }
            }
        }

        if (!started) {
            val notification = buildNotification(vm.state.value)
            val micGranted = ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && micGranted) {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            } catch (_: Exception) {
                stopSelf()
                return START_NOT_STICKY
            }
            started = true
            floater?.start()
            scope.launch {
                vm.state.collect { state -> updateNotification(state) }
            }
        }
        vm.notifyServiceRunning(true)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        floater?.stop()
        scope.cancel()
        vm.notifyServiceRunning(false)
        super.onDestroy()
    }

    private fun updateNotification(state: UiState) {
        val key = "${state.status}|${state.ptt}|${state.floatingButton}"
        if (key == lastKey) return
        lastKey = key
        val notification = buildNotification(state)
        runCatching {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(state: UiState): Notification {
        val ptt = state.ptt
        val text = when {
            ptt is PttState.Listening && ptt.roomKey != null ->
                "@${ptt.callerName.ifBlank { "Someone" }} is talking in ${ptt.roomName.ifBlank { "a room" }}"
            ptt is PttState.Listening && ptt.groupId != null ->
                "@${ptt.callerName.ifBlank { "Someone" }} is talking in ${ptt.groupName.ifBlank { "a group" }}"
            ptt is PttState.Listening && ptt.callerName.isNotBlank() ->
                "@${ptt.callerName} is talking"
            state.status == "busy" -> "Busy · Calls will not come through"
            else -> "Available · Ready to receive talks"
        }

        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val statusIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ListenService::class.java).setAction(ACTION_TOGGLE_STATUS),
            flags,
        )
        val floatIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, ListenService::class.java).setAction(ACTION_TOGGLE_FLOAT),
            flags,
        )
        val stopIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, ListenService::class.java).setAction(ACTION_STOP),
            flags,
        )
        val openIntent = PendingIntent.getActivity(
            this,
            4,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            flags,
        )

        return NotificationCompat.Builder(this, CHANNEL_LISTEN)
            .setSmallIcon(R.drawable.ic_stat_walkie)
            .setContentTitle("Walkie is on")
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(
                R.drawable.ic_stat_walkie,
                if (state.status == "busy") "Available" else "Busy",
                statusIntent,
            )
            .addAction(
                R.drawable.ic_stat_walkie,
                if (state.floatingButton) "Hide floating" else "Show floating",
                floatIntent,
            )
            .addAction(R.drawable.ic_stat_walkie, "Stop listening", stopIntent)
            .build()
    }

    companion object {
        const val ACTION_START = "com.scott.walkie.action.START_LISTEN"
        const val ACTION_STOP = "com.scott.walkie.action.STOP_LISTEN"
        const val ACTION_TOGGLE_STATUS = "com.scott.walkie.action.TOGGLE_STATUS"
        const val ACTION_TOGGLE_FLOAT = "com.scott.walkie.action.TOGGLE_FLOAT"
        const val NOTIFICATION_ID = 4101
    }
}
