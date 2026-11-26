package com.pocketbotwin.app

import android.content.Context
import android.os.Build
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Private provisioning from inspected user-owned artifacts; no proprietary binaries in our APK. */
internal object NativeHealthPack {
    const val SPO2_LIBRARY_SHA256 = "b7673b80d33cd9b653f46fc30c79a772c3b37a38c9b5a57367910c0fd3b4d969"
    private const val PLUGIN_SHA256 = "a45589cdcc7262e89b47371b7e10ca1434a813edf1b75f83669c49abdfceb933"
    private const val LIBRARY = "lib_secspo2post.sensor.samsung.so"
    private var loaded = false

    /** Imports only the exact inspected ARM64 library from the exact user-owned plugin build. */
    @Synchronized
    fun importSpO2(context: Context, pluginApk: File): File {
        require(pluginApk.isFile && pluginApk.length() in 1..1_000_000_000L)
        require(sha256(pluginApk) == PLUGIN_SHA256) { "Unrecognized ring plugin APK" }
        val bytes = ZipFile(pluginApk).use { zip ->
            val entry = requireNotNull(zip.getEntry("lib/arm64-v8a/$LIBRARY"))
            require(entry.size == 21776L)
            zip.getInputStream(entry).use { stream ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= 21776)
                    output.write(buffer, 0, count)
                }
                output.toByteArray().also { require(it.size == 21776) }
            }
        }
        require(sha256(bytes) == SPO2_LIBRARY_SHA256) { "Native library digest mismatch" }
        val directory = File(context.noBackupFilesDir, "native-health/arm64-v8a")
        require(directory.isDirectory || directory.mkdirs())
        val target = File(directory, LIBRARY)
        if (target.exists()) {
            require(target.isFile && sha256(target) == SPO2_LIBRARY_SHA256) { "Existing private pack is invalid" }
            return target
        }
        val temporary = File.createTempFile("spo2-", ".tmp", directory)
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
    fun loadSpO2(context: Context) {
        if (loaded) return
        require(Build.SUPPORTED_ABIS.contains("arm64-v8a")) { "Private SpO2 pack requires ARM64" }
        val file = File(context.noBackupFilesDir, "native-health/arm64-v8a/$LIBRARY")
        require(file.isFile && file.length() == 21776L && sha256(file) == SPO2_LIBRARY_SHA256) {
            "Verified private SpO2 pack is not installed"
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
