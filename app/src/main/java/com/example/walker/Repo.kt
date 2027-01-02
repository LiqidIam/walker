package com.example.walker

import android.content.Context
import android.location.Location
import android.os.Build
import android.os.SystemClock
import androidx.room.Room
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate

object Repo {
    private lateinit var db: AppDb
    private lateinit var app: Context
    val dao: WalkDao get() = db.dao()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val last = MutableStateFlow<Location?>(null)
    val tracking = MutableStateFlow(false)
    val gpsMs = MutableStateFlow(3000L)
    val pinNotif = MutableStateFlow(true)
    val leftHanded = MutableStateFlow(false)
    val lod = MutableStateFlow(LodConfig())
    val chest = MutableStateFlow(ChestCfg())
    val events = MutableSharedFlow<String>(extraBufferCapacity = 16)
    private val lock = Mutex()
    private var prev: Location? = null
    private var lastArrival = 0L

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        if (::db.isInitialized) return
        app = ctx.applicationContext
        db = Room.databaseBuilder(app, AppDb::class.java, "walker2.db").build()
        scope.launch { db.dao().initProfile(Profile()) }
        val sp = prefs(app)
        gpsMs.value = sp.getLong("gps_ms", 3000L)
        pinNotif.value = sp.getBoolean("pin_notif", true)
        leftHanded.value = sp.getBoolean("left_handed", false)
        lod.value = LodConfig(sp.getInt("lod_k", 16), sp.getInt("lod_m", 8), sp.getInt("lod_t1", 2), sp.getInt("lod_t2", 2), sp.getBoolean("lod_fill", true))
        chest.value = ChestCfg(sp.getFloat("chest_scale", 1.5f), sp.getFloat("chest_from", 10.5f))
        Diag.init(app)
    }

    fun reset() { prev = null; lastArrival = 0L }

    fun setPinNotif(ctx: Context, v: Boolean) { prefs(ctx).edit().putBoolean("pin_notif", v).apply(); pinNotif.value = v }
    fun setLeftHanded(ctx: Context, v: Boolean) { prefs(ctx).edit().putBoolean("left_handed", v).apply(); leftHanded.value = v }
    fun setLod(ctx: Context, c: LodConfig) {
        prefs(ctx).edit().putInt("lod_k", c.chunkSize).putInt("lod_m", c.sectorChunks)
            .putInt("lod_t1", c.chunkThr.coerceIn(0, 4)).putInt("lod_t2", c.sectorThr.coerceIn(0, 4))
            .putBoolean("lod_fill", c.fillChunks).apply()
        lod.value = LodConfig(c.chunkSize, c.sectorChunks, c.chunkThr.coerceIn(0, 4), c.sectorThr.coerceIn(0, 4), c.fillChunks)
    }
    fun setChest(ctx: Context, c: ChestCfg) {
        prefs(ctx).edit().putFloat("chest_scale", c.scale).putFloat("chest_from", c.fromZoom).apply()
        chest.value = c
    }
    fun setGpsInterval(ctx: Context, ms: Long) {
        prefs(ctx).edit().putLong("gps_ms", ms).apply()
        gpsMs.value = ms
        Diag.log("SET", "частота GPS: ${ms / 1000} с")
    }

    suspend fun onLocation(l: Location) { lock.withLock { process(l) } }

    private suspend fun process(l: Location) {
        val t = SystemClock.elapsedRealtime()
        if (lastArrival != 0L) {
            val gap = t - lastArrival
            if (gap > maxOf(5000L, gpsMs.value * 5 / 2)) Diag.log("GAP", "${gap / 1000} с без точек")
        }
        lastArrival = t
        if (l.accuracy > Game.MAX_ACCURACY_M) { Diag.log("SKIP", "точность ${l.accuracy.toInt()} м"); return }
        if (Build.VERSION.SDK_INT >= 31 && l.isMock) { Diag.log("SKIP", "mock-локация"); return }
        last.value = l
        val p = prev
        prev = l
        var cells = listOf(Grid.cellOf(l.latitude, l.longitude))
        if (p != null) {
            val dt = (l.time - p.time) / 1000.0
            val dist = p.distanceTo(l)
            if (dt > 0 && dist / dt > Game.MAX_SPEED_MS) {
                Diag.log("SKIP", "скорость ${"%.1f".format(dist / dt)} м/с")
                return
            }
            if (dist <= 600) cells = Grid.line(Grid.cellOf(p.latitude, p.longitude), cells.first())
        }
        var fresh = 0
        for (c in cells) if (dao.addCell(VisitedCell(c.x, c.y, System.currentTimeMillis())) != -1L) fresh++
        if (fresh > 0) {
            dao.reward(fresh * Game.XP_PER_CELL, 0)
            events.tryEmit("+${fresh * Game.XP_PER_CELL} XP (новых клеток: $fresh)")
        }
        Diag.log("FIX", "±${l.accuracy.toInt()} м, ${"%.1f".format(l.speed)} м/с, новых клеток: $fresh")
        WalkState.onFix(app)
        val me = cells.last()
        val day = LocalDate.now().toEpochDay()
        val near = Chests.inCells(Cell(me.x - Game.CHUNK, me.y - Game.CHUNK), Cell(me.x + Game.CHUNK, me.y + Game.CHUNK), day)
        for (ch in near) {
            val d = FloatArray(1)
            Location.distanceBetween(l.latitude, l.longitude, ch.lat, ch.lon, d)
            if (d[0] <= Game.CHEST_RADIUS_M && dao.addCollected(Collected(ch.id)) != -1L) {
                dao.reward(ch.xp, ch.coins)
                events.tryEmit("Сундук! +${ch.coins} монет, +${ch.xp} XP")
                Diag.log("CHEST", "собран ${ch.id}")
            }
        }
    }
}
