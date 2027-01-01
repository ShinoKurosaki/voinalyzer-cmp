package app.voinalyzer.cmp.io

expect object PlatformStorage {
    fun readText(fileName: String): String?
    fun writeText(fileName: String, content: String)
    fun saveRecordingWav(id: String, wavBytes: ByteArray): String?
    fun readFileBytes(absolutePath: String): ByteArray?
    fun storageDirectoryPath(): String
}
