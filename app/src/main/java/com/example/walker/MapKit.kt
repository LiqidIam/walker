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

/** Размер объекта в экранных точках (dp) -> зум, при котором он имеет такой размер. Не зависит от широты. */
private fun zFor(size: Int, px: Double) = ln(px * Grid.N / (512.0 * size)) / ln(2.0)

/** Таблица «размер единицы в dp -> значение» превращается в выражение, зависящее от зума. */
private fun interp(size: Int, vararg pts: Pair<Double, Float>): Expression {
    val stops = pts.map { zFor(size, it.first) to it.second }.sortedBy { it.first }
        .map { Expression.stop(it.first, it.second) }.toTypedArray()
    return Expression.interpolate(Expression.linear(), Expression.zoom(), *stops)
}

class Level(val id: String, val size: Int, minU: Double, maxU: Double) {
    val minZoom = zFor(size, minU)
    val maxZoom = zFor(size, maxU)
}

/**
 * Три уровня сетки: клетки (1), чанки (4x4), сектора (32x32).
 * Все переходы заданы таблицами ниже: u — размер единицы уровня на экране в dp.
 * Чтобы поменять плавность или пороги, достаточно поправить числа в install().
 */
object Lod {
    val levels = listOf(
        Level("sectors", 32, 2.5, 190.0),
        Level("chunks", 4, 3.0, 210.0),
        Level("cells", 1, 3.0, 1.0e6)
    )

    fun install(style: Style) {
        val empty = FeatureCollection.fromFeatures(emptyList<Feature>())
        levels.forEach { style.addSource(GeoJsonSource(it.id, empty)) }
        val green = Color.parseColor("#2ecc71")
        val turquoise = Color.parseColor("#17c3b2")
        fun byFill() = Expression.interpolate(
            Expression.linear(), Expression.get("fill"),
            Expression.stop(0, Expression.color(turquoise)), Expression.stop(1, Expression.color(green))
        )
        val dark = "#145a32"

        // Заливки: сначала самые крупные
        style.addLayer(FillLayer("sectors-fill", "sectors").withProperties(
            fillColor(byFill()), fillOpacity(interp(32, 2.5 to 0f, 10.0 to 0.45f, 32.0 to 0.45f, 64.0 to 0f))))
        style.addLayer(FillLayer("chunks-fill", "chunks").withProperties(
            fillColor(byFill()), fillOpacity(interp(4, 4.0 to 0f, 8.0 to 0.45f, 24.0 to 0.45f, 56.0 to 0f))))
        style.addLayer(FillLayer("cells-fill", "cells").withProperties(
            fillColor("#2ecc71"), fillOpacity(interp(1, 4.0 to 0f, 10.0 to 0.45f))))

        // Линии: сверху самые крупные
        style.addLayer(LineLayer("cells-line", "cells").withProperties(
            lineColor(dark),
            lineOpacity(interp(1, 4.0 to 0f, 8.0 to 0.15f, 40.0 to 0.9f, 60.0 to 1f)),
            lineWidth(interp(1, 4.0 to 0.2f, 8.0 to 0.5f, 40.0 to 1.5f, 150.0 to 2f, 600.0 to 2.5f))))
        style.addLayer(LineLayer("chunks-line", "chunks").withProperties(
            lineColor(dark),
            lineOpacity(interp(4, 4.0 to 0f, 7.0 to 0.15f, 16.0 to 0.9f, 24.0 to 1f, 112.0 to 1f, 200.0 to 0f)),
            lineWidth(interp(4, 4.0 to 0.2f, 7.0 to 0.5f, 16.0 to 1.3f, 24.0 to 1.3f, 56.0 to 2.6f, 112.0 to 2.6f, 200.0 to 1f))))
        style.addLayer(LineLayer("sectors-line", "sectors").withProperties(
            lineColor(dark),
            lineOpacity(interp(32, 2.5 to 0f, 10.0 to 1f, 96.0 to 1f, 176.0 to 0f)),
            lineWidth(interp(32, 2.5 to 0.6f, 10.0 to 1.3f, 32.0 to 1.3f, 64.0 to 2.6f, 96.0 to 2.6f, 176.0 to 1f))))
    }

    /** Цвет блока определяется только заполненностью (корень — чтобы редкие блоки отличались заметнее). */
    fun feature(b: Block, f: Int): Feature {
        val w = Grid.lon(b.gx * f); val e = Grid.lon((b.gx + 1) * f)
        val n = Grid.lat(b.gy * f); val s = Grid.lat((b.gy + 1) * f)
        val poly = Polygon.fromLngLats(listOf(listOf(
            Point.fromLngLat(w, n), Point.fromLngLat(e, n), Point.fromLngLat(e, s), Point.fromLngLat(w, s), Point.fromLngLat(w, n))))
        val feature = Feature.fromGeometry(poly)
        feature.addNumberProperty("fill", sqrt(b.n.toDouble() / (f * f)))
        return feature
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
