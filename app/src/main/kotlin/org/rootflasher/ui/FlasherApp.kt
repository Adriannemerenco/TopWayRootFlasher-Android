package org.rootflasher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.rootflasher.FlasherViewModel
import org.rootflasher.Mode
import org.rootflasher.UiState

@Composable
fun FlasherApp(viewModel: FlasherViewModel, onPickFirmware: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Intercept the system Back button so it navigates the wizard instead of exiting.
    BackHandler(enabled = state.mode != null && !state.busy) { viewModel.goBack() }
    RootFlasherTheme {
        Scaffold { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            ) {
                Header(canGoBack = state.mode != null, enabled = !state.busy) { viewModel.goBack() }
                Spacer(Modifier.height(12.dp))
                if (state.mode == null) {
                    ModePicker(viewModel)
                } else {
                    StepIndicator(state)
                    Spacer(Modifier.height(12.dp))
                    when (state.step) {
                        1 -> FilesStep(state, onPickFirmware) { viewModel.goStep(2) }
                        2 -> ConnectionStep(state, viewModel)
                        3 -> InstallStep(state, viewModel)
                        4 -> FinishStep(state, viewModel)
                        else -> {}
                    }
                }
                state.error?.let { ErrorBar(it) { viewModel.dismissError() } }
            }
        }
    }
}

@Composable private fun Header(canGoBack: Boolean, enabled: Boolean, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (canGoBack) {
            TextButton(onClick = onBack, enabled = enabled) { Text("← Back") }
            Spacer(Modifier.padding(4.dp))
        }
        Text("TopWay RootFlasher", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable private fun ModePicker(viewModel: FlasherViewModel) {
    Text("Choose a mode", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(10.dp))
    ModeCard(
        title = "Flash another head unit (host)",
        desc = "This device connects to the head unit over Wi-Fi debugging (or USB-OTG) and flashes it, like a PC.",
    ) { viewModel.chooseMode(Mode.HOST) }
    Spacer(Modifier.height(10.dp))
    ModeCard(
        title = "Root this head unit",
        desc = "The app runs on the head unit itself and roots the device it is installed on.",
    ) { viewModel.chooseMode(Mode.LOCAL) }
}

@Composable private fun ModeCard(title: String, desc: String, onClick: () -> Unit) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Spacer(Modifier.height(6.dp))
            Text(desc, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            Button(onClick = onClick) { Text("Select") }
        }
    }
}

@Composable private fun StepIndicator(state: UiState) {
    val steps = listOf("1. Files", "2. Connection", "3. Install", "4. Finish")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        steps.forEachIndexed { i, label ->
            val active = state.step == i + 1
            Text(
                label,
                fontSize = 12.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(16.dp)) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable private fun FilesStep(state: UiState, onPick: () -> Unit, onNext: () -> Unit) {
    Section("Choose files") {
        Text("Select your head unit's firmware. The Magisk-patched init_boot image and the Magisk 30.4 APK are bundled in the app.")
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onPick, enabled = !state.busy) { Text("Choose firmware (.zip)") }
        if (state.firmwareName.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("Selected: ${state.firmwareName}", fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(16.dp))
        Button(onClick = onNext, enabled = state.firmwarePath != null) { Text("Next →") }
    }
}

@Composable private fun ConnectionStep(state: UiState, viewModel: FlasherViewModel) {
    Section("Connect the head unit") {
        if (state.mode == Mode.HOST) {
            Text("Put both devices on the same network. On the head unit enable Wireless debugging and enter the IP and port shown on its screen.")
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = state.address,
                onValueChange = viewModel::setAddress,
                label = { Text("IP:port") },
                placeholder = { Text("192.168.1.160:41313") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.busy,
            )
        } else {
            Text("This device will be flashed. Environment checks run locally.")
        }
        Spacer(Modifier.height(12.dp))
        Text(state.identity, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Button(onClick = viewModel::checkConnection, enabled = !state.busy) {
            Text(if (state.mode == Mode.HOST) "Check connection →" else "Check this device →")
        }
        if (state.mode == Mode.HOST) {
            Spacer(Modifier.height(10.dp))
            Text("or connect the head unit over USB-OTG:", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = viewModel::connectUsb, enabled = !state.busy) { Text("Connect over USB") }

            Spacer(Modifier.height(16.dp))
            Text(
                "First time on Wi-Fi? Pair once: on the head unit open “Pair device with pairing code” and enter that IP:port and the 6-digit code." +
                    if (state.paired) "  ✓ Paired." else "",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = state.pairAddress,
                onValueChange = viewModel::setPairAddress,
                label = { Text("Pairing IP:port") },
                placeholder = { Text("192.168.1.160:37755") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.busy,
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = state.pairCode,
                onValueChange = viewModel::setPairCode,
                label = { Text("6-digit code") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.busy,
            )
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = viewModel::pair, enabled = !state.busy) { Text("Pair") }
        }
    }
}

@Composable private fun InstallStep(state: UiState, viewModel: FlasherViewModel) {
    Section("Install Magisk") {
        Text("The app installs the Magisk app and the prepared image. Wait for it to finish and keep the head unit powered during the write.")
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = viewModel::install, enabled = state.connected && !state.busy) { Text("Install root") }
            Spacer(Modifier.padding(6.dp))
            if (state.busy) CircularProgressIndicator(Modifier.height(24.dp))
        }
        Spacer(Modifier.height(10.dp))
        Text(state.status)
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
        LogView(state)
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = viewModel::reboot, enabled = state.rebootAllowed && !state.busy) { Text("Reboot head unit") }
    }
}

@Composable private fun FinishStep(state: UiState, viewModel: FlasherViewModel) {
    Section(state.setupResult) {
        Text("1. Reboot the head unit once the write has finished.")
        Spacer(Modifier.height(6.dp))
        OutlinedButton(onClick = viewModel::reboot, enabled = state.rebootAllowed && !state.busy) { Text("Reboot head unit") }
        Spacer(Modifier.height(10.dp))
        Text("2. Open the installed Magisk on the head unit. Confirm the advanced setup and wait for the reboot it offers.")
        Spacer(Modifier.height(6.dp))
        Text("3. In host mode, reconnect on the Connection step. In local mode, just run the check.")
        Spacer(Modifier.height(6.dp))
        Text("4. Tap the button below. If Magisk asks to grant Shell access, tap Grant on the head unit.")
        Spacer(Modifier.height(12.dp))
        Row {
            Button(onClick = viewModel::verifyRoot, enabled = state.connected && !state.busy) {
                Text("Verify head unit")
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = viewModel::openMagisk, enabled = state.connected && !state.busy) { Text("Open Magisk on head unit") }
        Spacer(Modifier.height(12.dp))
        LogView(state)
    }
}

@Composable private fun LogView(state: UiState) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(10.dp)) {
            if (state.log.isEmpty()) Text("Log is empty.", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            state.log.takeLast(200).forEach {
                Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }
        }
    }
}

@Composable private fun ErrorBar(message: String, onDismiss: () -> Unit) {
    Spacer(Modifier.height(12.dp))
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(message, Modifier.padding(end = 8.dp), color = MaterialTheme.colorScheme.onErrorContainer)
            TextButton(onClick = onDismiss) { Text("Dismiss") }
        }
    }
}
