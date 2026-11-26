package com.pocketbotwin.feature.capture.data

import com.pocketbotwin.core.model.AttachmentId
import java.io.File
import java.util.UUID

data class CaptureCleanupResult(val filesDeleted: Int = 0, val bytesReclaimed: Long = 0, val failures: Int = 0)

/** Caller holds the capture store lock and has read every authoritative reference source. */
internal object CaptureFileCleanup {
    fun run(directory: File, referenced: Set<AttachmentId>, olderThanEpochMillis: Long): CaptureCleanupResult {
        if (!directory.exists()) return CaptureCleanupResult()
        val files = checkNotNull(directory.listFiles()) { "Capture directory could not be read" }
        val parent = directory.canonicalFile
        var count = 0; var bytes = 0L; var failures = 0
        for (file in files) {
            val id = file.name.substringBeforeLast('.')
            if (runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false).not() ||
                file.extension !in setOf("bin", "partial") || !file.isFile ||
                file.canonicalFile != File(parent, file.name) || file.lastModified() >= olderThanEpochMillis ||
                referenced.any { it.value == id }) continue
            val size = file.length()
            if (file.delete()) { count++; bytes += size } else failures++
        }
        return CaptureCleanupResult(count, bytes, failures)
    }
}
