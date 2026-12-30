package com.example.walker

import android.content.Context
import android.location.Location
import android.os.Build
import androidx.room.Room
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate

object Repo {
    private lateinit var db: AppDb
    val dao: WalkDao get() = db.dao()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val last = MutableStateFlow<Location?>(null)
    val tracking = MutableStateFlow(false)
    val gpsMs = MutableStateFlow(3000L)
    val showNotif = MutableStateFlow(true)
    val pinNotif = MutableStateFlow(true)
    val events = MutableSharedFlow<String>(extraBufferCapacity = 16)
    private val lock = Mutex()
    private var prev: Location? = null

    fun init(ctx: Context) {
        if (::db.isInitialized) return
        val sp = ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
        gpsMs.value = sp.getLong("gps_ms", 3000L)
        showNotif.value = sp.getBoolean("show_notif", true)
        pinNotif.value = sp.getBoolean("pin_notif", true)
        db = Room.databaseBuilder(ctx.applicationContext, AppDb::class.java, "walker2.db").build()
        scope.launch { db.dao().initProfile(Profile()) }
    }

    fun reset() { prev = null }

    fun setShowNotif(ctx: Context, v: Boolean) {
        ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean("show_notif", v).apply()
        showNotif.value = v
    }

    fun setPinNotif(ctx: Context, v: Boolean) {
        ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean("pin_notif", v).apply()
        pinNotif.value = v
    }

    fun setGpsInterval(ctx: Context, ms: Long) {
        ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putLong("gps_ms", ms).apply()
        gpsMs.value = ms
    }

    suspend fun onLocation(l: Location) = lock.withLock {
        if (l.accuracy > Game.MAX_ACCURACY_M) return
        if (Build.VERSION.SDK_INT >= 31 && l.isMock) return
        last.value = l
        val p = prev
        prev = l
        var cells = listOf(Grid.cellOf(l.latitude, l.longitude))
        if (p != null) {
            val dt = (l.time - p.time) / 1000.0
            val dist = p.distanceTo(l)
            if (dt > 0 && dist / dt > Game.MAX_SPEED_MS) return
            if (dist <= 600) cells = Grid.line(Grid.cellOf(p.latitude, p.longitude), cells.first())
        }
        var fresh = 0
        for (c in cells) if (dao.addCell(VisitedCell(c.x, c.y, System.currentTimeMillis())) != -1L) fresh++
        if (fresh > 0) {
            dao.reward(fresh * Game.XP_PER_CELL, 0)
            events.tryEmit("+${fresh * Game.XP_PER_CELL} XP (новых клеток: $fresh)")
        }
        val me = cells.last()
        val day = LocalDate.now().toEpochDay()
        val near = Chests.inCells(Cell(me.x - Game.CHUNK, me.y - Game.CHUNK), Cell(me.x + Game.CHUNK, me.y + Game.CHUNK), day)
        for (ch in near) {
            val d = FloatArray(1)
            Location.distanceBetween(l.latitude, l.longitude, ch.lat, ch.lon, d)
            if (d[0] <= Game.CHEST_RADIUS_M && dao.addCollected(Collected(ch.id)) != -1L) {
                dao.reward(ch.xp, ch.coins)
                events.tryEmit("Сундук! +${ch.coins} монет, +${ch.xp} XP")
            }
        }
    }
}
