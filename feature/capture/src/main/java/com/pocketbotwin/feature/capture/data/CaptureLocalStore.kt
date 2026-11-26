package com.pocketbotwin.feature.capture.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import androidx.room.withTransaction
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.capture.domain.CaptureDraft
import com.pocketbotwin.feature.capture.domain.CaptureSelection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/** Files are copied immediately so revoked picker grants cannot invalidate an acknowledged local draft. */
class CaptureLocalStore(context: Context, private val database: CaptureDatabase = CaptureDatabase.open(context.applicationContext)) {
    private val context = context.applicationContext
    private val sources = File(this.context.filesDir, "capture_sources")
    private val review = AtomicFile(File(this.context.filesDir, "capture_review_v1.json"))
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private val lock = locks.getOrPut(sources.canonicalPath) { Mutex() }

    private suspend fun <T> locked(block: suspend () -> T): T = withContext(Dispatchers.IO) { lock.withLock { block() } }

    suspend fun restore(): CaptureDraft? = locked { restoreUnlocked() }
    private suspend fun restoreUnlocked(): CaptureDraft? {
        return database.withTransaction {
            database.operations().active()?.let { row ->
                require(row.payload.toByteArray().size <= 1_000_000)
                return@withTransaction json.decodeFromString<CaptureDraft>(row.payload).also(::validate)
            }
            // One-time legacy import is bounded and validated before the durable Room commit.
            if (!review.baseFile.exists()) return@withTransaction null
            require(review.baseFile.length() <= 1_000_000)
            val legacy=json.decodeFromString<CaptureDraft>(review.openRead().bufferedReader().use { it.readText() })
            validate(legacy)
            database.operations().put(CaptureOperationEntity(payload=json.encodeToString(legacy),revision=1,updatedAt=System.currentTimeMillis()))
            legacy
        }.also { if(it!=null) review.delete() }
    }
    suspend fun save(draft: CaptureDraft) = locked {
        validate(draft)
        val payload=json.encodeToString(draft)
        require(payload.toByteArray().size <= 1_000_000)
        database.withTransaction {
            val old=database.operations().active()
            database.operations().put(CaptureOperationEntity(payload=payload,revision=(old?.revision ?: 0)+1,updatedAt=System.currentTimeMillis()))
        }
        review.delete()
    }
    suspend fun clearReview() = locked { database.operations().clear(); review.delete() }
    private fun validate(draft:CaptureDraft) {
        require(draft.operationId.isNotBlank() && draft.operationId.length<=200)
        require(draft.reviewedText.length<=CaptureSelection.MAX_REVIEW_CHARACTERS)
        require(draft.noteTitle.length<=500)
        draft.attachment?.let { require(it.sizeBytes in 1..CaptureSelection.MAX_LOCAL_BYTES && it.mimeType in CaptureSelection.supportedMimeTypes) }
    }
    /** Read references while imports/review commits are excluded. Never substitute an empty set on failure.
     * The one-minute grace period also preserves imports returned to a caller but not yet saved as a review.
     */
    suspend fun cleanupUnreferenced(
        homeReferences: suspend () -> Set<AttachmentId>,
        activeReview: Set<AttachmentId>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): CaptureCleanupResult = locked {
        val reviewReferences = listOfNotNull(restoreUnlocked()?.attachment?.id)
        val live = homeReferences() + reviewReferences + activeReview
        CaptureFileCleanup.run(sources, live, nowEpochMillis - 60_000)
    }

    suspend fun import(uri: Uri, source: String = "Android system picker"): Attachment = locked {
        require(uri.scheme == "content") { "Only selected content-provider files are accepted." }
        val resolver = context.contentResolver
        val mime = resolver.getType(uri)?.lowercase() ?: throw IOException("The provider did not identify the file type.")
        require(mime in CaptureSelection.supportedMimeTypes) { "Choose a JPEG, PNG, WebP, HEIF, PDF, or plain-text file." }
        var displayName = "Selected file"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val name = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val size = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (name >= 0) displayName = cursor.getString(name)?.filterNot { it.isISOControl() }?.take(200)?.ifBlank { "Selected file" } ?: displayName
                if (size >= 0 && !cursor.isNull(size)) require(cursor.getLong(size) <= CaptureSelection.MAX_LOCAL_BYTES) { "Choose a file smaller than 20 MiB." }
            }
        }
        check(sources.isDirectory || sources.mkdirs())
        require(checkNotNull(sources.listFiles()).sumOf { it.length() } <= 200L*1024*1024-CaptureSelection.MAX_LOCAL_BYTES) { "Capture storage limit reached. Remove unneeded attachments, then use Clean up unused captures." }
        val id = AttachmentId(UUID.randomUUID().toString())
        val pending = File(sources, "${id.value}.partial")
        val target = File(sources, "${id.value}.bin")
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(pending).use { output ->
                    val buffer = ByteArray(16_384)
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count == -1) break
                        total += count
                        require(total <= CaptureSelection.MAX_LOCAL_BYTES) { "Choose a file smaller than 20 MiB." }
                        output.write(buffer, 0, count); digest.update(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            } ?: throw IOException("This selected file is no longer available. Pick it again.")
            require(total > 0) { "The selected file is empty." }
            validateSignature(pending, mime)
            check(pending.renameTo(target))
            Attachment(id, displayName, mime, total, target.toURI().toString(), digest.digest().joinToString("") { "%02x".format(it) },
                Provenance(source = source, sourceId = id.value, capturedAtEpochMillis = System.currentTimeMillis()))
        } finally { pending.delete() }
    }

    fun file(attachment: Attachment): File {
        val uri = Uri.parse(attachment.localContentRef)
        require(uri.scheme == "file")
        val file = File(requireNotNull(uri.path)).canonicalFile
        require(file.parentFile == sources.canonicalFile && file.name == "${attachment.id.value}.bin")
        require(file.exists() && file.length() == attachment.sizeBytes)
        return file
    }
    suspend fun plainText(attachment: Attachment): String = withContext(Dispatchers.IO) {
        require(attachment.mimeType in CaptureSelection.textMimeTypes || attachment.mimeType==CaptureSelection.DOCX)
        if(attachment.mimeType==CaptureSelection.DOCX)return@withContext readDocxText(file(attachment))
        file(attachment).bufferedReader(Charsets.UTF_8).use { reader ->
            val chars = CharArray(CaptureSelection.MAX_REVIEW_CHARACTERS + 1)
            var total = 0
            while (total < chars.size) {
                val count = reader.read(chars, total, chars.size - total)
                if (count < 0) break
                total += count
            }
            require(total <= CaptureSelection.MAX_REVIEW_CHARACTERS) { "Text is too long for review. Choose a smaller file." }
            String(chars, 0, total)
        }
    }
    suspend fun remove(attachment: Attachment, referenced:Set<AttachmentId>) = locked {
        require(attachment.id !in referenced && restoreUnlocked()?.attachment?.id != attachment.id) { "Attachment is still referenced" }
        file(attachment).delete()
    }

    private fun validateSignature(file: File, mime: String) {
        val prefix = ByteArray(16)
        val count = file.inputStream().use { it.read(prefix) }
        val valid = when (mime) {
            "image/jpeg" -> count >= 3 && prefix[0] == 0xff.toByte() && prefix[1] == 0xd8.toByte() && prefix[2] == 0xff.toByte()
            "image/png" -> count >= 8 && prefix.copyOfRange(0, 8).contentEquals(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
            "image/gif" -> count >= 6 && String(prefix,0,6,Charsets.US_ASCII) in setOf("GIF87a","GIF89a")
            "image/webp" -> count >= 12 && String(prefix, 0, 4, Charsets.US_ASCII) == "RIFF" && String(prefix, 8, 4, Charsets.US_ASCII) == "WEBP"
            "image/heic", "image/heif" -> count >= 16 && String(prefix, 4, 4, Charsets.US_ASCII) == "ftyp" && String(prefix, 8, 4, Charsets.US_ASCII) in setOf("heic", "heix", "hevc", "hevx", "mif1", "msf1")
            "application/pdf" -> count >= 5 && String(prefix, 0, 5, Charsets.US_ASCII) == "%PDF-"
            in CaptureSelection.textMimeTypes -> true
            CaptureSelection.DOCX -> count>=4 && prefix[0]==80.toByte() && prefix[1]==75.toByte() && prefix[2]==3.toByte() && prefix[3]==4.toByte()
            else -> false
        }
        require(valid) { "The selected file does not match its reported type." }
    }
    private companion object { val locks = ConcurrentHashMap<String, Mutex>() }
}
