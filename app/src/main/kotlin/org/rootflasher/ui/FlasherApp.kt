package org.rootflasher.ui

import org.rootflasher.core.tr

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
            TextButton(onClick = onBack, enabled = enabled) { Text(tr("← Back", "← Назад")) }
            Spacer(Modifier.padding(4.dp))
        }
        Text("TopWay RootFlasher", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable private fun ModePicker(viewModel: FlasherViewModel) {
    Text(tr("Choose a mode", "Выберите режим"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(10.dp))
    ModeCard(
        title = tr("Flash another head unit (host)", "Прошить другую магнитолу (host)"),
        desc = tr("This device connects to the head unit over Wi-Fi debugging (or USB-OTG) and flashes it, like a PC.", "Это устройство подключается к магнитоле по Wi-Fi (или USB-OTG) и прошивает её, как ПК."),
    ) { viewModel.chooseMode(Mode.HOST) }
    Spacer(Modifier.height(10.dp))
    ModeCard(
        title = tr("Root this head unit", "Рутировать эту магнитолу"),
        desc = tr("The app runs on the head unit itself and roots the device it is installed on.", "Приложение работает на самой магнитоле и рутирует устройство, на котором установлено."),
    ) { viewModel.chooseMode(Mode.LOCAL) }
}

@Composable private fun ModeCard(title: String, desc: String, onClick: () -> Unit) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Spacer(Modifier.height(6.dp))
            Text(desc, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            Button(onClick = onClick) { Text(tr("Select", "Выбрать")) }
        }
    }
}

@Composable private fun StepIndicator(state: UiState) {
    val steps = listOf(tr("1. Files", "1. Файлы"), tr("2. Connection", "2. Подключение"), tr("3. Install", "3. Установка"), tr("4. Finish", "4. Готово"))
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
    Section(tr("Choose files", "Выбор файлов")) {
        Text(tr("Select your head unit's firmware. The Magisk-patched init_boot image and the Magisk 30.4 APK are bundled in the app.", "Выберите прошивку вашей магнитолы. Образ init_boot с патчем Magisk и APK Magisk 30.4 встроены в приложение."))
        Spacer(Modifier.height(8.dp))
        Text(tr("The firmware ZIP must be on the device that performs the rooting: this Android device in host mode, or the head unit itself in self-root mode.", "Файл прошивки (ZIP) должен быть на устройстве, которое выполняет рутирование: на этом Android-устройстве в режиме host или на самой магнитоле в self-root."), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onPick, enabled = !state.busy) { Text(tr("Choose firmware (.zip)", "Выбрать прошивку (.zip)")) }
        if (state.firmwareName.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(tr("Selected: ${state.firmwareName}", "Выбрано: ${state.firmwareName}"), fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(16.dp))
        Button(onClick = onNext, enabled = state.firmwarePath != null) { Text(tr("Next →", "Далее →")) }
    }
}

@Composable private fun ConnectionStep(state: UiState, viewModel: FlasherViewModel) {
    Section(tr("Connect the head unit", "Подключение магнитолы")) {
        if (state.mode == Mode.HOST) {
            Text(tr("Put both devices on the same network. On the head unit enable Wireless debugging and enter the IP and port shown on its screen.", "Подключите оба устройства к одной сети. На магнитоле включите беспроводную отладку и введите IP и порт с её экрана."))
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
            Text(tr("This device will be flashed. Environment checks run locally.", "Это устройство будет прошито. Проверки выполняются локально."))
        }
        Spacer(Modifier.height(12.dp))
        Text(state.identity, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Button(onClick = viewModel::checkConnection, enabled = !state.busy) {
            Text(if (state.mode == Mode.HOST) tr("Check connection →", "Проверить подключение →") else tr("Check this device →", "Проверить это устройство →"))
        }
        if (state.mode == Mode.HOST) {
            Spacer(Modifier.height(10.dp))
            Text(tr("or connect the head unit over USB-OTG:", "или подключите магнитолу по USB-OTG:"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = viewModel::connectUsb, enabled = !state.busy) { Text(tr("Connect over USB", "Подключить по USB")) }

            Spacer(Modifier.height(16.dp))
            Text(
                tr("First time on Wi-Fi? Pair once: on the head unit open “Pair device with pairing code” and enter that IP:port and the 6-digit code.", "Первый раз по Wi-Fi? Выполните сопряжение один раз: на магнитоле откройте «Подключить устройство с кодом сопряжения» и введите этот IP:port и 6-значный код.") +
                    if (state.paired) tr("  ✓ Paired.", "  ✓ Сопряжено.") else "",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = state.pairAddress,
                onValueChange = viewModel::setPairAddress,
                label = { Text(tr("Pairing IP:port", "IP:port сопряжения")) },
                placeholder = { Text("192.168.1.160:37755") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.busy,
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = state.pairCode,
                onValueChange = viewModel::setPairCode,
                label = { Text(tr("6-digit code", "6-значный код")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.busy,
            )
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = viewModel::pair, enabled = !state.busy) { Text(tr("Pair", "Сопряжение")) }
        }
    }
}

@Composable private fun InstallStep(state: UiState, viewModel: FlasherViewModel) {
    Section(tr("Install Magisk", "Установка Magisk")) {
        Text(tr("The app installs the Magisk app and the prepared image. Wait for it to finish and keep the head unit powered during the write.", "Приложение установит Magisk и подготовленный образ. Дождитесь завершения и не отключайте питание магнитолы во время записи."))
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = viewModel::install, enabled = state.connected && !state.busy) { Text(tr("Install root", "Установить root")) }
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
        OutlinedButton(onClick = viewModel::reboot, enabled = state.rebootAllowed && !state.busy) { Text(tr("Reboot head unit", "Перезагрузить магнитолу")) }
    }
}

@Composable private fun FinishStep(state: UiState, viewModel: FlasherViewModel) {
    Section(state.setupResult) {
        Text(tr("1. Reboot the head unit once the write has finished.", "1. Перезагрузите магнитолу после завершения записи."))
        Spacer(Modifier.height(6.dp))
        OutlinedButton(onClick = viewModel::reboot, enabled = state.rebootAllowed && !state.busy) { Text(tr("Reboot head unit", "Перезагрузить магнитолу")) }
        Spacer(Modifier.height(10.dp))
        Text(tr("2. Open the installed Magisk on the head unit. Confirm the advanced setup and wait for the reboot it offers.", "2. Откройте установленный Magisk на магнитоле. Подтвердите расширенную установку и дождитесь предложенной перезагрузки."))
        Spacer(Modifier.height(6.dp))
        Text(tr("3. In host mode, reconnect on the Connection step. In local mode, just run the check.", "3. В режиме host переподключитесь на шаге «Подключение». В локальном режиме просто запустите проверку."))
        Spacer(Modifier.height(6.dp))
        Text(tr("4. Tap the button below. If Magisk asks to grant Shell access, tap Grant on the head unit.", "4. Нажмите кнопку ниже. Если Magisk запросит доступ Shell, нажмите «Разрешить» на магнитоле."))
        Spacer(Modifier.height(12.dp))
        Row {
            Button(onClick = viewModel::verifyRoot, enabled = state.connected && !state.busy) {
                Text(tr("Verify head unit", "Проверить магнитолу"))
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = viewModel::openMagisk, enabled = state.connected && !state.busy) { Text(tr("Open Magisk on head unit", "Открыть Magisk на магнитоле")) }
        Spacer(Modifier.height(12.dp))
        LogView(state)
    }
}

@Composable private fun LogView(state: UiState) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(10.dp)) {
            if (state.log.isEmpty()) Text(tr("Log is empty.", "Журнал пуст."), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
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
            TextButton(onClick = onDismiss) { Text(tr("Dismiss", "Закрыть")) }
        }
    }
}
