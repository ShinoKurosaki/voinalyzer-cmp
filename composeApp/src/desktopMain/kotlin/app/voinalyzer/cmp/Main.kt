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
import kotlin.concurrent.thread

fun main() = application {
    val windowIcon = runCatching {
        Thread.currentThread().contextClassLoader
            ?.getResourceAsStream("voinalyzer_icon.png")
            ?.use { ImageIO.read(it)?.toPainter() }
    }.getOrNull()

    Window(
        onCloseRequest = ::exitApplication,
        title = "Voinalyzer CMP",
        icon = windowIcon,
        state = rememberWindowState(width = 480.dp, height = 880.dp),
    ) {
        VoinalyzerApp(
            platformName = "Desktop JVM",
            requestMicPermission = { onResult -> onResult(true) },
            pickWavFile = { onPicked, onError ->
                try {
                    val dialog = FileDialog(null as Frame?, "选择 WAV 文件", FileDialog.LOAD)
                    dialog.file = "*.wav"
                    dialog.isVisible = true
                    val dir = dialog.directory
                    val file = dialog.file
                    if (dir != null && file != null) {
                        val f = File(dir, file)
                        onPicked(f.name, f.readBytes())
                    }
                } catch (t: Throwable) {
                    onError("读取 WAV 失败：${t.message ?: "未知错误"}")
                }
            },
            pickOnnxFile = { slot, onStaged, onError ->
                try {
                    val dialog = FileDialog(null as Frame?, "选择 ${slot.labelZh} (.onnx)", FileDialog.LOAD)
                    dialog.file = "*.onnx"
                    dialog.isVisible = true
                    val dir = dialog.directory
                    val file = dialog.file
                    if (dir != null && file != null) {
                        val src = File(dir, file)
                        val home = System.getProperty("user.home") ?: "."
                        val dstDir = File(home, ".voinalyzer/models").apply { mkdirs() }
                        val tmp = File(dstDir, "${slot.fileName}.tmp")
                        thread(start = true, isDaemon = true, name = "VoinalyzerDesktopOnnxCopy") {
                            try {
                                src.inputStream().use { inp ->
                                    tmp.outputStream().use { out -> inp.copyTo(out, 4 * 1024 * 1024) }
                                }
                                onStaged(tmp.absolutePath)
                            } catch (t: Throwable) {
                                runCatching { tmp.delete() }
                                onError("模型复制失败：${t.message ?: "未知错误"}")
                            }
                        }
                    }
                } catch (t: Throwable) {
                    onError("打开选择器失败：${t.message ?: "未知错误"}")
                }
            },
        )
    }
}
