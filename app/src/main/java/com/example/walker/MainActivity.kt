package com.example.walker

import android.Manifest
import android.content.Intent
import android.os.Build
import android.net.Uri
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.maps.Style
import kotlin.math.abs
import kotlin.math.hypot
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
                val controller = remember { MapController() }
                val follow by controller.follow.collectAsState()
                val bearing by controller.bearing.collectAsState()
                LaunchedEffect(Unit) { controller.warmUp(ctx) }
                LaunchedEffect(Unit) {
                    combine(controller.follow, Repo.tracking) { f, t -> f != Follow.OFF && !t }
                        .distinctUntilChanged()
                        .collect { need -> if (need) controller.startPreview(ctx) else controller.stopPreview() }
                }
                DisposableEffect(Unit) {
                    val host = ctx as ComponentActivity
                    val ob = LifecycleEventObserver { _, e ->
                        when (e) {
                            Lifecycle.Event.ON_STOP -> controller.stopPreview()
                            Lifecycle.Event.ON_RESUME -> {
                                if (controller.follow.value != Follow.OFF && !Repo.tracking.value) controller.startPreview(ctx)
                                if (controller.follow.value == Follow.FOLLOW) (Repo.last.value ?: controller.preview.value)?.let { controller.centerOn(it) }
                            }
                            else -> {}
                        }
                    }
                    host.lifecycle.addObserver(ob)
                    onDispose { host.lifecycle.removeObserver(ob) }
                }
                var menu by remember { mutableStateOf(false) }
                var news by remember { mutableStateOf(false) }
                var hideUpdate by remember { mutableStateOf(false) }
                val upd by Updater.available.collectAsState()
                val prog by Updater.progress.collectAsState()
                val tracking by Repo.tracking.collectAsState()
                val gpsMs by Repo.gpsMs.collectAsState()
                var gps by remember { mutableStateOf(false) }
                var settings by remember { mutableStateOf(false) }
                val pinN by Repo.pinNotif.collectAsState()
                val leftN by Repo.leftHanded.collectAsState()
                val lodCfg by Repo.lod.collectAsState()
                val chestCfg by Repo.chest.collectAsState()
                var chestDlg by remember { mutableStateOf(false) }
                var lodDlg by remember { mutableStateOf(false) }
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
                LaunchedEffect(Unit) { checks = SystemCheck.run(ctx) }
                LaunchedEffect(Unit) { Repo.events.collect { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() } }
                LaunchedEffect(Unit) { Updater.check(ctx, false) }
                Box(Modifier.fillMaxSize()) {
                    WalkMap(Modifier.fillMaxSize(), controller)
                    Hud(
                        modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(8.dp),
                        warnings = problems, onWarn = { status = true }, leftHanded = leftN, onMenu = { menu = true }
                    )
                    BottomBar(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 24.dp),
                        mirrored = leftN,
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
                    Column(
                        Modifier.align(if (leftN) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        MapButton(onClick = { controller.zoomIn() }) { Text("+", fontSize = 22.sp, color = Color(0xFF212121)) }
                        MapButton(onClick = { controller.zoomOut() }) { Text("−", fontSize = 22.sp, color = Color(0xFF212121)) }
                        Spacer(Modifier.height(8.dp))
                        MapButton(
                            onClick = { onLocationClick(controller) },
                            selected = follow == Follow.FOLLOW,
                            accent = follow == Follow.CENTERED
                        ) {
                            LocationIcon(
                                when (follow) {
                                    Follow.FOLLOW -> Color.White
                                    Follow.CENTERED -> MaterialTheme.colorScheme.primary
                                    Follow.OFF -> Color(0xFF212121)
                                }
                            )
                        }
                        MapButton(onClick = { controller.resetNorth() }) { CompassIcon(bearing) }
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
                    pin = pinN, onPin = { Repo.setPinNotif(ctx, it) },
                    leftHanded = leftN, onLeftHanded = { Repo.setLeftHanded(ctx, it) }, onLod = { lodDlg = true }, onChest = { chestDlg = true },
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
                if (lodDlg) LodDialog(lodCfg, onApply = { Repo.setLod(ctx, it) }, onDismiss = { lodDlg = false })
                if (chestDlg) ChestDialog(chestCfg, onApply = { Repo.setChest(ctx, it) }, onDismiss = { chestDlg = false })
                if (gps) GpsDialog(gpsMs, onPick = { Repo.setGpsInterval(ctx, it) }, onDismiss = { gps = false })
                if (news) {
                    val text = remember { ctx.assets.open("changelog.txt").bufferedReader().use { it.readText() } }
                    NewsDialog(text) { news = false }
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

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** 1-е нажатие: центр, 2-е: следовать, 3-е: выключить. */
    private fun onLocationClick(c: MapController) {
        when (c.follow.value) {
            Follow.OFF -> {
                if (!hasLocationPermission()) { toast("Нет доступа к геолокации. Загляните в «Состояние системы» в меню"); return }
                c.follow.value = Follow.CENTERED
                val l = Repo.last.value ?: c.preview.value
                if (l != null) c.centerFirst(l) else { c.pendingCenter = true; toast("Определяем местоположение…") }
            }
            Follow.CENTERED -> {
                c.follow.value = Follow.FOLLOW
                (Repo.last.value ?: c.preview.value)?.let { c.centerOn(it) }
            }
            Follow.FOLLOW -> c.follow.value = Follow.OFF
        }
    }

    private fun start() {
        val p = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS)
        askPerms.launch(p.toTypedArray())
    }
}

@Composable
fun Hud(modifier: Modifier, warnings: Int, onWarn: () -> Unit, leftHanded: Boolean, onMenu: () -> Unit) {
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
        Row(
            Modifier.padding(start = if (leftHanded) 4.dp else 12.dp, top = 8.dp, bottom = 8.dp, end = if (leftHanded) 12.dp else 4.dp),
            verticalAlignment = Alignment.Top
        ) {
            if (leftHanded) MenuDots(onMenu)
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
            if (!leftHanded) MenuDots(onMenu)
        }
    }
}

private fun emptyFc() = FeatureCollection.fromFeatures(emptyList<Feature>())

@Composable
fun WalkMap(modifier: Modifier, controller: MapController) {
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
            m.uiSettings.isCompassEnabled = false
            m.setStyle(STYLE_URL) { style ->
                Lod.configure(Repo.lod.value)
                Lod.install(style)
                style.addImage("chest", ChestIcon.bitmap())
                style.addSource(GeoJsonSource("chests", emptyFc()))
                style.addSource(GeoJsonSource("me", emptyFc()))
                style.addLayer(SymbolLayer("chests-s", "chests").withProperties(
                    iconImage("chest"),
                    iconAllowOverlap(true), iconIgnorePlacement(true)))
                applyChestProps(style, Repo.chest.value)
                style.addLayer(CircleLayer("me-c", "me").withProperties(circleRadius(8f), circleColor("#2980b9"), circleStrokeColor("#ffffff"), circleStrokeWidth(3f)))

                var gestureStart: LatLng? = null
                m.addOnCameraMoveStartedListener { reason ->
                    if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) gestureStart = m.cameraPosition.target
                }
                m.addOnCameraMoveListener { controller.bearing.value = m.cameraPosition.bearing.toFloat() }
                m.addOnCameraIdleListener {
                    idle.update { it + 1 }
                    val gs = gestureStart
                    if (gs != null) {
                        gestureStart = null
                        if (controller.follow.value != Follow.OFF) {
                            val pt = m.projection.toScreenLocation(gs)
                            val dx = (pt.x - mapView.width / 2f).toDouble()
                            val dy = (pt.y - mapView.height / 2f).toDouble()
                            if (hypot(dx, dy) > 24.0) controller.follow.value = Follow.OFF
                        }
                    }
                }
                controller.map = m
                map = m
            }
        }
    }

    val m = map
    if (m != null) {
        LaunchedEffect(m) {
            Repo.chest.collect { applyChestProps(m.style, it) }
        }
        LaunchedEffect(m) {
            Repo.lod.collect { cfg ->
                if (cfg != Lod.config) {
                    Lod.configure(cfg)
                    m.style?.let { Lod.reinstall(it) }
                    idle.update { it + 1 }
                }
            }
        }
        LaunchedEffect(m) {
            merge(idle.map { }, Repo.dao.count().map { }, Repo.events.map { }).collectLatest { refresh(m) }
        }
        LaunchedEffect(m) {
            var first = true
            merge(Repo.last.filterNotNull(), controller.preview.filterNotNull()).collect { l ->
                m.style?.getSourceAs<GeoJsonSource>("me")?.setGeoJson(Point.fromLngLat(l.longitude, l.latitude))
                if (controller.pendingCenter) {
                    controller.pendingCenter = false
                    first = false
                    controller.centerFirst(l)
                } else if (first) {
                    first = false
                    controller.centerFirst(l)
                } else if (controller.follow.value == Follow.FOLLOW) {
                    controller.centerOn(l)
                }
            }
        }
    }
    AndroidView(factory = { mapView }, modifier = modifier)
}

private fun applyChestProps(style: Style?, cfg: ChestCfg) {
    val layer = style?.getLayer("chests-s") as? SymbolLayer ?: return
    val s = cfg.scale.toDouble()
    val from = cfg.fromZoom.toDouble()
    layer.setProperties(
        iconSize(Expression.interpolate(Expression.linear(), Expression.zoom(),
            Expression.stop(from, 0.4 * s), Expression.stop(14.0, 0.6 * s),
            Expression.stop(17.0, 0.84 * s), Expression.stop(19.0, 1.12 * s))),
        iconOpacity(Expression.interpolate(Expression.linear(), Expression.zoom(),
            Expression.stop(from, 0f), Expression.stop(from + 1.0, 1f)))
    )
}

private suspend fun refresh(m: MapLibreMap) {
    val style = m.style ?: return
    val z = m.cameraPosition.zoom
    val b = m.projection.visibleRegion.latLngBounds
    val p = Grid.cellOf(b.latitudeNorth, b.longitudeWest)
    val q = Grid.cellOf(b.latitudeSouth, b.longitudeEast)
    val a = Cell(minOf(p.x, q.x), minOf(p.y, q.y))
    val c = Cell(maxOf(p.x, q.x), maxOf(p.y, q.y))

    withContext(Dispatchers.Default) {
        Lod.refresh(style, z, a, c, Repo.lod.value, Repo.dao)
    }

    val chestSrc = style.getSourceAs<GeoJsonSource>("chests") ?: return
    val chunks = (abs(c.x - a.x) / Game.CHUNK + 2).toLong() * (abs(c.y - a.y) / Game.CHUNK + 2)
    val from = Repo.chest.value.fromZoom
    val kf = if (z < from || chunks > 6000) emptyList<Feature>() else {
        val done = Repo.dao.collectedIds().toSet()
        withContext(Dispatchers.Default) {
            Chests.inCells(a, c, LocalDate.now().toEpochDay()).filter { it.id !in done }
                .map { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) }
        }
    }
    chestSrc.setGeoJson(FeatureCollection.fromFeatures(kf))
}
