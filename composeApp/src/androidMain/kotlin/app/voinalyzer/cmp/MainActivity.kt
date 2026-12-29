package app.voinalyzer.cmp

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import app.voinalyzer.cmp.ml.AndroidContextHolder
import app.voinalyzer.cmp.ui.VoinalyzerApp

class MainActivity : ComponentActivity() {
    private var pendingMicCallback: ((Boolean) -> Unit)? = null
    private var pendingWavCallback: ((String, ByteArray) -> Unit)? = null
    private var pendingWavError: ((String) -> Unit)? = null

    private val requestMicLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val cb = pendingMicCallback
        pendingMicCallback = null
        cb?.invoke(granted)
    }

    private val openWavLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val cb = pendingWavCallback
        val err = pendingWavError
        pendingWavCallback = null
        pendingWavError = null
        if (uri == null) return@registerForActivityResult
        try {
            val name = queryDisplayName(uri) ?: "imported.wav"
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            if (bytes == null || bytes.isEmpty()) {
                err?.invoke("无法读取所选 WAV 文件内容。")
            } else {
                cb?.invoke(name, bytes)
            }
        } catch (t: Throwable) {
            err?.invoke("读取音频失败：${t.message ?: "未知错误"}")
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Throwable) {
            null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AndroidContextHolder.appContext = applicationContext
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
                pickWavFile = { onPicked, onError ->
                    pendingWavCallback = onPicked
                    pendingWavError = onError
                    openWavLauncher.launch(arrayOf("audio/wav", "audio/x-wav", "audio/*", "*/*"))
                },
            )
        }
    }
}
