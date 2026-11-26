package com.pocketbotwin.app

import android.content.Context
import android.os.Build
import com.pocketbotwin.core.model.SleepRecord
import com.pocketbotwin.core.model.SleepStage
import com.samsung.sleepscore.SleepScoreAlgorithm
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

internal data class NativeSleepScoreResult(
    val factors: List<Int>, val nightScore: Int?, val napScore: Int?, val efficiencyPercent: Int,
    val algorithm: String = "Samsung native sleepscore (experimental)",
    val librarySha256: String = NativeSleepScore.LIBRARY_SHA256,
)

/** Score and efficiency are separate from TFLite stage classification. No fabricated input gaps. */
internal object NativeSleepScore {
    const val LIBRARY_SHA256 = "6ced549ad82deb57e8e933d4c05158b2fbea9c06ec3a5dba34aa3dbaf2ac2b36"
    private const val APK_SHA256 = "ea381f9ec2e46224164e1e3865e1a81b6af8df3681acbec0490d0ffae178fef0"
    private var loaded = false

    @Synchronized
    fun importPack(context: Context, healthApk: File): File {
        require(healthApk.isFile && healthApk.length() in 1..1_000_000_000L)
        require(hash(healthApk) == APK_SHA256) { "Unrecognized Samsung Health APK" }
        val bytes = ZipFile(healthApk).use { zip ->
            val entry = requireNotNull(zip.getEntry("lib/arm64-v8a/libsleepscore.so"))
            require(entry.size == 24648L)
            zip.getInputStream(entry).use { it.readBytes() }.also { require(it.size == 24648) }
        }
        require(MessageDigest.getInstance("SHA-256").digest(bytes).hex() == LIBRARY_SHA256)
        val target = path(context)
        require(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
        if (target.exists()) {
            require(hash(target) == LIBRARY_SHA256)
            return target
        }
        val temporary = File.createTempFile("score-", ".tmp", target.parentFile)
        try {
            temporary.outputStream().use { it.write(bytes); it.fd.sync() }
            require(temporary.setReadOnly() && temporary.renameTo(target))
        } finally { temporary.delete() }
        return target
    }

    internal fun epochs(record: SleepRecord): IntArray {
        record.validate()
        require(record.complete && record.stages.isNotEmpty()) { "Complete stages required for sleep scoring" }
        require(record.spanMillis % 30000 == 0L)
        val result = ArrayList<Int>()
        var next = record.start
        for (interval in record.stages) {
            require(interval.start == next && (interval.end - interval.start) % 30000 == 0L) {
                "Gaps or partial epochs cannot be sleep-scored"
            }
            val stage = when (interval.stage) {
                SleepStage.DEEP -> 0
                SleepStage.LIGHT -> 1
                SleepStage.AWAKE -> 2
                SleepStage.REM -> 3
                SleepStage.UNKNOWN -> throw IllegalArgumentException("Unknown sleep epoch cannot be scored")
            }
            repeat(((interval.end - interval.start) / 30000).toInt()) { result.add(stage) }
            next = interval.end
        }
        require(next == record.end && result.size in 2..5760)
        return result.toIntArray()
    }

    @Synchronized
    fun score(context: Context, record: SleepRecord): NativeSleepScoreResult {
        val stages = epochs(record)
        if (!loaded) {
            require(Build.SUPPORTED_ABIS.contains("arm64-v8a"))
            val file = path(context)
            require(file.isFile && file.length() == 24648L && hash(file) == LIBRARY_SHA256) {
                "Verified private sleep-score pack is not installed"
            }
            System.load(file.absolutePath)
            loaded = true
        }
        val algorithm = SleepScoreAlgorithm()
        // Native selector 1 = 30-second SRBR/8ACC epochs; the second long is offset, not end time.
        val result = requireNotNull(algorithm.getSleepScore(stages, record.start, record.offsetSeconds * 1000L, 1))
        require(result.size == 32) { "Unexpected sleep-score native output" }
        val efficiency = algorithm.getSleepEfficiency(stages)
        require(efficiency in 0..100)
        return NativeSleepScoreResult(result.take(30), result[30].takeIf { it in 0..100 },
            result[31].takeIf { it in 0..100 }, efficiency)
    }

    private fun path(context: Context) = File(context.noBackupFilesDir, "native-health/arm64-v8a/libsleepscore.so")
    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest().hex()
    }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
}
