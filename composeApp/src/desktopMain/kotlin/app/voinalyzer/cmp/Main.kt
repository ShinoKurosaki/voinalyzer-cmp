package app.voinalyzer.cmp

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.voinalyzer.cmp.ui.VoinalyzerApp

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "Voinalyzer — Compose Multiplatform (实验版)",
        state = rememberWindowState(width = 460.dp, height = 860.dp),
    ) {
        VoinalyzerApp(
            platformName = "Desktop JVM",
            requestMicPermission = { onResult -> onResult(true) },
        )
    }
}
