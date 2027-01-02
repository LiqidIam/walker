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
import kotlinx.coroutines.flow.MutableStateFlow
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/** Минимальный зум: масштаб страны, нужен только для навигации. */
const val MIN_ZOOM = 3.0

enum class Follow { OFF, CENTERED, FOLLOW }

/** Настройки укрупнения: размер чанка (клеток в стороне), размер сектора (чанков в стороне), пороги, заливка чанков. */
data class LodConfig(
    val k: Int = 16, val m: Int = 8,
    val chunkThr: Int = 2, val sectorThr: Int = 2,
    val fillChunks: Boolean = true
) {
    val chunkSize get() = k.coerceIn(2, 32)
    val sectorChunks get() = m.coerceIn(2, 32)
    val sectorSize get() = chunkSize * sectorChunks
    val t1 get() = THR[chunkThr.coerceIn(0, 4)]
    val t2 get() = THR[sectorThr.coerceIn(0, 4)]

    companion object {
        /** Множитель порога: больше — укрупнение начинается раньше (при более крупных клетках на экране). */
        val THR = doubleArrayOf(0.6, 0.8, 1.0, 1.25, 1.6)
        val THR_NAMES = listOf("Очень поздно", "Поздно", "Обычно", "Рано", "Очень рано")
    }
}

data class ChestCfg(val scale: Float = 1.5f, val fromZoom: Float = 10.5f)

/** Размер объекта в экранных точках (dp) -> зум, при котором он имеет такой размер. Не зависит от широты. */
private fun zFor(size: Int, px: Double) = ln(px * Grid.N / (512.0 * size)) / ln(2.0)

/** Таблица «размер единицы в dp -> значение» превращается в выражение, зависящее от зума. */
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

/**
 * Переход «мелкий уровень -> крупный», все числа в dp размера МЕЛКОЙ единицы на экране:
 * a — толстая граница крупного появляется (hi) и становится полной (lo); s — мелкие линии бледнеют и исчезают;
 * n — крупная граница становится обычной; fi — заливка крупного появляется; fo — заливка мелкого исчезает.
 */
private class Tr(
    val aHi: Double, val aLo: Double,
    val sHi: Double, val sMid: Double, val sEnd: Double,
    val nHi: Double, val nLo: Double,
    val fiHi: Double, val fiLo: Double,
    val foHi: Double, val foLo: Double
)
private val T1 = Tr(50.0, 28.0, 40.0, 8.0, 4.0, 14.0, 6.0, 14.0, 6.0, 10.0, 4.0)   // клетки -> чанки
private val T2 = Tr(22.0, 12.0, 16.0, 7.0, 4.0, 8.0, 4.0, 8.0, 4.0, 8.0, 4.0)      // чанки -> сектора

private fun buildLevels(c: LodConfig) = listOf(
    Level("sectors", c.sectorSize, 2.5, c.sectorChunks * T2.aHi * c.t2 * 1.05),
    Level("chunks", c.chunkSize, 3.0, c.chunkSize * T1.aHi * c.t1 * 1.05),
    Level("cells", 1, 3.0, 1.0e6)
)

object Lod {
    var config = LodConfig()
        private set
    var levels: List<Level> = buildLevels(LodConfig())
        private set

    private const val SECTORS = "sectors-edges"
    private const val CHUNKS = "chunks-edges"
    private const val CHUNK_FILL = "chunks-fill"

    fun configure(c: LodConfig) { config = c; levels = buildLevels(c) }

    private fun put(style: Style, layer: Layer) {
        if (style.getLayer("chests-s") != null) style.addLayerBelow(layer, "chests-s") else style.addLayer(layer)
    }

    fun reinstall(style: Style) {
        listOf("sectors-edges", "chunks-edges", "chunks-fill", "cells-line", "cells-fill")
            .forEach { if (style.getLayer(it) != null) style.removeLayer(it) }
        listOf("sectors-edges", "chunks-edges", "chunks-fill", "cells").forEach {
            if (style.getSource(it) != null) style.removeSource(it)
        }
        install(style)
    }

    fun install(style: Style) {
        val c = config
        val k = c.chunkSize; val sec = c.sectorSize; val m = c.sectorChunks
        val t1 = c.t1; val t2 = c.t2
        val empty = FeatureCollection.fromFeatures(emptyList<Feature>())
        listOf("cells", CHUNKS, SECTORS, CHUNK_FILL).forEach { style.addSource(GeoJsonSource(it, empty)) }
        val green = Color.parseColor("#2ecc71")
        val turquoise = Color.parseColor("#17c3b2")
        fun byFill() = Expression.interpolate(
            Expression.linear(), Expression.get("fill"),
            Expression.stop(0, Expression.color(turquoise)), Expression.stop(1, Expression.color(green))
        )
        val dark = "#145a32"

        // 1. Заливка чанков (если включена) — исчезает, когда проступают сектора
        put(style, FillLayer(CHUNK_FILL, CHUNK_FILL).withProperties(
            fillColor(byFill()),
            fillOpacity(interp(k, T2.foLo * t2 to 0f, T2.foHi * t2 to 0.45f, k * T1.fiLo * t1 to 0.45f, k * T1.fiHi * t1 to 0f))))
        // 2. Заливка клеток
        put(style, FillLayer("cells-fill", "cells").withProperties(
            fillColor("#2ecc71"),
            fillOpacity(interp(1, T1.foLo * t1 to 0f, T1.foHi * t1 to 0.45f))))
        // 3. Сетка клеток
        put(style, LineLayer("cells-line", "cells").withProperties(
            lineColor(dark),
            lineOpacity(interp(1, T1.sEnd * t1 to 0f, T1.sMid * t1 to 0.15f, T1.sHi * t1 to 0.9f, T1.sHi * 1.5 * t1 to 1f)),
            lineWidth(interp(1, T1.sEnd * t1 to 0.2f, T1.sMid * t1 to 0.5f, T1.sHi * t1 to 1.5f, 150.0 to 2f, 600.0 to 2.5f))))
        // 4. Границы между соседними чанками
        put(style, LineLayer(CHUNKS, CHUNKS).withProperties(
            lineColor(dark),
            lineOpacity(interp(k, T2.sEnd * t2 to 0f, T2.sMid * t2 to 0.1f, T2.sHi * t2 to 0.5f,
                k * T1.nLo * t1 to 1f, k * T1.aLo * t1 to 1f, k * T1.aHi * t1 to 0f)),
            lineWidth(interp(k, T2.sEnd * t2 to 0.2f, T2.sMid * t2 to 0.5f, T2.sHi * t2 to 1.3f,
                k * T1.nLo * t1 to 1.3f, k * T1.nHi * t1 to 2.6f, k * T1.aLo * t1 to 2.6f, k * T1.aHi * t1 to 1f))))
        // 5. Границы между соседними секторами
        put(style, LineLayer(SECTORS, SECTORS).withProperties(
            lineColor(dark),
            lineOpacity(interp(sec, 2.5 to 0f, 10.0 to 1f, m * T2.aLo * t2 to 1f, m * T2.aHi * t2 to 0f)),
            lineWidth(interp(sec, 2.5 to 0.6f, 10.0 to 1.3f, m * T2.nLo * t2 to 1.3f, m * T2.nHi * t2 to 2.6f,
                m * T2.aLo * t2 to 2.6f, m * T2.aHi * t2 to 1f))))
    }

    /** Цвет заливки зависит только от заполненности (корень — чтобы редкие блоки отличались заметнее). */
    fun fill(b: Block, f: Int): Feature {
        val w = Grid.lon(b.gx * f); val e = Grid.lon((b.gx + 1) * f)
        val n = Grid.lat(b.gy * f); val s = Grid.lat((b.gy + 1) * f)
        val poly = Polygon.fromLngLats(listOf(listOf(
            Point.fromLngLat(w, n), Point.fromLngLat(e, n), Point.fromLngLat(e, s), Point.fromLngLat(w, s), Point.fromLngLat(w, n))))
        val feature = Feature.fromGeometry(poly)
        feature.addNumberProperty("fill", sqrt(b.n.toDouble() / (f * f)))
        return feature
    }

    private fun edge(f: Int, gx: Int, gy: Int, dir: Int): Feature {
        val w = Grid.lon(gx * f); val e = Grid.lon((gx + 1) * f)
        val n = Grid.lat(gy * f); val s = Grid.lat((gy + 1) * f)
        val pts = when (dir) {
            0 -> listOf(Point.fromLngLat(w, n), Point.fromLngLat(e, n))
            1 -> listOf(Point.fromLngLat(e, n), Point.fromLngLat(e, s))
            2 -> listOf(Point.fromLngLat(w, s), Point.fromLngLat(e, s))
            else -> listOf(Point.fromLngLat(w, n), Point.fromLngLat(w, s))
        }
        return Feature.fromGeometry(org.maplibre.geojson.LineString.fromLngLats(pts))
    }

    /** Границы только между соседними заполненными блоками: «сетка», а не рамка вокруг прогулки. */
    private fun borders(blocks: List<Block>, f: Int): List<Feature> {
        val have = HashSet<Long>()
        for (b in blocks) have.add(b.gx.toLong() shl 32 or (b.gy.toLong() and 0xffffffffL))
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

    /** Пересобирает геометрию уровней для текущего вида. */
    suspend fun refresh(style: Style, z: Double, a: Cell, c: Cell, cfg: LodConfig, dao: WalkDao) {
        val k = cfg.chunkSize; val sec = cfg.sectorSize; val m = cfg.sectorChunks
        val chunkLevel = levels[1]; val sectorLevel = levels[0]
        val cellsSrc = style.getSourceAs<GeoJsonSource>("cells")
        if (z < chunkLevel.minZoom || z > chunkLevel.maxZoom) cellsSrc?.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
        else {
            val blocks = dao.blocksIn(1, a.x, c.x, a.y, c.y)
            cellsSrc?.setGeoJson(FeatureCollection.fromFeatures(blocks.map { fill(it, 1) }))
        }
        val chunkSrc = style.getSourceAs<GeoJsonSource>(CHUNKS)
        val chunkFillSrc = style.getSourceAs<GeoJsonSource>(CHUNK_FILL)
        val needChunks = z >= chunkLevel.minZoom && z <= chunkLevel.maxZoom
        if (!needChunks) {
            chunkSrc?.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
            chunkFillSrc?.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
        } else {
            val blocks = dao.blocksIn(k, (a.x / k) * k, (c.x / k) * k + k - 1, (a.y / k) * k, (c.y / k) * k + k - 1)
            chunkSrc?.setGeoJson(FeatureCollection.fromFeatures(borders(blocks, k)))
            chunkFillSrc?.setGeoJson(FeatureCollection.fromFeatures(if (cfg.fillChunks) blocks.map { fill(it, k) } else emptyList()))
        }
        val secSrc = style.getSourceAs<GeoJsonSource>(SECTORS)
        if (z < sectorLevel.minZoom || z > sectorLevel.maxZoom) secSrc?.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
        else {
            val blocks = dao.blocksIn(sec, (a.x / sec) * sec, (c.x / sec) * sec + sec - 1, (a.y / sec) * sec, (c.y / sec) * sec + sec - 1)
            val agg = blocks.groupBy { Block(it.gx / m, it.gy / m, 0) }.map { Block(it.key.gx, it.key.gy, it.value.sumOf { b -> b.n }) }
            secSrc?.setGeoJson(FeatureCollection.fromFeatures(borders(agg, sec)))
        }
    }
}

/** Управление картой извне: масштаб, север, режим «следовать за пользователем». */
class MapController {
    var map: MapLibreMap? = null
    var pendingCenter = false
    val follow = MutableStateFlow(Follow.OFF)
    val bearing = MutableStateFlow(0f)
    val preview = MutableStateFlow<Location?>(null)
    private var client: FusedLocationProviderClient? = null
    private val cb = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) { r.lastLocation?.let { preview.value = it } }
    }

    fun zoomIn() { map?.animateCamera(CameraUpdateFactory.zoomIn()) }
    fun zoomOut() { map?.animateCamera(CameraUpdateFactory.zoomOut()) }
    fun resetNorth() { map?.animateCamera(CameraUpdateFactory.bearingTo(0.0)) }

    /** Центрирует на пользователе; если карта сильно отдалена, приближает. */
    fun centerFirst(l: Location) {
        val m = map ?: return
        val ll = LatLng(l.latitude, l.longitude)
        val update = if (m.cameraPosition.zoom < 14.0) CameraUpdateFactory.newLatLngZoom(ll, 16.0) else CameraUpdateFactory.newLatLng(ll)
        m.animateCamera(update, 500)
    }

    /** Следование: масштаб не меняется. */
    fun centerOn(l: Location) {
        map?.animateCamera(CameraUpdateFactory.newLatLng(LatLng(l.latitude, l.longitude)), 500)
    }

    /** Пока прогулка не идёт, местоположение для кнопки берём из короткого опроса GPS. */
    fun startPreview(ctx: Context) {
        if (client != null) return
        try {
            val c = LocationServices.getFusedLocationProviderClient(ctx)
            client = c
            c.requestLocationUpdates(LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 2000L).build(), cb, Looper.getMainLooper())
        } catch (e: SecurityException) { client = null }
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
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; strokeJoin = Paint.Join.ROUND }
        val dark = Color.parseColor("#3e2208")
        val gold = Color.parseColor("#f1c40f")
        val goldDark = Color.parseColor("#7d6608")

        val body = RectF(12f, 46f, 84f, 82f)
        fill.color = Color.parseColor("#8d5524"); c.drawRoundRect(body, 6f, 6f, fill)
        line.color = dark; c.drawRoundRect(body, 6f, 6f, line)

        val lid = Path().apply {
            moveTo(12f, 46f); lineTo(12f, 36f); quadTo(48f, 4f, 84f, 36f); lineTo(84f, 46f); close()
        }
        fill.color = Color.parseColor("#a9672c"); c.drawPath(lid, fill)
        line.color = dark; c.drawPath(lid, line)

        val band = RectF(40f, 19f, 56f, 82f)
        fill.color = gold; c.drawRect(band, fill)
        line.color = goldDark; line.strokeWidth = 3f; c.drawRect(band, line)

        fill.color = gold; c.drawCircle(48f, 60f, 8f, fill)
        line.color = goldDark; c.drawCircle(48f, 60f, 8f, line)
        fill.color = goldDark; c.drawCircle(48f, 60f, 2.6f, fill)
        return bmp
    }
}
