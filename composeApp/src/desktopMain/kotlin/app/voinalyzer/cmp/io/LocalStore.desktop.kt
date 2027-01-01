package app.voinalyzer.cmp.io

import java.io.File

actual object PlatformStorage {
    private fun rootDir(): File {
        val home = System.getProperty("user.home") ?: "."
        val dir = File(home, ".voinalyzer-cmp")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    actual fun readText(fileName: String): String? {
        val f = File(rootDir(), fileName)
        return if (f.exists() && f.isFile) runCatching { f.readText(Charsets.UTF_8) }.getOrNull() else null
    }

    actual fun writeText(fileName: String, content: String) {
        runCatching {
            val f = File(rootDir(), fileName)
            f.parentFile?.mkdirs()
            f.writeText(content, Charsets.UTF_8)
        }
    }

    actual fun saveRecordingWav(id: String, wavBytes: ByteArray): String? = runCatching {
        val recDir = File(rootDir(), "recordings")
        if (!recDir.exists()) recDir.mkdirs()
        val out = File(recDir, "$id.wav")
        out.writeBytes(wavBytes)
        out.absolutePath
    }.getOrNull()

    actual fun readFileBytes(absolutePath: String): ByteArray? {
        val f = File(absolutePath)
        return if (f.exists() && f.isFile) runCatching { f.readBytes() }.getOrNull() else null
    }

    actual fun storageDirectoryPath(): String = rootDir().absolutePath
}
