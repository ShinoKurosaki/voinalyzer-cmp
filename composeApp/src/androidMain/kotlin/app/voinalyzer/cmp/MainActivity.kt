package app.voinalyzer.cmp

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import app.voinalyzer.cmp.ui.VoinalyzerApp

class MainActivity : ComponentActivity() {
    private var pendingMicCallback: ((Boolean) -> Unit)? = null

    private val requestMicLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val cb = pendingMicCallback
        pendingMicCallback = null
        cb?.invoke(granted)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            VoinalyzerApp(
                platformName = "Android 原生",
                requestMicPermission = { onResult ->
                    val hasPerm = ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (hasPerm) {
                        onResult(true)
                    } else {
                        pendingMicCallback = onResult
                        requestMicLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
            )
        }
    }
}
