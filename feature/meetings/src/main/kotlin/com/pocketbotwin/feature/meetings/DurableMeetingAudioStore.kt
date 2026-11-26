package com.pocketbotwin.feature.meetings

import android.content.Context
import com.pocketbotwin.core.model.AudioFormat
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

@Serializable enum class MeetingRecordingStatus { RECORDING, COMPLETE, INTERRUPTED, FAILED }
@Serializable data class DurableAudioSegment(
    val id: String,
    val ordinal: Int,
    val startedAtMillis: Long,
    val durationMillis: Long,
    val sizeBytes: Long,
    val sha256: String,
)
@Serializable data class SegmentTranscript(val segmentId: String, val text: String, val provider: String, val sourceId: String?, val createdAtMillis: Long, val profileFingerprint: String = "")
@Serializable data class RecordedMeetingSession(
    val id: String,
    val meetingId: String,
    val startedAtMillis: Long,
    val retainUntilMillis: Long,
    val deleteAfterTranscription: Boolean = true,
    val status: MeetingRecordingStatus = MeetingRecordingStatus.RECORDING,
    val segments: List<DurableAudioSegment> = emptyList(),
    val transcripts: List<SegmentTranscript> = emptyList(),
    val stopReason: String? = null,
    val liveText: String = "",
    val streamComplete: Boolean = false,
    val transcribedPcmBytes: Long = 0,
    val confirmedTextLength: Int = 0,
) {
    val durationMillis: Long get() = segments.sumOf { it.durationMillis }
    val sizeBytes: Long get() = segments.sumOf { it.sizeBytes }
}

/** Fixed, intentionally conservative device format. No hidden upload or recognizer loop. */
object MeetingAudioLimits {
    const val SAMPLE_RATE = 16_000
    const val BYTES_PER_SECOND = SAMPLE_RATE * 2 // PCM16 mono
    const val SEGMENT_MILLIS = 60_000L
    const val SEGMENT_PCM_BYTES = BYTES_PER_SECOND * 60
    const val MAX_DURATION_MILLIS = 2 * 60 * 60 * 1_000L
    const val MAX_SEGMENTS = 120
    const val MAX_STORE_BYTES = 256L * 1024 * 1024
    const val PENDING_RETENTION_MILLIS = 24 * 60 * 60 * 1_000L
    const val RETAINED_MILLIS = 7 * PENDING_RETENTION_MILLIS
    val FORMAT = AudioFormat("audio/wav", SAMPLE_RATE, 1)
    fun duration(pcmBytes: Long): Long = pcmBytes * 1_000 / BYTES_PER_SECOND
    fun remainingBytes(segmentBytes: Int) = (SEGMENT_PCM_BYTES - segmentBytes).also { require(segmentBytes in 0..SEGMENT_PCM_BYTES) }
    fun wavHeader(pcmBytes: Int): ByteArray {
        require(pcmBytes in 0..SEGMENT_PCM_BYTES && pcmBytes % 2 == 0)
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(pcmBytes + 36); put("WAVEfmt ".toByteArray()); putInt(16)
            putShort(1); putShort(1); putInt(SAMPLE_RATE); putInt(BYTES_PER_SECOND); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(pcmBytes)
        }.array()
    }
}

/** App-private no-backup files plus atomically replaced manifests. Call off the main thread. */
class DurableMeetingAudioStore(private val root: File, private val now: () -> Long = System::currentTimeMillis) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "meeting-audio"))
    init { check(root.mkdirs() || root.isDirectory) }
    private val json = Json { ignoreUnknownKeys = false }
    private fun directory(id: String): File {
        require(id.matches(Regex("[a-f0-9-]{36}")))
        return File(root, id).also { require(it.canonicalFile.parentFile == root.canonicalFile) }
    }
    private fun segmentFile(id: String, segment: DurableAudioSegment): File {
        require(segment.id.matches(Regex("[0-9]{3}-[0-9]{1,16}")))
        return File(directory(id), "${segment.id}.wav").also { require(it.canonicalFile.parentFile == directory(id).canonicalFile) }
    }
    fun get(id: String): RecordedMeetingSession? = synchronized(LOCK) {
        val manifest = File(directory(id), "session.json")
        if (!manifest.isFile) return@synchronized null
        require(manifest.canonicalFile.parentFile == directory(id).canonicalFile && manifest.length() <= 1_000_000)
        json.decodeFromString<RecordedMeetingSession>(manifest.readText()).also {
            require(it.id == id && it.segments.size <= MeetingAudioLimits.MAX_SEGMENTS && it.transcripts.size <= MeetingAudioLimits.MAX_SEGMENTS)
        }
    }
    fun sessions(meetingId: String? = null): List<RecordedMeetingSession> = synchronized(LOCK) {
        root.listFiles().orEmpty().filter { it.isDirectory && it.name.matches(Regex("[a-f0-9-]{36}")) }
            .mapNotNull { runCatching { get(it.name) }.getOrNull() }
            .filter { meetingId == null || it.meetingId == meetingId }.sortedByDescending { it.startedAtMillis }
    }
    fun create(meetingId: String, retain: Boolean): RecordedMeetingSession = synchronized(LOCK) {
        require(meetingId.isNotBlank() && meetingId.length <= 100)
        check(sessions().none { it.status == MeetingRecordingStatus.RECORDING }) { "Another recording needs recovery or is active" }
        cleanupExpired()
        require(usedBytes() + MeetingAudioLimits.SEGMENT_PCM_BYTES + 44 < MeetingAudioLimits.MAX_STORE_BYTES) { "Recording storage is full" }
        val time = now()
        RecordedMeetingSession(UUID.randomUUID().toString(), meetingId, time,
            time + if (retain) MeetingAudioLimits.RETAINED_MILLIS else MeetingAudioLimits.PENDING_RETENTION_MILLIS,
            deleteAfterTranscription = !retain).also { check(directory(it.id).mkdirs()); save(it) }
    }
    fun appendLiveText(id: String, text: String): String = synchronized(LOCK) {
        val session = requireNotNull(get(id))
        val combined = listOf(session.liveText, text.trim()).filter { it.isNotBlank() }.joinToString("\n")
        require(combined.length <= 80_000) { "Meeting transcript limit reached" }
        save(session.copy(liveText = combined))
        combined
    }
    fun completeStream(id: String) = synchronized(LOCK) { save(requireNotNull(get(id)).copy(streamComplete = true)) }
    internal fun savePreview(id: String, start: Long, text: String) = synchronized(LOCK) {
        val session = requireNotNull(get(id))
        require(session.transcribedPcmBytes == start && text.length <= 80_000)
        save(session.copy(liveText = text))
    }

    internal fun checkpoint(id: String, start: Long, end: Long, text: String) = synchronized(LOCK) {
        val session = requireNotNull(get(id))
        require(session.transcribedPcmBytes == start && end > start && text.length <= 80_000)
        save(session.copy(transcribedPcmBytes = end, liveText = text, confirmedTextLength = text.length))
    }

    internal fun readPcm(id: String, offset: Long, count: Int): ByteArray = synchronized(LOCK) {
        val ordinal = (offset / MeetingAudioLimits.SEGMENT_PCM_BYTES).toInt()
        val within = offset % MeetingAudioLimits.SEGMENT_PCM_BYTES
        require(ordinal in 0 until MeetingAudioLimits.MAX_SEGMENTS && count in 1..65_536)
        require(within + count <= MeetingAudioLimits.SEGMENT_PCM_BYTES)
        val dir = directory(id)
        val prefix = "%03d-".format(java.util.Locale.ROOT, ordinal)
        val file = dir.listFiles().orEmpty().single {
            it.name.startsWith(prefix) && it.extension in setOf("wav", "part") && it.canonicalFile.parentFile == dir.canonicalFile
        }
        RandomAccessFile(file, "r").use { input ->
            input.seek(44 + within)
            ByteArray(count).also { input.readFully(it) }
        }
    }
    private fun save(value: RecordedMeetingSession) {
        val target = File(directory(value.id), "session.json")
        val temporary = File(directory(value.id), "session.tmp")
        val bytes = json.encodeToString(value).toByteArray()
        require(bytes.size <= 1_000_000)
        FileOutputStream(temporary).use { it.write(bytes); it.fd.sync() }
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
    fun openSegment(sessionId: String, ordinal: Int, startedAtMillis: Long): PcmSegmentWriter = synchronized(LOCK) {
        val current = requireNotNull(get(sessionId))
        require(current.status == MeetingRecordingStatus.RECORDING && ordinal == current.segments.size && ordinal < MeetingAudioLimits.MAX_SEGMENTS)
        require(usedBytes() + MeetingAudioLimits.SEGMENT_PCM_BYTES + 44 <= MeetingAudioLimits.MAX_STORE_BYTES) { "Recording storage limit reached" }
        val id = "%03d-%d".format(java.util.Locale.ROOT, ordinal, startedAtMillis)
        PcmSegmentWriter(File(directory(sessionId), "$id.part"), id, ordinal, startedAtMillis)
    }
    fun commit(sessionId: String, writer: PcmSegmentWriter): DurableAudioSegment? = synchronized(LOCK) {
        val current = requireNotNull(get(sessionId))
        require(current.status == MeetingRecordingStatus.RECORDING && writer.ordinal == current.segments.size)
        val completed = writer.finish() ?: return@synchronized null
        val segment = describe(completed, writer.id, writer.ordinal, writer.startedAtMillis)
        save(current.copy(segments = current.segments + segment))
        segment
    }
    private fun describe(file: File, id: String, ordinal: Int, startedAt: Long): DurableAudioSegment {
        require(file.length() in 46..MeetingAudioLimits.SEGMENT_PCM_BYTES.toLong() + 44)
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> val buffer = ByteArray(8192); while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) } }
        return DurableAudioSegment(id, ordinal, startedAt, MeetingAudioLimits.duration(file.length() - 44), file.length(),
            digest.digest().joinToString("") { "%02x".format(it) })
    }
    fun finish(id: String, status: MeetingRecordingStatus, reason: String): RecordedMeetingSession = synchronized(LOCK) {
        require(status != MeetingRecordingStatus.RECORDING)
        requireNotNull(get(id)).copy(status = status, stopReason = reason.take(200)).also(::save)
    }
    /** No automatic microphone restart: finalized PCM is salvaged and marked interrupted. */
    fun recoverInterrupted(activeSessionId: String? = null) = synchronized(LOCK) {
        sessions().filter { it.status in setOf(MeetingRecordingStatus.RECORDING, MeetingRecordingStatus.FAILED) && it.id != activeSessionId }.forEach { session ->
            val recovered = session.segments.toMutableList()
            directory(session.id).listFiles().orEmpty().filter { it.name.matches(Regex("[0-9]{3}-[0-9]{1,16}\\.(part|wav)")) }
                .sortedBy { it.name }.forEach { file ->
                    if (file.canonicalFile.parentFile != directory(session.id).canonicalFile) return@forEach
                    val id = file.name.substringBeforeLast('.'); val ordinal = id.substringBefore('-').toInt()
                    if (recovered.any { it.id == id }) return@forEach
                    if (ordinal != recovered.size || ordinal >= MeetingAudioLimits.MAX_SEGMENTS) return@forEach
                    val bytes = ((file.length() - 44).coerceIn(0, MeetingAudioLimits.SEGMENT_PCM_BYTES.toLong()) / 2 * 2).toInt()
                    if (bytes == 0) { file.delete(); return@forEach }
                    RandomAccessFile(file, "rw").use { it.setLength(bytes + 44L); it.seek(0); it.write(MeetingAudioLimits.wavHeader(bytes)); it.fd.sync() }
                    val ready = File(file.parentFile, "$id.wav")
                    if (file != ready) check(file.renameTo(ready))
                    recovered += describe(ready, id, ordinal, id.substringAfter('-').toLong())
                }
            save(session.copy(status = MeetingRecordingStatus.INTERRUPTED, segments = recovered, stopReason = "Recording interrupted; recovered audio stays local"))
        }
    }
    fun readSegment(sessionId: String, segmentId: String): ByteArray = synchronized(LOCK) {
        val session = requireNotNull(get(sessionId)); require(session.status != MeetingRecordingStatus.RECORDING)
        require(session.retainUntilMillis > now()) { "Recording retention expired" }
        val segment = session.segments.single { it.id == segmentId }
        val file = segmentFile(sessionId, segment)
        val actual = describe(file, segment.id, segment.ordinal, segment.startedAtMillis)
        require(actual == segment) { "Recording segment changed" }
        file.readBytes()
    }
    fun saveTranscript(sessionId: String, value: SegmentTranscript): RecordedMeetingSession = synchronized(LOCK) {
        val current = requireNotNull(get(sessionId))
        require(current.status != MeetingRecordingStatus.RECORDING && current.segments.any { it.id == value.segmentId })
        require(value.text.isNotBlank() && value.text.length <= MeetingValidation.MAX_TRANSCRIPT)
        val all = current.transcripts.filterNot { it.segmentId == value.segmentId } + value
        require(all.sumOf { it.text.length } <= MeetingValidation.MAX_TRANSCRIPT)
        current.copy(transcripts = all).also(::save)
    }
    fun delete(sessionId: String) = synchronized(LOCK) {
        val session = get(sessionId)
        require(session?.status != MeetingRecordingStatus.RECORDING) { "Stop recording before deleting" }
        removeFiles(sessionId)
    }

    internal fun deleteIfExpired(id: String, activeId: String?): Boolean = synchronized(LOCK) {
        val session = get(id) ?: return@synchronized true
        if (session.retainUntilMillis > now() || id == activeId) return@synchronized false
        // A killed recorder can leave its manifest marked RECORDING indefinitely.
        removeFiles(id)
        true
    }

    private fun removeFiles(sessionId: String) {
        val dir = directory(sessionId)
        dir.listFiles().orEmpty().sortedBy { it.name == "session.json" }.forEach { if (it.canonicalFile.parentFile == dir.canonicalFile && it.isFile) check(it.delete()) }
        check(!dir.exists() || dir.delete())
    }
    fun cleanupExpired() = synchronized(LOCK) {
        sessions().filter { it.status != MeetingRecordingStatus.RECORDING && it.retainUntilMillis <= now() }.forEach { delete(it.id) }
    }
    private fun usedBytes(): Long = root.listFiles().orEmpty().filter { it.canonicalFile.parentFile == root.canonicalFile && it.isDirectory }
        .sumOf { dir -> dir.listFiles().orEmpty().filter { it.canonicalFile.parentFile == dir.canonicalFile && it.isFile }.sumOf { it.length() } }
    companion object { private val LOCK = Any() }
}

class PcmSegmentWriter internal constructor(private val partial: File, val id: String, val ordinal: Int, val startedAtMillis: Long) : AutoCloseable {
    private val output = run { check(partial.createNewFile()) { "Segment already exists" }; RandomAccessFile(partial, "rw") }
    var pcmBytes: Int = 0; private set
    private var closed = false
    private var lastSync = 0
    init { output.write(MeetingAudioLimits.wavHeader(0)) }
    fun write(bytes: ByteArray, offset: Int, count: Int) {
        check(!closed); require(offset >= 0 && count >= 0 && offset + count <= bytes.size && count % 2 == 0)
        require(pcmBytes + count <= MeetingAudioLimits.SEGMENT_PCM_BYTES)
        output.write(bytes, offset, count); pcmBytes += count
        if (pcmBytes - lastSync >= MeetingAudioLimits.BYTES_PER_SECOND) { output.fd.sync(); lastSync = pcmBytes }
    }
    fun finish(): File? {
        check(!closed)
        output.seek(0); output.write(MeetingAudioLimits.wavHeader(pcmBytes)); output.fd.sync(); close()
        if (pcmBytes == 0) { partial.delete(); return null }
        return File(partial.parentFile, "$id.wav").also { check(partial.renameTo(it)) }
    }
    override fun close() { if (!closed) { closed = true; output.close() } }
}
