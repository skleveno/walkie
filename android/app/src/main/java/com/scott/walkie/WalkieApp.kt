package com.scott.walkie

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build

const val CHANNEL_LISTEN = "walkie_listen"

class WalkieApp : Application() {
    val vm: AppViewModel by lazy { AppViewModel(this) }

    override fun onCreate() {
        super.onCreate()
        createListenChannel(this)
    }
}

fun createListenChannel(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    val channel = NotificationChannel(CHANNEL_LISTEN, "Walkie listening", NotificationManager.IMPORTANCE_LOW)
    channel.description = "Shows when Walkie is listening in the background."
    channel.setShowBadge(false)
    manager.createNotificationChannel(channel)
}
