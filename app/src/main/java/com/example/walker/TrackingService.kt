package com.example.walker

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.google.android.gms.location.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class TrackingService : Service() {
    private lateinit var client: FusedLocationProviderClient
    private var gpsJob: Job? = null
    private var notifJob: Job? = null
    private val cb = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) {
            Repo.scope.launch { r.locations.forEach { Repo.onLocation(it) } }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Repo.init(this)
        client = LocationServices.getFusedLocationProviderClient(this)
        WalkState.onStart(this)
        Diag.log("SVC", "старт, GPS ${Repo.gpsMs.value / 1000} с, уведомление: показ=${Repo.showNotif.value}, фиксация=${Repo.pinNotif.value}")
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_NORMAL, "Прогулка", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_QUIET, "Прогулка (компактно)", NotificationManager.IMPORTANCE_MIN))
        try {
            postNotification()
        } catch (e: Exception) {
            Diag.log("SVC", "не удалось запустить сервис: ${e.javaClass.simpleName}")
            stopSelf()
            return
        }
        Repo.reset()
        Repo.tracking.value = true
        gpsJob = Repo.scope.launch { Repo.gpsMs.collect { restart(it) } }
        notifJob = Repo.scope.launch {
            var lastShow = Repo.showNotif.value
            while (isActive) {
                delay(1000)
                val show = Repo.showNotif.value
                if (show != lastShow) {
                    lastShow = show
                    postNotification()
                } else if (show && Repo.pinNotif.value && nm.activeNotifications.none { it.id == ID }) {
                    Diag.log("NOTIF", "уведомление смахнули, возвращаем")
                    postNotification()
                }
            }
        }
    }

    private fun postNotification() {
        ServiceCompat.startForeground(this, ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
    }

    private fun buildNotification(): Notification {
        val quiet = !Repo.showNotif.value
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: Intent(this, MainActivity::class.java)
        val open = PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, if (quiet) CH_QUIET else CH_NORMAL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Walker: идёт прогулка")
            .setContentText("Открываем новые клетки")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun restart(ms: Long) {
        client.removeLocationUpdates(cb)
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, ms)
            .setMinUpdateIntervalMillis(ms)
            .setMinUpdateDistanceMeters(5f).build()
        try { client.requestLocationUpdates(req, cb, Looper.getMainLooper()) } catch (e: SecurityException) {
            Diag.log("SVC", "нет разрешения на геолокацию")
            stopSelf()
        }
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int) = START_STICKY
    override fun onBind(i: Intent?): IBinder? = null

    override fun onDestroy() {
        gpsJob?.cancel()
        notifJob?.cancel()
        client.removeLocationUpdates(cb)
        Repo.tracking.value = false
        WalkState.onStop(this)
        Diag.log("SVC", "стоп")
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(ID)
        super.onDestroy()
    }

    companion object {
        const val ID = 1
        const val CH_NORMAL = "track"
        const val CH_QUIET = "track_quiet"
    }
}
