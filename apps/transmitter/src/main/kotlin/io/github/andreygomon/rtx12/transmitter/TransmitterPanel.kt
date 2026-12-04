package io.github.andreygomon.rtx12.transmitter

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.andreygomon.rtx12.model.JoystickState
import io.github.andreygomon.rtx12.udp.*

@Composable
internal fun TransmitterPanel(transmitter: UdpTransmitter, discovery: PeerDiscovery, input: JoystickState) {
    val peers by discovery.peers.collectAsState()
    val discoveryError by discovery.error.collectAsState()
    val config by transmitter.settings.collectAsState()
    val state by transmitter.state.collectAsState()
    var peerMenu by remember { mutableStateOf(false) }
    var mappingExpanded by remember { mutableStateOf(false) }
    val selected = peers.firstOrNull { it.host == config.peer?.host && it.commandPort == config.peer?.commandPort }
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("UDP · 50 Гц", style = MaterialTheme.typography.titleMedium)
            Box {
                OutlinedButton(onClick = { peerMenu = true }) {
                    Text(selected?.let { "${it.name} · ${it.host}:${it.commandPort}" }
                        ?: if (config.peer == null) "Выберите приёмник" else "Приёмник недоступен")
                }
                DropdownMenu(expanded = peerMenu, onDismissRequest = { peerMenu = false }) {
                    peers.forEach { peer ->
                        DropdownMenuItem(text = { Text("${peer.name} · ${peer.host}:${peer.commandPort}") }, onClick = {
                            transmitter.selectPeer(peer)
                            peerMenu = false
                        })
                    }
                }
            }
            if (peers.isEmpty()) Text("Поиск приёмников в локальной сети… Запустите приложение Receiver.")
            Text(when (state.status) {
                TransmitterStatus.Stopped -> "Передача остановлена"
                TransmitterStatus.WaitingForPeer -> "Ожидание маячка выбранного приёмника"
                TransmitterStatus.WaitingForController -> "Ожидание первого кадра подключённого пульта"
                TransmitterStatus.WaitingForThrottle -> "Проверьте канал газа и опустите его до минимума (≤ 1025 PWM)"
                TransmitterStatus.Sending -> "Пакеты отправляются · ${state.sentPackets}"
                TransmitterStatus.Error -> "Ошибка отправки: ${state.errorMessage}"
            })
            discoveryError?.let { Text("Обнаружение: $it", color = MaterialTheme.colorScheme.error) }
            if (state.status != TransmitterStatus.Error) {
                state.errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            Button(onClick = { transmitter.setEnabled(!config.enabled) }, enabled = config.enabled || selected != null) {
                Text(if (config.enabled) "Остановить UDP" else "Начать передачу")
            }
            TextButton(onClick = { mappingExpanded = !mappingExpanded }) { Text("Настроить RC-каналы") }
            if (mappingExpanded) {
                Text("Профили предполагают исходные оси A, E, T, R. Сверьте порядок и направление с вашим пультом.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { transmitter.setMapping(RcMapping.AETR) }) { Text("AETR") }
                    OutlinedButton(onClick = { transmitter.setMapping(RcMapping.TAER) }) { Text("TAER") }
                }
                val pwm = config.mapping.map(input.channels)
                repeat(8) { channel ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        var axisMenu by remember { mutableStateOf(false) }
                        Box {
                            TextButton(onClick = { axisMenu = true }) {
                                Text("CH${channel + 1} ← Axis ${config.mapping.axisIndices[channel]}")
                            }
                            DropdownMenu(expanded = axisMenu, onDismissRequest = { axisMenu = false }) {
                                repeat(maxOf(8, input.channels.axisCount)) { axis ->
                                    DropdownMenuItem(text = {
                                        Text("Axis $axis · " + (input.device?.axisNames?.getOrNull(axis) ?: "нет данных"))
                                    }, onClick = {
                                        transmitter.setMapping(config.mapping.copy(axisIndices = config.mapping.axisIndices.toMutableList().also { it[channel] = axis }))
                                        axisMenu = false
                                    })
                                }
                            }
                        }
                        FilterChip(selected = config.mapping.inverted[channel], onClick = {
                            transmitter.setMapping(config.mapping.copy(inverted = config.mapping.inverted.toMutableList().also { it[channel] = !it[channel] }))
                        }, label = { Text("Инверсия") })
                        FilterChip(selected = config.mapping.throttleChannel == channel,
                            onClick = { transmitter.setMapping(config.mapping.copy(throttleChannel = channel)) }, label = { Text("Газ") })
                        Text(pwm?.get(channel)?.toString() ?: "—", modifier = Modifier.padding(top = 12.dp))
                    }
                }
                Text("Смена приёмника, подключения или маппинга требует минимального газа. Кнопки 0–31 передаются отдельной битовой маской.")
            }
        }
    }
}
