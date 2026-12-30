package com.megalan.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.megalan.android.net.CallHooks
import com.megalan.android.net.LanState
import com.megalan.android.net.Node

/** Keeps MegaLAN reachable while the app is in the background. */
class LanService : Service(), CallHooks {
    private var lock: WifiManager.MulticastLock? = null
    private var wake: PowerManager.WakeLock? = null
    private var foregroundNotification: Notification? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_EXIT) { exitApp(); return START_NOT_STICKY }
        if (intent?.action == ACTION_ANSWER || intent?.action == ACTION_REJECT) {      // buttons on the incoming-call notification
            val calls = node?.calls
            if (intent.action == ACTION_REJECT) calls?.decline() else {
                calls?.accept()
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            stopRing(); return START_STICKY
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("lan", "Connection", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, "lan")
            .setContentTitle("MegaLAN")
            .setContentText("Listening for nearby users")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Exit",
                PendingIntent.getService(this, 2, Intent(this, LanService::class.java).setAction(ACTION_EXIT), PendingIntent.FLAG_IMMUTABLE)).build())
            .setSmallIcon(R.drawable.ic_stat_megalan)
            .build()
        foregroundNotification = notification
        try {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: Exception) {   // Android refuses a background start; the next time the app is opened it starts normally
            LanState.status.value = "Could not stay in the background: ${e.message}"
            stopSelf(); return START_NOT_STICKY
        }

        bindToLan()
        if (lock == null) {
            lock = applicationContext.getSystemService(WifiManager::class.java)
                .createMulticastLock("megalan").apply { acquire() }
        }
        node?.stop()
        try {
            val name = intent?.getStringExtra("name")
                ?: getSharedPreferences("settings", MODE_PRIVATE).getString("name", null) ?: Build.MODEL
            node = Node(IdentityStore.loadOrCreate(this), name, Store.get(this), ::notifyUser, applicationContext, ::keepAwake, this).also { it.start() }
        } catch (e: Exception) {
            LanState.status.value = "Could not start: ${e.message}"
        }
        return START_STICKY
    }

    /** Stops the connection, removes the notification and closes the app completely. */
    private fun exitApp() {
        runCatching { node?.stop() }
        node = null
        runCatching { lock?.release() }
        lock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancelAll()
        stopSelf()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    private fun notifyUser(title: String, text: String, chat: String?) {
        val settings = getSharedPreferences("settings", MODE_PRIVATE)
        if (!settings.getBoolean("notify_messages", true) || settings.getBoolean("do_not_disturb", false)) return
        val shown = if (settings.getBoolean("notify_preview", true)) text else "New message"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("messages", "Messages", NotificationManager.IMPORTANCE_HIGH))
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).also { if (chat != null) it.putExtra("chat", chat) }
        val open = PendingIntent.getActivity(this, (chat ?: title).hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify((chat ?: title).hashCode(), Notification.Builder(this, "messages")
            .setContentTitle(title).setContentText(shown)
            .setSmallIcon(R.drawable.ic_stat_megalan)
            .setContentIntent(open).setAutoCancel(true).build())
    }

    /** Stops the CPU sleeping while a transfer is running. */
    @Synchronized private fun keepAwake(on: Boolean) {
        val held = wake ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "megalan:transfer")
            .apply { setReferenceCounted(false) }.also { wake = it }
        if (on) held.acquire(10 * 60 * 1000L) else if (held.isHeld) held.release()
    }

    // -- calls
    private var ringtone: android.media.Ringtone? = null
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    override fun ring(name: String, screen: Boolean) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("calls", "Calls", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) })
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(CALL_NOTIFICATION, Notification.Builder(this, "calls")
            .setSmallIcon(android.R.drawable.sym_call_incoming).setContentTitle(name)
            .setContentText(if (screen) "Wants to share their screen" else "Incoming voice call")
            .setCategory(Notification.CATEGORY_CALL).setFullScreenIntent(open, true).setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Reject",
                PendingIntent.getService(this, 3, Intent(this, LanService::class.java).setAction(ACTION_REJECT), PendingIntent.FLAG_IMMUTABLE)).build())
            .addAction(Notification.Action.Builder(null, "Answer",
                PendingIntent.getService(this, 4, Intent(this, LanService::class.java).setAction(ACTION_ANSWER), PendingIntent.FLAG_IMMUTABLE)).build())
            .build())
        ui.post {
            runCatching {
                ringtone = android.media.RingtoneManager.getRingtone(this,
                    android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_RINGTONE))
                    .apply { if (Build.VERSION.SDK_INT >= 28) isLooping = true; play() }
            }
        }
    }

    override fun stopRing() {
        getSystemService(NotificationManager::class.java).cancel(CALL_NOTIFICATION)
        ui.post { runCatching { ringtone?.stop() }; ringtone = null }
    }

    override fun missed(name: String) = notifyUser("Missed call", name, null)

    @Suppress("DEPRECATION")
    override fun speaker(on: Boolean) { getSystemService(android.media.AudioManager::class.java).isSpeakerphoneOn = on }

    /** While this phone's screen is captured the service also declares the media-projection type. */
    override fun screenMode(on: Boolean) {   // synchronous: the type must be in place before the capture is created
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (on) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        val n = foregroundNotification
        if (n != null) runCatching { startForeground(1, n, type) }
    }

    /** In a call the service also declares the microphone , so audio keeps flowing in the background. */
    @Suppress("DEPRECATION")
    override fun callMode(on: Boolean) {
        ui.post {
            val audio = getSystemService(android.media.AudioManager::class.java)
            audio.mode = if (on) android.media.AudioManager.MODE_IN_COMMUNICATION else android.media.AudioManager.MODE_NORMAL
            if (!on) audio.isSpeakerphoneOn = false
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (on) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            val n = foregroundNotification
            if (n != null) runCatching { startForeground(1, n, type) }
        }
    }

    private var netCb: android.net.ConnectivityManager.NetworkCallback? = null

    /** MegaLAN only talks to the local network. When Wi-Fi has no internet Android would send sockets over mobile data, so calls
     *  and chats between two phones silently failed. Bind the whole process to the Wi-Fi / Ethernet network instead. */
    private fun bindToLan() {
        if (netCb != null) return
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return
        val req = android.net.NetworkRequest.Builder()
            .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
            .removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) { runCatching { cm.bindProcessToNetwork(network) } }
            override fun onLost(network: android.net.Network) { runCatching { cm.bindProcessToNetwork(null) } }
        }
        netCb = cb
        runCatching { cm.registerNetworkCallback(req, cb) }
    }

    override fun onDestroy() {
        netCb?.let { cb -> runCatching { getSystemService(android.net.ConnectivityManager::class.java)?.let { it.unregisterNetworkCallback(cb); it.bindProcessToNetwork(null) } } }
        netCb = null
        keepAwake(false)
        node?.stop()
        node = null
        lock?.release()
        lock = null
    }

    companion object {
        const val CALL_NOTIFICATION = 7
        const val ACTION_EXIT = "com.megalan.android.EXIT"
        const val ACTION_ANSWER = "com.megalan.android.ANSWER"
        const val ACTION_REJECT = "com.megalan.android.REJECT"
        var node: Node? = null
            private set
    }
}
