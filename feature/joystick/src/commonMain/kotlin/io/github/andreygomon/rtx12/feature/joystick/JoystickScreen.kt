package io.github.andreygomon.rtx12.feature.joystick

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import io.github.andreygomon.rtx12.model.JoystickState

@Composable
fun JoystickScreen(
    state: JoystickState,
    onConnect: (String) -> Unit,
    onDisconnect: () -> Unit,
) {
    var path by remember { mutableStateOf(state.devicePath) }
    MaterialTheme {
        Surface(Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text("remoteTX12 · Transmitter", style = MaterialTheme.typography.headlineMedium)
                Card {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Статус: " + state.status.name)
                        OutlinedTextField(value = path, onValueChange = { path = it }, label = { Text("Устройство") })
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onConnect(path) }) { Text("Подключиться") }
                            OutlinedButton(onClick = onDisconnect) { Text("Отключиться") }
                        }
                        state.errorMessage?.let { Text("Ошибка: " + it, color = MaterialTheme.colorScheme.error) }
                        Text("Событий: " + state.eventCount)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    StickPreview("Левый стик", state.axis(3), state.axis(2), 3, 2, Modifier.weight(1f))
                    StickPreview("Правый стик", state.axis(0), state.axis(1), 0, 1, Modifier.weight(1f))
                }
                Card {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text("Все оси", style = MaterialTheme.typography.titleMedium)
                        state.axes.forEachIndexed { index, value ->
                            Text("Axis " + index + ": " + value)
                        }
                    }
                }
                Card {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text("Кнопки", style = MaterialTheme.typography.titleMedium)
                        state.buttons.forEachIndexed { index, pressed ->
                            Text("Button " + index + ": " + (if (pressed) "pressed" else "released"))
                        }
                    }
                }
                Text("Сырые значения без калибровки. Сопоставление осей предварительное.")
            }
        }
    }
}

@Composable
private fun StickPreview(
    title: String,
    x: Int,
    y: Int,
    xAxis: Int,
    yAxis: Int,
    modifier: Modifier = Modifier,
) {
    // These flags change only how each stick is drawn, not the values read from Linux.
    var invertY by remember { mutableStateOf(false) }

    Card(modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Инвертировать Y", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = invertY,
                    onCheckedChange = { invertY = it },
                )
            }
            Canvas(Modifier.size(176.dp)) {
                val radius = size.minDimension / 2f
                val cx = size.width / 2f
                val cy = size.height / 2f
                drawCircle(Color.Gray, radius, style = Stroke(2.dp.toPx()))
                drawLine(Color.LightGray, Offset(cx, 0f), Offset(cx, size.height))
                drawLine(Color.LightGray, Offset(0f, cy), Offset(size.width, cy))
                val px = cx + (x / 32767f).coerceIn(-1f, 1f) * radius * 0.8f
                // Compose Canvas Y grows downward. With no inversion, raw Y+ is drawn upward.
                val visualY = (y / 32767f).coerceIn(-1f, 1f)
                val py = cy + (if (invertY) visualY else -visualY) * radius * 0.8f
                drawCircle(Color(0xFF009688), radius = 13.dp.toPx(), center = Offset(px, py))
            }
            Text("Axis " + xAxis + ": " + x)
            Text("Axis " + yAxis + ": " + y)
            Text(
                if (invertY) "На экране: Y+ вниз" else "На экране: Y+ вверх",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
