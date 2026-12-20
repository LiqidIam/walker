package com.example.walker

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import java.time.LocalDate

const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"

class MainActivity : ComponentActivity() {
    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.ACCESS_FINE_LOCATION] == true || r[Manifest.permission.ACCESS_COARSE_LOCATION] == true)
            startForegroundService(Intent(this, TrackingService::class.java))
        else Toast.makeText(this, "Нужен доступ к геолокации", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Repo.init(this)
        setContent {
            MaterialTheme {
                val ctx = LocalContext.current
                LaunchedEffect(Unit) { Repo.events.collect { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() } }
                Box(Modifier.fillMaxSize()) {
                    WalkMap(Modifier.fillMaxSize())
                    Hud(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(8.dp))
                    val tracking by Repo.tracking.collectAsState()
                    Button(
                        onClick = { if (tracking) stopService(Intent(this@MainActivity, TrackingService::class.java)) else start() },
                        modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(24.dp)
                    ) { Text(if (tracking) "Закончить прогулку" else "Начать прогулку") }
                }
            }
        }
    }

    private fun start() {
        val p = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS)
        askPerms.launch(p.toTypedArray())
    }
}

@Composable
fun Hud(modifier: Modifier) {
    val profile by Repo.dao.profile().collectAsState(null)
    val cells by Repo.dao.count().collectAsState(0)
    val xp = profile?.xp ?: 0
    val lvl = Game.level(xp)
    val from = Game.xpAt(lvl); val to = Game.xpAt(lvl + 1)
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("Уровень $lvl  ·  монеты: ${profile?.coins ?: 0}  ·  клеток: $cells")
            LinearProgressIndicator(progress = { ((xp - from).toFloat() / (to - from)).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            Text("XP $xp / $to", style = MaterialTheme.typography.labelSmall)
        }
    }
}

private fun emptyFc() = FeatureCollection.fromFeatures(emptyList<Feature>())

@Composable
fun WalkMap(modifier: Modifier) {
    val ctx = LocalContext.current
    val mapView = remember { MapLibre.getInstance(ctx); MapView(ctx).apply { onCreate(null) } }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    val idle = remember { MutableStateFlow(0) }
    val owner = ctx as ComponentActivity

    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> {}
            }
        }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }

    LaunchedEffect(Unit) {
        mapView.getMapAsync { m ->
            m.cameraPosition = org.maplibre.android.camera.CameraPosition.Builder().target(LatLng(56.3269, 44.0059)).zoom(15.0).build()
            m.setStyle(STYLE_URL) { style ->
                style.addSource(GeoJsonSource("cells", emptyFc()))
                style.addSource(GeoJsonSource("chests", emptyFc()))
                style.addSource(GeoJsonSource("me", emptyFc()))
                style.addLayer(FillLayer("cells-fill", "cells").withProperties(fillColor("#2ecc71"), fillOpacity(0.45f), fillOutlineColor("#1e8449")))
                style.addLayer(CircleLayer("chests-c", "chests").withProperties(circleRadius(9f), circleColor("#f1c40f"), circleStrokeColor("#7d6608"), circleStrokeWidth(2f)))
                style.addLayer(CircleLayer("me-c", "me").withProperties(circleRadius(8f), circleColor("#2980b9"), circleStrokeColor("#ffffff"), circleStrokeWidth(3f)))
                m.addOnCameraIdleListener { idle.update { it + 1 } }
                map = m
            }
        }
    }

    val m = map
    if (m != null) {
        LaunchedEffect(m) {
            merge(idle.map { }, Repo.dao.count().map { }, Repo.events.map { }).collectLatest { refresh(m) }
        }
        LaunchedEffect(m) {
            var first = true
            Repo.last.filterNotNull().collect { l ->
                m.style?.getSourceAs<GeoJsonSource>("me")?.setGeoJson(Point.fromLngLat(l.longitude, l.latitude))
                if (first) { first = false; m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(l.latitude, l.longitude), 16.0)) }
            }
        }
    }
    AndroidView(factory = { mapView }, modifier = modifier)
}

private suspend fun refresh(m: MapLibreMap) {
    val style = m.style ?: return
    val cellsSrc = style.getSourceAs<GeoJsonSource>("cells") ?: return
    val chestSrc = style.getSourceAs<GeoJsonSource>("chests") ?: return
    if (m.cameraPosition.zoom < 13.0) { cellsSrc.setGeoJson(emptyFc()); chestSrc.setGeoJson(emptyFc()); return }
    val b = m.projection.visibleRegion.latLngBounds
    val a = Grid.cellOf(b.latitudeNorth, b.longitudeWest)
    val c = Grid.cellOf(b.latitudeSouth, b.longitudeEast)
    val cells = Repo.dao.cellsIn(a.x, c.x, a.y, c.y)
    val done = Repo.dao.collectedIds().toSet()
    val (cf, kf) = withContext(Dispatchers.Default) {
        val cf = cells.map {
            val w = Grid.lon(it.x); val e = Grid.lon(it.x + 1); val n = Grid.lat(it.y); val s = Grid.lat(it.y + 1)
            Feature.fromGeometry(Polygon.fromLngLats(listOf(listOf(
                Point.fromLngLat(w, n), Point.fromLngLat(e, n), Point.fromLngLat(e, s), Point.fromLngLat(w, s), Point.fromLngLat(w, n)))))
        }
        val kf = Chests.inCells(a, c, LocalDate.now().toEpochDay()).filter { it.id !in done }
            .map { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) }
        cf to kf
    }
    cellsSrc.setGeoJson(FeatureCollection.fromFeatures(cf))
    chestSrc.setGeoJson(FeatureCollection.fromFeatures(kf))
}
