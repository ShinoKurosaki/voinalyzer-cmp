package app.voinalyzer.cmp.io

import app.voinalyzer.cmp.ml.AndroidContextHolder
import java.io.File

actual object PlatformStorage {
    private fun rootDir(): File? {
        val ctx = AndroidContextHolder.appContext ?: return null
        val dir = File(ctx.filesDir, "voinalyzer_data")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    actual fun readText(fileName: String): String? {
        val dir = rootDir() ?: return null
        val f = File(dir, fileName)
        return if (f.exists() && f.isFile) runCatching { f.readText(Charsets.UTF_8) }.getOrNull() else null
    }

    actual fun writeText(fileName: String, content: String) {
        val dir = rootDir() ?: return
        runCatching {
            val f = File(dir, fileName)
            f.parentFile?.mkdirs()
            f.writeText(content, Charsets.UTF_8)
        }
    }

    actual fun saveRecordingWav(id: String, wavBytes: ByteArray): String? {
        val dir = rootDir() ?: return null
        return runCatching {
            val recDir = File(dir, "recordings")
            if (!recDir.exists()) recDir.mkdirs()
            val out = File(recDir, "$id.wav")
            out.writeBytes(wavBytes)
            out.absolutePath
        }.getOrNull()
    }

    actual fun readFileBytes(absolutePath: String): ByteArray? {
        val f = File(absolutePath)
        return if (f.exists() && f.isFile) runCatching { f.readBytes() }.getOrNull() else null
    }

    actual fun storageDirectoryPath(): String = rootDir()?.absolutePath ?: "files/voinalyzer_data"
}
