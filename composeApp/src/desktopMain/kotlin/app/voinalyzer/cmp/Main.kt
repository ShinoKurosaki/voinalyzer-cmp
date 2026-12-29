package app.voinalyzer.cmp

import androidx.compose.ui.graphics.toPainter
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.voinalyzer.cmp.ui.VoinalyzerApp
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import javax.imageio.ImageIO

fun main() = application {
    val windowIcon = runCatching {
        Thread.currentThread().contextClassLoader
            ?.getResourceAsStream("voinalyzer_icon.png")
            ?.use { ImageIO.read(it)?.toPainter() }
    }.getOrNull()

    Window(
        onCloseRequest = ::exitApplication,
        title = "Voinalyzer CMP — Compose Multiplatform + MD3",
        icon = windowIcon,
        state = rememberWindowState(width = 480.dp, height = 880.dp),
    ) {
        VoinalyzerApp(
            platformName = "Desktop JVM",
            requestMicPermission = { onResult -> onResult(true) },
            pickWavFile = { onPicked, onError ->
                try {
                    val dialog = FileDialog(null as Frame?, "选择 WAV 音频文件", FileDialog.LOAD)
                    dialog.file = "*.wav"
                    dialog.isVisible = true
                    val dir = dialog.directory
                    val file = dialog.file
                    if (dir != null && file != null) {
                        val f = File(dir, file)
                        onPicked(f.name, f.readBytes())
                    }
                } catch (t: Throwable) {
                    onError("读取 WAV 文件失败：${t.message ?: "未知错误"}")
                }
            },
        )
    }
}
