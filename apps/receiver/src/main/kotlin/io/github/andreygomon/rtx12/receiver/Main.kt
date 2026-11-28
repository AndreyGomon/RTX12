package io.github.andreygomon.rtx12.receiver

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application

fun main() = application {
    Window(onCloseRequest = ::exitApplication, title = "remoteTX12 · Receiver") {
        ReceiverScreen()
    }
}

@Composable
private fun ReceiverScreen() {
    MaterialTheme {
        Surface(Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("remoteTX12 · Receiver", style = MaterialTheme.typography.headlineMedium)
                Text("UDP / Ethernet receiver — следующий этап.")
                Text("Сейчас сетевые данные не принимаются.")
            }
        }
    }
}
