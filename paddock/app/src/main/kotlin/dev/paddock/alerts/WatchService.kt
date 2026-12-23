package dev.paddock.alerts

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import dev.paddock.PaddockApp

/** Keeps the app running, and so connected, while it is in the background. */
class WatchService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as PaddockApp
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, Alerts.WATCHING_ID, app.alerts.watching(app.hosts.value.size), type)
        // Android may have restarted the app just for this service.
        app.connect()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
