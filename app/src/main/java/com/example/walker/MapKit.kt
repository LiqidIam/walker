package com.example.walker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.location.Location
import android.os.Looper
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory.fillColor
import org.maplibre.android.style.layers.PropertyFactory.fillOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/** Минимальный зум: масштаб страны, нужен только для навигации. */
const val MIN_ZOOM = 3.0

enum class Follow { OFF, CENTERED, FOLLOW }

/** Настройки укрупнения: размер чанка в клетках, размер сектора в чанках, пороги, заливка чанков. */
data class LodConfig(
    val k: Int = 16,
    val m: Int = 8,
    val chunkThr: Int = 2,
    val sectorThr: Int = 2,
    val fillChunks: Boolean = true
) {
    val chunkSize get() = k.coerceIn(2, 32)
    val sectorChunks get() = m.coerceIn(2, 32)
    val sectorSize get() = chunkSize * sectorChunks
    val t1 get() = THR[chunkThr.coerceIn(0, 4)]
    val t2 get() = THR[sectorThr.coerceIn(0, 4)]

    companion object {
        val THR = doubleArrayOf(0.6, 0.8, 1.0, 1.25, 1.6)
        val THR_NAMES = listOf("Очень поздно", "Поздно", "Обычно", "Рано", "Очень рано")
    }
}

/** Настройки сундуков: размер и масштаб появления. */
data class ChestCfg(val scale: Float = 1.5f, val fromZoom: Float = 10.5f)

/** Размер единицы в dp -> зум, при котором она такого размера. */
private fun zFor(size: Int, px: Double) = ln(px * Grid.N / (512.0 * size)) / ln(2.0)

/** Таблица «размер единицы в dp -> значение» как выражение от зума. */
private fun interp(size: Int, vararg pts: Pair<Double, Float>): Expression {
    val sorted = pts.map { zFor(size, it.first) to it.second }.sortedBy { it.first }
    var prev = Double.NEGATIVE_INFINITY
    val stops = sorted.map { (z, v) ->
        val zz = if (z <= prev) prev + 1e-4 else z
        prev = zz
        Expression.stop(zz, v)
    }.toTypedArray()
    return Expression.interpolate(Expression.linear(), Expression.zoom(), *stops)
}

class Level(val id: String, val size: Int, minU: Double, maxU: Double) {
    val minZoom = zFor(size, minU)
    val maxZoom = zFor(size, maxU)
}

/** Параметры перехода между уровнями, числа в dp размера МЕЛКОЙ единицы. */
private class Tr(
    val aHi: Double, val aLo: Double,
    val sHi: Double, val sMid: Double, val sEnd: Double,
    val nHi: Double, val nLo: Double,
    val fiHi: Double, val fiLo: Double,
    val foHi: Double, val foLo: Double
)

private val T1 = Tr(50.0, 28.0, 40.0, 8.0, 4.0, 14.0, 6.0, 14.0, 6.0, 10.0, 4.0)
private val T2 = Tr(22.0, 12.0, 16.0, 7.0, 4.0, 8.0, 4.0, 8.0, 4.0, 8.0, 4.0)

private fun buildLevels(c: LodConfig) = listOf(
    Level("sectors", c.sectorSize, 2.5, c.sectorChunks * T2.aHi * c.t2 * 1.05),
    Level("chunks", c.chunkSize, 3.0, c.chunkSize * T1.aHi * c.t1 * 1.05),
    Level("cells", 1, 3.0, 1.0e6)
)

object Lod {
    private const val CELLS = "cells"
    private const val CHUNKS = "chunks-edges"
    private const val SECTORS = "sectors-edges"
    private const val CHUNK_FILL = "chunks-fill"

    private var lastDiag = 0L

    var config = LodConfig()
        private set
    var levels: List<Level> = buildLevels(LodConfig())
        private set

    fun configure(c: LodConfig) {
        config = c
        levels = buildLevels(c)
    }

    private fun put(style: Style, layer: Layer) {
        if (style.getLayer("chests-s") != null) style.addLayerBelow(layer, "chests-s") else style.addLayer(layer)
    }

    private fun empty() = FeatureCollection.fromFeatures(emptyList<Feature>())

    fun reinstall(style: Style) {
        listOf("sectors-edges", "chunks-edges", "chunks-fill", "cells-line", "cells-fill").forEach {
            if (style.getLayer(it) != null) style.removeLayer(it)
        }
        listOf(SECTORS, CHUNKS, CHUNK_FILL, CELLS).forEach {
            if (style.getSource(it) != null) style.removeSource(it)
        }
        install(style)
    }

    fun install(style: Style) {
        val c = config
        val k = c.chunkSize
        val sec = c.sectorSize
        val m = c.sectorChunks
        val t1 = c.t1
        val t2 = c.t2
        listOf(CELLS, CHUNKS, SECTORS, CHUNK_FILL).forEach { style.addSource(GeoJsonSource(it, empty())) }
        val green = Color.parseColor("#2ecc71")
        val turquoise = Color.parseColor("#17c3b2")
        val fill = Expression.interpolate(
            Expression.linear(), Expression.get("fill"),
            Expression.stop(0, Expression.color(turquoise)),
            Expression.stop(1, Expression.color(green))
        )
        val dark = "#145a32"

        put(style, FillLayer(CHUNK_FILL, CHUNK_FILL).withProperties(
            fillColor(fill),
            fillOpacity(interp(k, T2.foLo * t2 to 0f, T2.foHi * t2 to 0.45f,
                k * T1.fiLo * t1 to 0.45f, k * T1.fiHi * t1 to 0f))
        ))
        put(style, FillLayer("cells-fill", CELLS).withProperties(
            fillColor("#2ecc71"),
            fillOpacity(0.45f)
        ))
        put(style, LineLayer("cells-line", CELLS).withProperties(
            lineColor(dark),
            lineOpacity(0.75f),
            lineWidth(1f)
        ))
        put(style, LineLayer(CHUNKS, CHUNKS).withProperties(
            lineColor(dark),
            lineOpacity(interp(k,
                T2.sEnd * t2 to 0f, T2.sMid * t2 to 0.1f, T2.sHi * t2 to 0.5f,
                k * T1.nLo * t1 to 1f, k * T1.aLo * t1 to 1f, k * T1.aHi * t1 to 0f)),
            lineWidth(interp(k,
                T2.sEnd * t2 to 0.2f, T2.sMid * t2 to 0.5f, T2.sHi * t2 to 1.3f,
                k * T1.nLo * t1 to 1.3f, k * T1.nHi * t1 to 2.6f, k * T1.aLo * t1 to 2.6f, k * T1.aHi * t1 to 1f))
        ))
        put(style, LineLayer(SECTORS, SECTORS).withProperties(
            lineColor(dark),
            lineOpacity(interp(sec, 2.5 to 0f, 10.0 to 1f, m * T2.aLo * t2 to 1f, m * T2.aHi * t2 to 0f)),
            lineWidth(interp(sec, 2.5 to 0.6f, 10.0 to 1.3f,
                m * T2.nLo * t2 to 1.3f, m * T2.nHi * t2 to 2.6f,
                m * T2.aLo * t2 to 2.6f, m * T2.aHi * t2 to 1f))
        ))
    }

    /** Полигон одной клетки — по тем же координатам, что и у сундуков. */
    private fun cellFeature(x: Int, y: Int): Feature {
        val w = Grid.lon(x)
        val e = Grid.lon(x + 1)
        val n = Grid.lat(y)
        val s = Grid.lat(y + 1)
        val pts = listOf(
            Point.fromLngLat(w, n), Point.fromLngLat(e, n),
            Point.fromLngLat(e, s), Point.fromLngLat(w, s), Point.fromLngLat(w, n)
        )
        return Feature.fromGeometry(Polygon.fromLngLats(listOf(pts)))
    }

    /** Заливка блока: цвет зависит только от заполненности. */
    fun fill(b: Block, f: Int): Feature {
        val w = Grid.lon(b.gx * f)
        val e = Grid.lon((b.gx + 1) * f)
        val n = Grid.lat(b.gy * f)
        val s = Grid.lat((b.gy + 1) * f)
        val pts = listOf(
            Point.fromLngLat(w, n), Point.fromLngLat(e, n),
            Point.fromLngLat(e, s), Point.fromLngLat(w, s), Point.fromLngLat(w, n)
        )
        val feature = Feature.fromGeometry(Polygon.fromLngLats(listOf(pts)))
        feature.addNumberProperty("fill", sqrt(b.n.toDouble() / (f * f)))
        return feature
    }

    private fun edge(f: Int, gx: Int, gy: Int, dir: Int): Feature {
        val w = Grid.lon(gx * f)
        val e = Grid.lon((gx + 1) * f)
        val n = Grid.lat(gy * f)
        val s = Grid.lat((gy + 1) * f)
        val pts = when (dir) {
            0 -> listOf(Point.fromLngLat(w, n), Point.fromLngLat(e, n))
            1 -> listOf(Point.fromLngLat(e, n), Point.fromLngLat(e, s))
            2 -> listOf(Point.fromLngLat(w, s), Point.fromLngLat(e, s))
            else -> listOf(Point.fromLngLat(w, n), Point.fromLngLat(w, s))
        }
        return Feature.fromGeometry(LineString.fromLngLats(pts))
    }

    /** Границы только между соседними заполненными блоками. */
    private fun borders(blocks: List<Block>, f: Int): List<Feature> {
        val have = HashSet<Long>()
        blocks.forEach { have.add(it.gx.toLong() shl 32 or (it.gy.toLong() and 0xffffffffL)) }
        val out = ArrayList<Feature>(blocks.size * 2)
        for (b in blocks) {
            for (d in 0..3) {
                val nx = b.gx + if (d == 1) 1 else if (d == 3) -1 else 0
                val ny = b.gy + if (d == 2) 1 else if (d == 0) -1 else 0
                if (have.contains(nx.toLong() shl 32 or (ny.toLong() and 0xffffffffL))) out.add(edge(f, b.gx, b.gy, d))
            }
        }
        return out
    }

    /** Сколько экранных точек занимает единица размера size при данном зуме. */
    private fun pxPerUnit(z: Double, size: Int) = 512.0 * 2.0.pow(z) / Grid.N / size

    /** Пересобирает геометрию уровней под текущий вид. Вызывать в главном потоке: стиль меняется только там. */
    suspend fun refresh(style: Style, z: Double, a: Cell, c: Cell, cfg: LodConfig, dao: WalkDao) {
        val k = cfg.chunkSize
        val sec = cfg.sectorSize
        val m = cfg.sectorChunks

        val showCells = pxPerUnit(z, 1) >= 2.0
        val showChunks = pxPerUnit(z, k) >= 4.0
        val showSectors = pxPerUnit(z, sec) >= 2.0

        val raw = if (showCells) withContext(Dispatchers.Default) {
            dao.cellsIn(a.x, c.x, a.y, c.y)
        } else emptyList()

        val chunks = if (showChunks) withContext(Dispatchers.Default) {
            dao.blocksIn(k, (a.x / k) * k, (c.x / k) * k + k - 1, (a.y / k) * k, (c.y / k) * k + k - 1)
        } else emptyList()

        val sectors = if (showSectors) withContext(Dispatchers.Default) {
            val raw = dao.blocksIn(sec, (a.x / sec) * sec, (c.x / sec) * sec + sec - 1,
                (a.y / sec) * sec, (c.y / sec) * sec + sec - 1)
            raw.groupBy { Block(it.gx / m, it.gy / m, 0) }
                .map { Block(it.key.gx, it.key.gy, it.value.sumOf { b -> b.n }) }
        } else emptyList()

        val cellFeatures = raw.map { cellFeature(it.x, it.y) }
        style.getSourceAs<GeoJsonSource>(CELLS)?.setGeoJson(FeatureCollection.fromFeatures(cellFeatures))
        if (System.currentTimeMillis() - lastDiag > 3000) {
            lastDiag = System.currentTimeMillis()
            Repo.events.tryEmit("MAP z=%.1f cells=%d chunks=%d sectors=%d".format(z, cellFeatures.size, chunks.size, sectors.size))
        }
        style.getSourceAs<GeoJsonSource>(CHUNKS)?.setGeoJson(
            FeatureCollection.fromFeatures(borders(chunks, k))
        )
        val polys = if (cfg.fillChunks) chunks.map { fill(it, k) } else emptyList<Feature>()
        style.getSourceAs<GeoJsonSource>(CHUNK_FILL)?.setGeoJson(FeatureCollection.fromFeatures(polys))
        style.getSourceAs<GeoJsonSource>(SECTORS)?.setGeoJson(
            FeatureCollection.fromFeatures(borders(sectors, sec))
        )
    }
}

/** Управление картой: масштаб, север, режим «следовать за пользователем». */
class MapController {
    var map: MapLibreMap? = null
    var pendingCenter = false
    val follow = MutableStateFlow(Follow.OFF)
    val bearing = MutableStateFlow(0f)
    val preview = MutableStateFlow<Location?>(null)
    private var client: FusedLocationProviderClient? = null
    private val cb = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) {
            r.lastLocation?.let { preview.value = it }
        }
    }

    fun zoomIn() { map?.animateCamera(CameraUpdateFactory.zoomIn()) }
    fun zoomOut() { map?.animateCamera(CameraUpdateFactory.zoomOut()) }
    fun resetNorth() { map?.animateCamera(CameraUpdateFactory.bearingTo(0.0)) }

    fun centerFirst(l: Location) {
        val m = map ?: return
        val ll = LatLng(l.latitude, l.longitude)
        val update = if (m.cameraPosition.zoom < 14.0) CameraUpdateFactory.newLatLngZoom(ll, 16.0)
        else CameraUpdateFactory.newLatLng(ll)
        m.animateCamera(update, 500)
    }

    fun centerOn(l: Location) {
        map?.animateCamera(CameraUpdateFactory.newLatLng(LatLng(l.latitude, l.longitude)), 500)
    }

    fun startPreview(ctx: Context) {
        if (client != null) return
        try {
            val c = LocationServices.getFusedLocationProviderClient(ctx)
            client = c
            c.lastLocation.addOnSuccessListener { l -> if (l != null) preview.value = l }
            c.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                .addOnSuccessListener { l -> if (l != null) preview.value = l }
            val req = LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 1000L)
                .setMinUpdateIntervalMillis(500L)
                .build()
            c.requestLocationUpdates(req, cb, Looper.getMainLooper())
        } catch (e: SecurityException) {
            client = null
        }
    }

    /** Быстрое первое приближение: последняя известная точка без запуска постоянного опроса. */
    fun warmUp(ctx: Context) {
        try {
            LocationServices.getFusedLocationProviderClient(ctx).lastLocation
                .addOnSuccessListener { l -> if (l != null && preview.value == null) preview.value = l }
        } catch (e: SecurityException) {
        }
    }

    fun stopPreview() {
        client?.removeLocationUpdates(cb)
        client = null
    }
}

/** Иконка сундука рисуется кодом, отдельные файлы не нужны. */
object ChestIcon {
    fun bitmap(): Bitmap {
        val s = 96
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            strokeJoin = Paint.Join.ROUND
        }
        val dark = Color.parseColor("#3e2208")
        val gold = Color.parseColor("#f1c40f")
        val goldDark = Color.parseColor("#7d6608")

        val body = RectF(12f, 46f, 84f, 82f)
        fill.color = Color.parseColor("#8d5524")
        c.drawRoundRect(body, 6f, 6f, fill)
        line.color = dark
        c.drawRoundRect(body, 6f, 6f, line)

        val lid = Path()
        lid.moveTo(12f, 46f)
        lid.lineTo(12f, 36f)
        lid.quadTo(48f, 4f, 84f, 36f)
        lid.lineTo(84f, 46f)
        lid.close()
        fill.color = Color.parseColor("#a9672c")
        c.drawPath(lid, fill)
        line.color = dark
        c.drawPath(lid, line)

        val band = RectF(40f, 19f, 56f, 82f)
        fill.color = gold
        c.drawRect(band, fill)
        line.color = goldDark
        line.strokeWidth = 3f
        c.drawRect(band, line)

        fill.color = gold
        c.drawCircle(48f, 60f, 8f, fill)
        line.color = goldDark
        c.drawCircle(48f, 60f, 8f, line)
        fill.color = goldDark
        c.drawCircle(48f, 60f, 2.6f, fill)
        return bmp
    }
}
