package com.pocketbotwin.app

import android.content.Context
import android.os.Build
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Explicit private research provisioning. No network access and no proprietary code in the APK.
 * No collector calls this loader: native processing remains unqualified until reference replay.
 */
internal object NativeTemperaturePack {
    const val LIBRARY_SHA256 = "b646fd5b19c7dcc52d67fabc1b24d2966e9d149113237e0721b1fcfc21b39b5c"
    private const val HEALTH_SHA256 = "ea381f9ec2e46224164e1e3865e1a81b6af8df3681acbec0490d0ffae178fef0"
    private const val LIBRARY = "libstpr.so"
    private var loaded = false

    /** Imports only the exact inspected ARM64 library from the exact user-owned Samsung Health build. */
    @Synchronized
    fun importPack(context: Context, healthApk: File): File {
        require(healthApk.isFile && healthApk.length() in 1..1_000_000_000L)
        require(sha256(healthApk) == HEALTH_SHA256) { "Unrecognized Samsung Health APK" }
        val bytes = ZipFile(healthApk).use { zip ->
            val entry = requireNotNull(zip.getEntry("lib/arm64-v8a/$LIBRARY"))
            require(entry.size == 119512L)
            zip.getInputStream(entry).use { stream ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= 119512)
                    output.write(buffer, 0, count)
                }
                output.toByteArray().also { require(it.size == 119512) }
            }
        }
        require(sha256(bytes) == LIBRARY_SHA256) { "Native library digest mismatch" }
        val directory = File(context.noBackupFilesDir, "native-health/arm64-v8a")
        require(directory.isDirectory || directory.mkdirs())
        val target = File(directory, LIBRARY)
        if (target.exists()) {
            require(target.isFile && sha256(target) == LIBRARY_SHA256) { "Existing private pack is invalid" }
            return target
        }
        val temporary = File.createTempFile("temperature-", ".tmp", directory)
        try {
            temporary.outputStream().use { it.write(bytes); it.fd.sync() }
            require(temporary.setReadOnly())
            require(temporary.renameTo(target)) { "Could not install private native pack" }
        } finally {
            temporary.delete()
        }
        return target
    }

    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        require(Build.SUPPORTED_ABIS.contains("arm64-v8a")) { "Private temperature pack requires ARM64" }
        val file = File(context.noBackupFilesDir, "native-health/arm64-v8a/$LIBRARY")
        require(file.isFile && file.length() == 119512L && sha256(file) == LIBRARY_SHA256) {
            "Verified private temperature pack is not installed"
        }
        System.load(file.absolutePath)
        loaded = true
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().hex()
    }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
}
