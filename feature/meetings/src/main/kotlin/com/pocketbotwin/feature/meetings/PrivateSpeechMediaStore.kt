package com.pocketbotwin.feature.meetings

import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import android.media.*
import android.net.Uri
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.model.AudioFormat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.util.UUID

/** Private cache only. References never resolve arbitrary paths and cleanup never follows symlinks. */
class PrivateSpeechMediaStore(context: Context) {
    private val root = File(context.cacheDir, "speech").apply { mkdirs() }
    private val maxCacheBytes = 32L * 1024 * 1024
    private val storageMutex = Mutex()
    private fun file(ref: String): File {
        require(ref.matches(Regex("speech:[a-f0-9-]{36}\\.(mp3|wav|m4a|webm)")))
        return File(root, ref.substringAfter(':')).also { require(it.canonicalFile.parentFile == root.canonicalFile) }
    }
    suspend fun readAudio(ref: String, maxBytes: Int): ByteArray = withContext(Dispatchers.IO) {
        val source = file(ref); require(source.length() in 1..maxBytes.toLong())
        source.inputStream().use { input -> input.readBounded(maxBytes).also { require(it.size <= maxBytes) } }
    }
    suspend fun saveAudio(operationId: ActionId, bytes: ByteArray, format: AudioFormat): String {
        var target: File? = null
        try {
            return withContext(Dispatchers.IO) { storageMutex.withLock {
                require(bytes.size in 1..20 * 1024 * 1024)
                cleanupExpired()
                require(root.listFiles().orEmpty().sumOf { it.length() } + bytes.size <= maxCacheBytes) { "Private speech cache is full" }
                val extension = when (format.mimeType) { "audio/mpeg" -> "mp3"; "audio/wav" -> "wav"; "audio/mp4" -> "m4a"; "audio/webm" -> "webm"; else -> error("Unsupported media") }
                val ref = "speech:${UUID.randomUUID()}.$extension"
                val destination = file(ref); target = destination
                destination.outputStream().use { it.write(bytes); it.flush() }
                currentCoroutineContext().ensureActive()
                ref
            } }
        } catch (problem: Exception) {
            // Also handles prompt cancellation while dispatching the completed IO result back.
            withContext(NonCancellable + Dispatchers.IO) { target?.delete() }
            throw problem
        }
    }
    suspend fun deleteAudio(ref: String) = withContext(Dispatchers.IO) { file(ref).delete(); Unit }
    suspend fun importAudio(context: Context, uri: Uri, format: AudioFormat, maxBytes: Int = 20 * 1024 * 1024): Pair<String, Int> = withContext(Dispatchers.IO) {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBounded(maxBytes) } ?: error("Cannot open selected audio")
        try { require(bytes.size in 1..maxBytes); saveAudio(ActionId(UUID.randomUUID().toString()), bytes, format) to bytes.size }
        finally { bytes.fill(0) }
    }
    suspend fun localPath(ref: String): String = withContext(Dispatchers.IO) { file(ref).absolutePath }
    suspend fun cleanupExpired() = withContext(Dispatchers.IO) {
        val cutoff = System.currentTimeMillis() - 60 * 60 * 1_000
        root.listFiles().orEmpty().filter { it.canonicalFile.parentFile == root.canonicalFile && it.lastModified() < cutoff }.forEach { it.delete() }
    }
}

/** Owns playback focus. Leaving the voice screen cancels and deletes temporary output. */
class SpeechAudioPlayer(context: Context, private val media: PrivateSpeechMediaStore) {
    private val context = context.applicationContext
    private val audio = context.applicationContext.getSystemService(AudioManager::class.java)
    private val playbackMutex = Mutex()
    private var player: MediaPlayer? = null
    private var completion: CompletableDeferred<Unit>? = null
    private var focus: AudioFocusRequest? = null
    private var noisyRegistered = false
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) stop() }
    }
    private val mutableState = MutableStateFlow(PlaybackState.IDLE)
    val state: StateFlow<PlaybackState> = mutableState.asStateFlow()
    suspend fun play(output: SpeechOutput) = withContext(Dispatchers.Main.immediate) {
        val ref = output.audioRef ?: return@withContext
        check(playbackMutex.tryLock()) { "Playback is already active" }
        try {
        stop()
        val done = CompletableDeferred<Unit>(); completion = done
        val attrs = AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).setUsage(AudioAttributes.USAGE_MEDIA).build()
        val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener { if (it != AudioManager.AUDIOFOCUS_GAIN) { player?.pause(); completion?.cancel(); mutableState.value = PlaybackState.STOPPED } }.build()
        focus = focusRequest
        try {
            check(audio.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            mutableState.value = PlaybackState.PREPARING
            ContextCompat.registerReceiver(context, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED); noisyRegistered = true
            player = MediaPlayer().apply {
                setAudioAttributes(attrs); setDataSource(media.localPath(ref))
                setOnPreparedListener { mutableState.value = PlaybackState.PLAYING; it.start() }
                setOnCompletionListener { done.complete(Unit) }
                setOnErrorListener { _, _, _ -> done.completeExceptionally(IllegalStateException("Playback failed")); true }
                prepareAsync()
            }
            withTimeout(10 * 60 * 1_000L) { done.await() }; mutableState.value = PlaybackState.COMPLETED
        } catch (cancelled: CancellationException) { mutableState.value = PlaybackState.STOPPED; throw cancelled }
          catch (problem: Exception) { mutableState.value = PlaybackState.ERROR; throw problem }
        finally {
            player?.release(); player = null; completion = null; audio.abandonAudioFocusRequest(focusRequest); focus = null
            if (noisyRegistered) { runCatching { context.unregisterReceiver(noisy) }; noisyRegistered = false }
            withContext(NonCancellable) { runCatching { media.deleteAudio(ref) } }
        }
        } finally { playbackMutex.unlock() }
    }
    fun stop() { player?.let { runCatching { it.stop() } }; completion?.cancel(); mutableState.value = PlaybackState.STOPPED }
    fun close() { stop(); player?.release(); player = null; focus?.let { audio.abandonAudioFocusRequest(it) }; focus = null; if (noisyRegistered) { runCatching { context.unregisterReceiver(noisy) }; noisyRegistered = false } }
}

private fun InputStream.readBounded(limit: Int): ByteArray {
    val output = ByteArrayOutputStream(); val buffer = ByteArray(8192)
    while (true) { val n = read(buffer); if (n < 0) break; require(output.size() + n <= limit); output.write(buffer, 0, n) }
    return output.toByteArray()
}
