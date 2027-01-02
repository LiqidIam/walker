package com.example.walker

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun VersionLabel(name: String, onClick: () -> Unit) {
    val panel = MaterialTheme.colorScheme.surfaceContainerHighest
    Text(
        "v$name", fontSize = 12.sp, color = Color(0xFF424242).copy(alpha = 0.8f), maxLines = 1, softWrap = false,
        modifier = Modifier
            .clip(CircleShape)
            .background(panel.copy(alpha = 0.35f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    )
}

fun gpsText(ms: Long) = when (ms) {
    3000L -> "макс. точность (3 с)"
    10000L -> "10 с"
    30000L -> "30 с"
    60000L -> "1 мин"
    else -> "${ms / 1000} с"
}

@Composable
private fun DialogColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), content = content)
}

@Composable
private fun DialogTitle(text: String) = Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis)

@Composable
private fun MenuItem(text: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Text(text, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Start, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SwitchRow(title: String, hint: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.5f).clickable(enabled = enabled) { onChange(!checked) }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title)
            Text(hint, style = MaterialTheme.typography.labelSmall)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
fun ChestDialog(cfg: ChestCfg, onApply: (ChestCfg) -> Unit, onDismiss: () -> Unit) {
    var size by remember(cfg) { mutableStateOf(cfg.scale) }
    var from by remember(cfg) { mutableStateOf(cfg.fromZoom) }
    fun commit() = onApply(ChestCfg(size, from))
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
        dismissButton = { TextButton(onClick = { onApply(ChestCfg()) }) { Text("По умолчанию") } },
        title = { DialogTitle("Сундуки") },
        text = {
            DialogColumn {
                Text("Размер: ×%.1f".format(size))
                Slider(value = size, onValueChange = { size = it }, onValueChangeFinished = { commit() }, valueRange = 0.6f..3f, steps = 11)
                Text("Показывать с масштаба: %.1f".format(from))
                Slider(value = from, onValueChange = { from = it }, onValueChangeFinished = { commit() }, valueRange = 6f..14f, steps = 15)
                Text(
                    "Меньше масштаб — дальше видно карту. Ниже выбранного значения сундуки скрываются, чтобы не загромождать карту. Применяется сразу.",
                    style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    )
}

@Composable
fun MenuDialog(
    onDismiss: () -> Unit, onSettings: () -> Unit, statusLabel: String, onStatus: () -> Unit,
    onExport: () -> Unit, onImport: () -> Unit, onCheck: () -> Unit, onNews: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
        title = { DialogTitle("Меню") },
        text = {
            DialogColumn {
                MenuItem("Настройки", onSettings)
                MenuItem(statusLabel, onStatus)
                MenuItem("Экспорт прогресса", onExport)
                MenuItem("Импорт прогресса", onImport)
                MenuItem("Проверить обновления", onCheck)
                MenuItem("Что нового", onNews)
            }
        }
    )
}

@Composable
fun SettingsDialog(
    gpsLabel: String, onGps: () -> Unit,
    pin: Boolean, onPin: (Boolean) -> Unit,
    notifEnabled: Boolean, onOpenNotif: () -> Unit,
    leftHanded: Boolean, onLeftHanded: (Boolean) -> Unit, onLod: () -> Unit, onChest: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
        title = { DialogTitle("Настройки") },
        text = {
            DialogColumn {
                MenuItem("Частота GPS: $gpsLabel", onGps)
                MenuItem("Чанки и сектора…", onLod)
                MenuItem("Сундуки…", onChest)
                SwitchRow("Леворукий режим", "Кнопки карты и меню слева, номер версии справа", leftHanded, true, onLeftHanded)
                if (!notifEnabled) {
                    Text("⚠ Эта настройка требует включить уведомления в телефоне", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                    MenuItem("Открыть настройки уведомлений", onOpenNotif)
                }
                SwitchRow(
                    "Зафиксировать уведомление во время прогулки",
                    "Если смахнуть уведомление, оно вернётся через 1–2 секунды",
                    pin, notifEnabled, onPin
                )
            }
        }
    )
}

@Composable
fun StatusDialog(
    checks: List<Check>, onAction: (Check) -> Unit, onDismissIssue: () -> Unit,
    onShowLog: () -> Unit, onExportLog: () -> Unit, onClearLog: () -> Unit, onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
        title = { DialogTitle("Состояние системы") },
        text = {
            DialogColumn {
                checks.forEach { c ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Text(if (c.ok) "✓" else "⚠", modifier = Modifier.width(28.dp))
                        Column(Modifier.weight(1f)) {
                            Text(c.title, fontWeight = FontWeight.Bold)
                            Text(c.text, style = MaterialTheme.typography.bodySmall)
                            if (!c.ok && c.intent != null && c.action != null) {
                                TextButton(onClick = { onAction(c) }) { Text(c.action, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                            }
                            if (c.dismissable) TextButton(onClick = onDismissIssue) { Text("Понятно") }
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("Диагностика GPS", fontWeight = FontWeight.Bold)
                MenuItem("Показать журнал", onShowLog)
                MenuItem("Экспортировать журнал", onExportLog)
                MenuItem("Очистить журнал", onClearLog)
            }
        }
    )
}

@Composable
fun LogDialog(lines: List<String>, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
        title = { DialogTitle("Журнал GPS (новые сверху)") },
        text = {
            DialogColumn {
                if (lines.isEmpty()) Text("Журнал пуст")
                else Text(lines.takeLast(150).reversed().joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 13.sp)
            }
        }
    )
}

@Composable
fun GpsDialog(current: Long, onPick: (Long) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
        title = { DialogTitle("Частота GPS") },
        text = {
            DialogColumn {
                listOf(3000L, 10000L, 30000L, 60000L).forEach { ms ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onPick(ms) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = current == ms, onClick = null)
                        Text(gpsText(ms), modifier = Modifier.padding(start = 12.dp))
                    }
                }
                Text(
                    "Чем реже опрос, тем меньше расход батареи, но участок между точками считается прямой линией. Применяется сразу.",
                    style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    )
}

@Composable
fun NewsDialog(text: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
        title = { DialogTitle("Что нового") },
        text = {
            DialogColumn {
                val bold = androidx.compose.ui.text.SpanStyle(
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                val header = Regex("^v\\d")
                Text(
                    androidx.compose.ui.text.buildAnnotatedString {
                        text.lines().forEachIndexed { i, line ->
                            if (i > 0) append("\n")
                            if (header.containsMatchIn(line)) withStyle(bold) { append(line) } else append(line)
                        }
                    }
                )
            }
        }
    )
}

@Composable
fun UpdateDialog(info: UpdateInfo, progress: Float?, onInstall: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onInstall, enabled = progress == null) { Text("Обновить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Позже") } },
        title = { DialogTitle("Доступна версия ${info.tag}") },
        text = {
            DialogColumn {
                Text(info.notes.ifBlank { "Описание отсутствует" })
                if (progress != null) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp), trackColor = Color(0xFF9E9E9E))
                }
            }
        }
    )
}

@Composable
fun ImportDialog(onMerge: () -> Unit, onReplace: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onMerge) { Text("Объединить") } },
        dismissButton = { TextButton(onClick = onReplace) { Text("Заменить") } },
        title = { DialogTitle("Импорт прогресса") },
        text = { DialogColumn { Text("Объединить: клетки и сундуки добавятся к текущим, очки и монеты — большее значение. Заменить: текущий прогресс будет полностью удалён.") } }
    )
}

/** Плашка у края (слева или справа), кнопка по центру. Если не помещаются в один ряд — плашка встаёт над кнопкой. */
@Composable
fun BottomBar(modifier: Modifier, mirrored: Boolean, left: @Composable () -> Unit, center: @Composable () -> Unit) {
    Layout(content = { Box { left() }; Box { center() } }, modifier = modifier) { ms, c ->
        val w = c.maxWidth
        val gap = 8.dp.roundToPx()
        val pill = ms[0].measure(Constraints(maxWidth = w))
        val btn = ms[1].measure(Constraints(maxWidth = w))
        if (pill.width + gap + btn.width > w) {
            layout(w, pill.height + gap + btn.height) {
                pill.placeRelative(if (mirrored) w - pill.width else 0, 0)
                btn.placeRelative((w - btn.width) / 2, pill.height + gap)
            }
        } else {
            val h = maxOf(pill.height, btn.height)
            val centered = (w - btn.width) / 2
            val x = if (mirrored) centered.coerceAtMost(w - pill.width - gap - btn.width).coerceAtLeast(0)
                    else centered.coerceAtLeast(pill.width + gap).coerceAtMost(w - btn.width)
            layout(w, h) {
                pill.placeRelative(if (mirrored) w - pill.width else 0, (h - pill.height) / 2)
                btn.placeRelative(x, (h - btn.height) / 2)
            }
        }
    }
}

@Composable
fun MenuDots(onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text("⋮", fontSize = 24.sp)
    }
}

@Composable
fun LodDialog(cfg: LodConfig, onApply: (LodConfig) -> Unit, onDismiss: () -> Unit) {
    var k by remember(cfg) { mutableStateOf(cfg.chunkSize.toFloat()) }
    var m by remember(cfg) { mutableStateOf(cfg.sectorChunks.toFloat()) }
    var t1 by remember(cfg) { mutableStateOf(cfg.chunkThr.toFloat()) }
    var t2 by remember(cfg) { mutableStateOf(cfg.sectorThr.toFloat()) }
    var fillCh by remember(cfg) { mutableStateOf(cfg.fillChunks) }
    fun commit() = onApply(LodConfig(k.roundToInt(), m.roundToInt(), t1.roundToInt(), t2.roundToInt(), fillCh))
    fun meters(v: Double) = if (v >= 1000) "%.1f км".format(v / 1000) else "${v.toInt()} м"
    val kk = k.roundToInt(); val mm = m.roundToInt()
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
        dismissButton = { TextButton(onClick = { onApply(LodConfig()) }) { Text("По умолчанию") } },
        title = { DialogTitle("Чанки и сектора") },
        text = {
            DialogColumn {
                Text("Размер чанка: $kk×$kk клеток (≈ ${meters(kk * 49.0)})")
                Slider(value = k, onValueChange = { k = it }, onValueChangeFinished = { commit() }, valueRange = 2f..32f, steps = 14)
                Text("Размер сектора: $mm×$mm чанков (≈ ${meters(kk * mm * 49.0)})")
                Slider(value = m, onValueChange = { m = it }, onValueChangeFinished = { commit() }, valueRange = 2f..32f, steps = 14)
                Text("Чанки появляются: ${LodConfig.THR_NAMES[t1.roundToInt().coerceIn(0, 4)]}")
                Slider(value = t1, onValueChange = { t1 = it }, onValueChangeFinished = { commit() }, valueRange = 0f..4f, steps = 3)
                Text("Сектора появляются: ${LodConfig.THR_NAMES[t2.roundToInt().coerceIn(0, 4)]}")
                Slider(value = t2, onValueChange = { t2 = it }, onValueChangeFinished = { commit() }, valueRange = 0f..4f, steps = 3)
                Row(
                    Modifier.fillMaxWidth().clickable { fillCh = !fillCh; commit() }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Закрашивать чанки")
                        Text("Цвет по заполненности, от бирюзового к зелёному", style = MaterialTheme.typography.labelSmall)
                    }
                    Switch(checked = fillCh, onCheckedChange = { fillCh = it; commit() })
                }
                Text(
                    "«Рано» — укрупнение начинается, пока клетки ещё крупные; «поздно» — когда они совсем мелкие. Заливка чанков всегда по умолчанию включена. Применяется сразу.",
                    style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    )
}

/** Круглая кнопка карты в общем стиле: серая подложка, тёмная обводка, фиолетовый акцент. */
@Composable
fun MapButton(onClick: () -> Unit, selected: Boolean = false, accent: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    val panel = MaterialTheme.colorScheme.surfaceContainerHighest
    val primary = MaterialTheme.colorScheme.primary
    Box(
        Modifier.size(44.dp).clip(CircleShape)
            .background(if (selected) primary else panel.copy(alpha = 0.92f))
            .border(BorderStroke(1.5.dp, if (accent) primary else Color(0xFF424242)), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
        content = content
    )
}

@Composable
fun LocationIcon(color: Color) {
    Canvas(Modifier.size(24.dp)) {
        val c = center
        val r = size.minDimension / 2
        val sw = 2.dp.toPx()
        drawCircle(color, radius = r * 0.55f, style = Stroke(width = sw))
        drawCircle(color, radius = r * 0.22f)
        drawLine(color, Offset(c.x, 0f), Offset(c.x, r * 0.3f), sw)
        drawLine(color, Offset(c.x, size.height), Offset(c.x, size.height - r * 0.3f), sw)
        drawLine(color, Offset(0f, c.y), Offset(r * 0.3f, c.y), sw)
        drawLine(color, Offset(size.width, c.y), Offset(size.width - r * 0.3f, c.y), sw)
    }
}

@Composable
fun CompassIcon(bearing: Float) {
    Canvas(Modifier.size(26.dp).rotate(-bearing)) {
        val c = center
        val w = size.width * 0.22f
        val north = Path().apply { moveTo(c.x, 0f); lineTo(c.x + w, c.y); lineTo(c.x - w, c.y); close() }
        val south = Path().apply { moveTo(c.x, size.height); lineTo(c.x + w, c.y); lineTo(c.x - w, c.y); close() }
        drawPath(south, Color(0xFF757575))
        drawPath(north, Color(0xFFD32F2F))
    }
}
