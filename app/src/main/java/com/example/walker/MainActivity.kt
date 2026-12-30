package com.example.walker

import android.Manifest
import android.content.Intent
import android.os.Build
import android.net.Uri
import android.provider.Settings
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import android.os.Bundle
import androidx.compose.foundation.clickable
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import android.view.Gravity
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.graphics.Color
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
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

    private var pendingImport by mutableStateOf<Uri?>(null)

    private fun toast(s: String) = runOnUiThread { Toast.makeText(this, s, Toast.LENGTH_LONG).show() }

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) Repo.scope.launch {
            toast(try { Backup.exportTo(this@MainActivity, uri); "Прогресс сохранён" } catch (e: Exception) { "Не удалось сохранить прогресс" })
        }
    }
    private val logExportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) Repo.scope.launch {
            toast(try { Diag.exportTo(this@MainActivity, uri); "Журнал сохранён" } catch (e: Exception) { "Не удалось сохранить журнал" })
        }
    }
    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pendingImport = uri
    }

    private fun doImport(uri: Uri, replace: Boolean) {
        pendingImport = null
        Repo.scope.launch {
            toast(try { "Импортировано клеток: " + Backup.importFrom(this@MainActivity, uri, replace) } catch (e: Exception) { "Не удалось импортировать: ${e.message}" })
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Repo.init(this)
        WalkState.checkOnLaunch(this, Repo.tracking.value)
        setContent {
            MaterialTheme {
                val ctx = LocalContext.current
                var menu by remember { mutableStateOf(false) }
                var news by remember { mutableStateOf(false) }
                var hideUpdate by remember { mutableStateOf(false) }
                val upd by Updater.available.collectAsState()
                val prog by Updater.progress.collectAsState()
                val tracking by Repo.tracking.collectAsState()
                val gpsMs by Repo.gpsMs.collectAsState()
                var gps by remember { mutableStateOf(false) }
                var settings by remember { mutableStateOf(false) }
                val showN by Repo.showNotif.collectAsState()
                val pinN by Repo.pinNotif.collectAsState()
                var status by remember { mutableStateOf(false) }
                var logShow by remember { mutableStateOf(false) }
                var checks by remember { mutableStateOf(emptyList<Check>()) }
                val logLines by Diag.recent.collectAsState()
                val problems = checks.count { !it.ok }
                val act = ctx as ComponentActivity
                DisposableEffect(Unit) {
                    val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) checks = SystemCheck.run(ctx) }
                    act.lifecycle.addObserver(o)
                    onDispose { act.lifecycle.removeObserver(o) }
                }
                LaunchedEffect(showN) { checks = SystemCheck.run(ctx) }
                LaunchedEffect(Unit) { Repo.events.collect { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() } }
                LaunchedEffect(Unit) { Updater.check(ctx, false) }
                Box(Modifier.fillMaxSize()) {
                    WalkMap(Modifier.fillMaxSize())
                    Hud(
                        modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(8.dp),
                        warnings = problems, onWarn = { status = true }, onMenu = { menu = true }
                    )
                    BottomBar(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 24.dp),
                        left = { VersionLabel(Updater.currentName(ctx)) { news = true } }
                    ) {
                        Button(
                            onClick = {
                                if (tracking) stopService(Intent(this@MainActivity, TrackingService::class.java))
                                else {
                                    if (problems > 0) toast("Есть замечания к настройкам телефона, см. «Состояние системы» в меню")
                                    start()
                                }
                            },
                            border = BorderStroke(2.dp, Color(0xFF1B5E20))
                        ) { Text(if (tracking) "Закончить прогулку" else "Начать прогулку", maxLines = 2, textAlign = TextAlign.Center) }
                    }
                }
                if (menu) MenuDialog(
                    onDismiss = { menu = false },
                    onExport = { menu = false; exportLauncher.launch("walker-progress.json") },
                    onImport = { menu = false; importLauncher.launch(arrayOf("*/*")) },
                    onCheck = {
                        menu = false
                        Repo.scope.launch {
                            val msg = Updater.check(ctx, true)
                            hideUpdate = false
                            if (msg != null) toast(msg)
                        }
                    },
                    onNews = { menu = false; news = true },
                    onSettings = { menu = false; settings = true },
                    statusLabel = if (problems > 0) "Состояние системы (⚠ $problems)" else "Состояние системы",
                    onStatus = { menu = false; status = true }
                )
                if (settings) SettingsDialog(
                    gpsLabel = gpsText(gpsMs), onGps = { gps = true },
                    show = showN, onShow = { Repo.setShowNotif(ctx, it) },
                    pin = pinN, onPin = { Repo.setPinNotif(ctx, it) },
                    notifEnabled = checks.none { it.title == "Уведомления" && !it.ok },
                    onOpenNotif = {
                        try { startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)) }
                        catch (e: Exception) { startActivity(SystemCheck.appDetails(ctx)) }
                    },
                    onDismiss = { settings = false }
                )
                if (status) StatusDialog(
                    checks = checks,
                    onAction = { c ->
                        try { startActivity(c.intent) } catch (e: Exception) { startActivity(SystemCheck.appDetails(ctx)) }
                    },
                    onDismissIssue = { WalkState.dismissInterrupted(ctx); checks = SystemCheck.run(ctx) },
                    onShowLog = { status = false; logShow = true },
                    onExportLog = { logExportLauncher.launch("walker-log.txt") },
                    onClearLog = { Diag.clear() },
                    onDismiss = { status = false }
                )
                if (logShow) LogDialog(logLines) { logShow = false }
                if (gps) GpsDialog(gpsMs, onPick = { Repo.setGpsInterval(ctx, it) }, onDismiss = { gps = false })
                if (news) {
                    val text = remember { ctx.assets.open("changelog.txt").bufferedReader().use { it.readText() } }
                    NewsDialog(Updater.currentName(ctx), text) { news = false }
                }
                val u = upd
                if (u != null && !hideUpdate) UpdateDialog(
                    info = u, progress = prog,
                    onInstall = { Repo.scope.launch { Updater.updateNow(this@MainActivity, u) } },
                    onDismiss = { hideUpdate = true }
                )
                val pi = pendingImport
                if (pi != null) ImportDialog(
                    onMerge = { doImport(pi, false) },
                    onReplace = { doImport(pi, true) },
                    onDismiss = { pendingImport = null }
                )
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
fun Hud(modifier: Modifier, warnings: Int, onWarn: () -> Unit, onMenu: () -> Unit) {
    val profile by Repo.dao.profile().collectAsState(null)
    val cells by Repo.dao.count().collectAsState(0)
    val xp = profile?.xp ?: 0
    val lvl = Game.level(xp)
    val from = Game.xpAt(lvl); val to = Game.xpAt(lvl + 1)
    Card(
        modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
        border = BorderStroke(1.5.dp, Color(0xFF424242))
    ) {
        Row(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(top = 4.dp)) {
                Text("Уровень $lvl", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Монеты: ${profile?.coins ?: 0}  ·  клеток: $cells", maxLines = 2, overflow = TextOverflow.Ellipsis)
                LinearProgressIndicator(progress = { ((xp - from).toFloat() / (to - from)).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp), trackColor = Color(0xFF9E9E9E))
                Text("XP $xp / $to", style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (warnings > 0) {
                    Text(
                        "⚠ Проверьте настройки телефона ($warnings)", style = MaterialTheme.typography.labelMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp).clickable(onClick = onWarn)
                    )
                }
            }
            Box(Modifier.size(48.dp).clickable(onClick = onMenu), contentAlignment = Alignment.Center) {
                Text("⋮", fontSize = 24.sp)
            }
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
            m.setMinZoomPreference(MIN_ZOOM)
            val d = ctx.resources.displayMetrics.density
            m.uiSettings.compassGravity = Gravity.BOTTOM or Gravity.END
            m.uiSettings.setCompassMargins(0, 0, (12 * d).toInt(), (120 * d).toInt())
            m.setStyle(STYLE_URL) { style ->
                style.addSource(GeoJsonSource("cells", emptyFc()))
                style.addSource(GeoJsonSource("chests", emptyFc()))
                style.addSource(GeoJsonSource("me", emptyFc()))
                style.addLayer(FillLayer("cells-fill", "cells").withProperties(fillColor("#2ecc71"), fillOpacity(0.45f)))
                style.addLayer(LineLayer("cells-line", "cells").withProperties(
                    lineColor("#145a32"),
                    lineWidth(Expression.interpolate(Expression.linear(), Expression.zoom(),
                        Expression.stop(11, 0.6f), Expression.stop(15, 1.2f), Expression.stop(19, 2.2f)))))
                style.addLayer(CircleLayer("chests-c", "chests").withProperties(
                    circleRadius(Expression.interpolate(Expression.linear(), Expression.zoom(),
                        Expression.stop(11, 3.5f), Expression.stop(14, 6f), Expression.stop(17, 11f), Expression.stop(19, 16f))),
                    circleColor("#f1c40f"), circleStrokeColor("#7d6608"), circleStrokeWidth(2f)))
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

const val MIN_ZOOM = 10.8

private suspend fun refresh(m: MapLibreMap) {
    val style = m.style ?: return
    val cellsSrc = style.getSourceAs<GeoJsonSource>("cells") ?: return
    val chestSrc = style.getSourceAs<GeoJsonSource>("chests") ?: return
    val b = m.projection.visibleRegion.latLngBounds
    val a = Grid.cellOf(b.latitudeNorth, b.longitudeWest)
    val c = Grid.cellOf(b.latitudeSouth, b.longitudeEast)
    val lat = (b.latitudeNorth + b.latitudeSouth) / 2
    val cellPx = Grid.cellMeters(lat) / m.projection.getMetersPerPixelAtLatitude(lat)
    var f = 1
    while (cellPx * f < 4.0 && f < 4096) f *= 2
    val blocks = Repo.dao.blocksIn(f, a.x, c.x, a.y, c.y)
    val done = Repo.dao.collectedIds().toSet()
    val chunks = ((c.x - a.x) / Game.CHUNK + 2).toLong() * ((c.y - a.y) / Game.CHUNK + 2)
    val (cf, kf) = withContext(Dispatchers.Default) {
        val cf = blocks.map {
            val w = Grid.lon(it.gx * f); val e = Grid.lon((it.gx + 1) * f)
            val n = Grid.lat(it.gy * f); val s = Grid.lat((it.gy + 1) * f)
            Feature.fromGeometry(Polygon.fromLngLats(listOf(listOf(
                Point.fromLngLat(w, n), Point.fromLngLat(e, n), Point.fromLngLat(e, s), Point.fromLngLat(w, s), Point.fromLngLat(w, n)))))
        }
        val kf = if (chunks > 6000) emptyList() else
            Chests.inCells(a, c, LocalDate.now().toEpochDay()).filter { it.id !in done }
                .map { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) }
        cf to kf
    }
    cellsSrc.setGeoJson(FeatureCollection.fromFeatures(cf))
    chestSrc.setGeoJson(FeatureCollection.fromFeatures(kf))
}
