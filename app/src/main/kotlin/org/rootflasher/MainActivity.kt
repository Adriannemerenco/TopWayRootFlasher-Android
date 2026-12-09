package org.rootflasher

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import org.rootflasher.ui.FlasherApp

class MainActivity : ComponentActivity() {
    private val viewModel: FlasherViewModel by viewModels()

    private val pickFirmware = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            // Keep read access across process death while we copy it.
            runCatching { contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            viewModel.pickFirmware(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            FlasherApp(
                viewModel = viewModel,
                onPickFirmware = { pickFirmware.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
            )
        }
    }
}
