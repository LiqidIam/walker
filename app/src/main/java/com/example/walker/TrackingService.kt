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
import kotlinx.coroutines.launch

class TrackingService : Service() {
    private lateinit var client: FusedLocationProviderClient
    private var job: Job? = null
    private val cb = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) {
            Repo.scope.launch { r.locations.forEach { Repo.onLocation(it) } }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Repo.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("track", "Прогулка", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(this, "track")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Walker: идёт прогулка")
            .setContentText("Открываем новые клетки")
            .setOngoing(true).build()
        ServiceCompat.startForeground(this, 1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        client = LocationServices.getFusedLocationProviderClient(this)
        Repo.reset()
        Repo.tracking.value = true
        job = Repo.scope.launch { Repo.gpsMs.collect { restart(it) } }
    }

    private fun restart(ms: Long) {
        client.removeLocationUpdates(cb)
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, ms)
            .setMinUpdateIntervalMillis(ms)
            .setMinUpdateDistanceMeters(5f).build()
        try { client.requestLocationUpdates(req, cb, Looper.getMainLooper()) } catch (e: SecurityException) { stopSelf() }
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int) = START_STICKY
    override fun onBind(i: Intent?): IBinder? = null

    override fun onDestroy() {
        job?.cancel()
        client.removeLocationUpdates(cb)
        Repo.tracking.value = false
        super.onDestroy()
    }
}
