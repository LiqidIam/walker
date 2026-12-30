package com.example.walker

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun VersionLabel(name: String, onClick: () -> Unit) {
    val panel = MaterialTheme.colorScheme.surfaceContainerHighest
    Text(
        "v$name", fontSize = 12.sp, color = Color(0xFF212121), maxLines = 1, softWrap = false,
        modifier = Modifier
            .clip(CircleShape)
            .background(panel.copy(alpha = 0.55f))
            .border(BorderStroke(1.5.dp, Color(0xFF424242).copy(alpha = 0.7f)), CircleShape)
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
fun MenuDialog(
    onDismiss: () -> Unit, onExport: () -> Unit, onImport: () -> Unit,
    onCheck: () -> Unit, onNews: () -> Unit, gpsLabel: String, onGps: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
        title = { Text("Меню") },
        text = {
            Column {
                TextButton(onClick = onGps) { Text("Частота GPS: $gpsLabel") }
                TextButton(onClick = onExport) { Text("Экспорт прогресса") }
                TextButton(onClick = onImport) { Text("Импорт прогресса") }
                TextButton(onClick = onCheck) { Text("Проверить обновления") }
                TextButton(onClick = onNews) { Text("Что нового") }
            }
        }
    )
}

@Composable
fun GpsDialog(current: Long, onPick: (Long) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
        title = { Text("Частота GPS") },
        text = {
            Column {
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
fun NewsDialog(version: String, text: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
        title = { Text("Что нового (сейчас v$version)") },
        text = { Text(text, modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) }
    )
}

@Composable
fun UpdateDialog(info: UpdateInfo, progress: Float?, onInstall: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onInstall, enabled = progress == null) { Text("Обновить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Позже") } },
        title = { Text("Доступна версия ${info.tag}") },
        text = {
            Column {
                Text(info.notes.ifBlank { "Описание отсутствует" }, modifier = Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()))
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
        title = { Text("Импорт прогресса") },
        text = { Text("Объединить: клетки и сундуки добавятся к текущим, очки и монеты — большее значение. Заменить: текущий прогресс будет полностью удалён.") }
    )
}

/** Слева — плашка, по центру — кнопка. Если не помещаются в один ряд (узкий экран, крупный шрифт) — плашка встаёт над кнопкой. */
@Composable
fun BottomBar(modifier: Modifier, left: @Composable () -> Unit, center: @Composable () -> Unit) {
    Layout(content = { Box { left() }; Box { center() } }, modifier = modifier) { ms, c ->
        val w = c.maxWidth
        val gap = 8.dp.roundToPx()
        val pill = ms[0].measure(Constraints(maxWidth = w))
        val btn = ms[1].measure(Constraints(maxWidth = w))
        if (pill.width + gap + btn.width > w) {
            layout(w, pill.height + gap + btn.height) {
                pill.placeRelative(0, 0)
                btn.placeRelative((w - btn.width) / 2, pill.height + gap)
            }
        } else {
            val h = maxOf(pill.height, btn.height)
            val x = ((w - btn.width) / 2).coerceAtLeast(pill.width + gap).coerceAtMost(w - btn.width)
            layout(w, h) {
                pill.placeRelative(0, (h - pill.height) / 2)
                btn.placeRelative(x, (h - btn.height) / 2)
            }
        }
    }
}
