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
import io.github.andreygomon.rtx12.model.JoystickDevice
import io.github.andreygomon.rtx12.model.JoystickState
import kotlin.math.roundToInt

@Composable
fun JoystickScreen(
    state: JoystickState,
    devices: List<JoystickDevice>,
    onConnect: (String?) -> Unit,
    onDisconnect: () -> Unit,
    networkPanel: @Composable () -> Unit = {},
) {
    var selectedId by remember { mutableStateOf<String?>(null) }
    var deviceMenu by remember { mutableStateOf(false) }
    val mappings = remember { mutableStateMapOf<String, StickMapping>() }
    val deviceId = state.device?.id.orEmpty()
    val mapping = mappings[deviceId] ?: StickMapping()
    fun updateMapping(update: (StickMapping) -> StickMapping) {
        mappings[deviceId] = update(mappings[deviceId] ?: StickMapping())
    }
    MaterialTheme {
        Surface(Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text("remoteTX12 · Transmitter", style = MaterialTheme.typography.headlineMedium)
                networkPanel()
                Card {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Статус: " + state.status.name)
                        Text("Устройство: " + (state.device?.name ?: "не обнаружено"))
                        Box {
                            OutlinedButton(onClick = { deviceMenu = true }) {
                                Text(if (selectedId == null) "Автопоиск TX12" else
                                    devices.firstOrNull { it.id == selectedId }?.let { "${it.name} (${it.id})" }
                                        ?: "Выбранное устройство отключено")
                            }
                            DropdownMenu(expanded = deviceMenu, onDismissRequest = { deviceMenu = false }) {
                                DropdownMenuItem(text = { Text("Автопоиск TX12") }, onClick = {
                                    selectedId = null
                                    deviceMenu = false
                                })
                                devices.forEach { device ->
                                    DropdownMenuItem(text = { Text("${device.name} (${device.id})") }, onClick = {
                                        selectedId = device.id
                                        deviceMenu = false
                                    })
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onConnect(selectedId) }) { Text("Подключиться") }
                            OutlinedButton(onClick = onDisconnect) { Text("Отключиться") }
                        }
                        state.errorMessage?.let { Text("Ошибка: " + it, color = MaterialTheme.colorScheme.error) }
                        Text("Снимков: " + state.sampleCount)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    StickPreview(
                        "Левый стик", state, mapping.leftX, mapping.leftY,
                        { axis -> updateMapping { it.copy(leftX = axis) } },
                        { axis -> updateMapping { it.copy(leftY = axis) } },
                        Modifier.weight(1f),
                    )
                    StickPreview(
                        "Правый стик", state, mapping.rightX, mapping.rightY,
                        { axis -> updateMapping { it.copy(rightX = axis) } },
                        { axis -> updateMapping { it.copy(rightY = axis) } },
                        Modifier.weight(1f),
                    )
                }
                Card {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text("Все оси · −1…1", style = MaterialTheme.typography.titleMedium)
                        repeat(state.channels.axisCount) { index ->
                            Text(axisName(state, index) + ": " + displayAxis(state.axis(index)))
                        }
                    }
                }
                Card {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text("Кнопки", style = MaterialTheme.typography.titleMedium)
                        repeat(state.channels.buttonCount) { index ->
                            val name = state.device?.buttonNames?.getOrNull(index) ?: "Button $index"
                            Text(name + ": " + if (state.button(index)) "нажата" else "отпущена")
                        }
                    }
                }
                Text("Значения нормализованы без калибровки. Выберите оси стиков для своего устройства; порядок зависит от платформы.")
            }
        }
    }
}

private data class StickMapping(
    val leftX: Int = 3,
    val leftY: Int = 2,
    val rightX: Int = 0,
    val rightY: Int = 1,
)

private fun axisName(state: JoystickState, index: Int): String =
    state.device?.axisNames?.getOrNull(index) ?: "Axis $index"

private fun displayAxis(value: Float): String = ((value * 1000).roundToInt() / 1000f).toString()

@Composable
private fun AxisSelector(label: String, state: JoystickState, selected: Int, onSelect: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }, enabled = state.channels.axisCount > 0) {
            Text("$label: " + axisName(state, selected))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            repeat(state.channels.axisCount) { index ->
                DropdownMenuItem(text = { Text(axisName(state, index)) }, onClick = {
                    onSelect(index)
                    expanded = false
                })
            }
        }
    }
}

@Composable
private fun StickPreview(
    title: String,
    state: JoystickState,
    xAxis: Int,
    yAxis: Int,
    onXSelect: (Int) -> Unit,
    onYSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Canvas(Modifier.size(176.dp)) {
                val radius = size.minDimension / 2f
                val cx = size.width / 2f
                val cy = size.height / 2f
                drawCircle(Color.Gray, radius, style = Stroke(2.dp.toPx()))
                drawLine(Color.LightGray, Offset(cx, 0f), Offset(cx, size.height))
                drawLine(Color.LightGray, Offset(0f, cy), Offset(size.width, cy))
                val px = cx + state.axis(xAxis) * radius * 0.8f
                val py = cy - state.axis(yAxis) * radius * 0.8f
                drawCircle(Color(0xFF009688), radius = 13.dp.toPx(), center = Offset(px, py))
            }
            AxisSelector("X", state, xAxis, onXSelect)
            AxisSelector("Y", state, yAxis, onYSelect)
            Text("X: ${displayAxis(state.axis(xAxis))} · Y: ${displayAxis(state.axis(yAxis))}")
        }
    }
}
