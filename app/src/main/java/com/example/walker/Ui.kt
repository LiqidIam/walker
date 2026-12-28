package com.example.walker

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun VersionLabel(name: String, modifier: Modifier, onClick: () -> Unit) {
    Text(
        "v$name", fontSize = 11.sp, color = Color(0xFF424242),
        modifier = modifier.background(Color(0xB3FFFFFF)).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

@Composable
fun MenuDialog(onDismiss: () -> Unit, onExport: () -> Unit, onImport: () -> Unit, onCheck: () -> Unit, onNews: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
        title = { Text("Меню") },
        text = {
            Column {
                TextButton(onClick = onExport) { Text("Экспорт прогресса") }
                TextButton(onClick = onImport) { Text("Импорт прогресса") }
                TextButton(onClick = onCheck) { Text("Проверить обновления") }
                TextButton(onClick = onNews) { Text("Что нового") }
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
