package io.github.andreygomon.rtx12.receiver

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.launchApplication
import io.github.andreygomon.rtx12.udp.RcLinkStatus
import io.github.andreygomon.rtx12.udp.UdpReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

fun main() = runBlocking {
    val receiver = UdpReceiver()
    val receiving = launch(Dispatchers.IO) { receiver.run() }
    val ui = launchApplication {
        Window(onCloseRequest = ::exitApplication, title = "remoteTX12 · Receiver") {
            ReceiverScreen(receiver)
        }
    }
    try {
        ui.join()
    } finally {
        receiver.close()
        receiving.cancelAndJoin()
        ui.cancelAndJoin()
    }
}

@Composable
private fun ReceiverScreen(receiver: UdpReceiver) {
    val state by receiver.state.collectAsState()
    val error by receiver.error.collectAsState()
    val port by receiver.localPort.collectAsState()
    MaterialTheme {
        Surface(Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("remoteTX12 · Receiver", style = MaterialTheme.typography.headlineMedium)
                Text(port?.let { "UDP $it · маячки обнаружения на порту 9999" } ?: "UDP-приёмник не запущен")
                Text(when (state.status) {
                    RcLinkStatus.Disconnected -> "Ожидание команд"
                    RcLinkStatus.Connected -> "Связь установлена · ${state.peerHost} · пакет ${state.packetId}"
                    RcLinkStatus.Failsafe -> "FAILSAFE · нет актуальных команд"
                }, color = if (state.status == RcLinkStatus.Failsafe) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (state.status == RcLinkStatus.Connected) {
                    state.channels.forEachIndexed { index, pwm -> Text("CH${index + 1}: $pwm PWM") }
                    Text("Кнопки: 0x" + state.switches.toUInt().toString(16).padStart(8, '0'))
                } else {
                    Text("Актуальных команд нет. Выходы управления должны оставаться в безопасном состоянии.")
                }
            }
        }
    }
}
