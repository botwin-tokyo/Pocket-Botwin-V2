package com.pocketbotwin.feature.meetings

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.*
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.SpeechProfile
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Capture starts only from a fresh in-process user gesture in a resumed Activity. No boot/restart path. */
class MeetingRecordingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val running = AtomicBoolean(false)
    @Volatile private var stopReason = "Stopped by you"
    @Volatile private var stoppedByUser = true
    private var capture: Job? = null
    private var recorder: AudioRecord? = null
    private var focus: AudioFocusRequest? = null
    private lateinit var audio: AudioManager
    private lateinit var store: DurableMeetingAudioStore

    override fun onCreate() {
        super.onCreate()
        audio = getSystemService(AudioManager::class.java)
        store = DurableMeetingAudioStore(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Meeting recording", NotificationManager.IMPORTANCE_LOW).apply { description = "Visible microphone recording with a Stop action" })
    }
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { requestStop("Stopped by you", true); if (capture == null) stopSelf(); return START_NOT_STICKY }
        val ticket = intent?.getStringExtra(TICKET)
        val grant = synchronized(GESTURE_LOCK) { pendingGesture?.takeIf { it.ticket == ticket }.also { pendingGesture = null } }
        if (capture != null || grant == null || SystemClock.elapsedRealtime() - grant.createdAt !in 0..5_000 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED || !notificationsVisible(this)) {
            if (capture == null) { mutableState.value = RecordingUiState(message = "Recording was not started. Open Meetings and grant microphone and recording notifications."); stopSelf() }
            return START_NOT_STICKY
        }
        try {
            startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (_: Exception) {
            mutableState.value = RecordingUiState(message = "Android blocked microphone recording. Start again while Meetings is visible."); stopSelf(); return START_NOT_STICKY
        }
        running.set(true)
        stoppedByUser = true; stopReason = "Stopped by you"
        mutableState.value = RecordingUiState(active = true, meetingId = grant.meetingId, message = "Connecting to Whisper")
        capture = scope.launch { capture(grant) }
        return START_NOT_STICKY
    }
    private suspend fun capture(grant: GestureGrant) {
        var sender: Job? = null
        val captured = MutableStateFlow(CapturedPcm())
        var wakeLock: PowerManager.WakeLock? = null
        var sessionId: String? = null
        var writer: PcmSegmentWriter? = null
        var terminal = MeetingRecordingStatus.COMPLETE
        var recordingCallback: AudioManager.AudioRecordingCallback? = null
        var routingListener: AudioRouting.OnRoutingChangedListener? = null
        try {
            withContext(Dispatchers.IO) { store.recoverInterrupted(); store.cleanupExpired(); store.create(grant.meetingId, grant.retain).also { session ->
                MeetingAudioRetentionWorker.schedule(this@MeetingRecordingService, session)
            } }.also {
                sessionId = it.id; mutableState.value = mutableState.value.copy(sessionId = it.id)
            }
            wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:meeting").apply { acquire(MeetingAudioLimits.MAX_DURATION_MILLIS + 120_000) }
            val host = application as LiveTranscriptionHost
            val id = requireNotNull(sessionId)
            sender = scope.launch(Dispatchers.IO) {
                while (isActive) {
                    try {
                        deliverMeetingAudio(store, id, captured, { receive ->
                            host.openLiveTranscription(grant.profile, receive).also {
                                mutableState.update { state -> state.copy(message = "Streaming saved audio to Whisper") }
                            }
                        }) { text -> mutableState.update { it.copy(liveText = text) } }
                        break
                    } catch (failure: Exception) {
                        currentCoroutineContext().ensureActive()
                        mutableState.update { it.copy(message = "Recording locally. Whisper is behind and will retry.") }
                        if (captured.value.finished) break
                        delay(2_000)
                    }
                }
            }
            val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE).setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener { change -> if (change != AudioManager.AUDIOFOCUS_GAIN) requestStop("Audio interrupted by another app or call", false) }.build()
            check(audio.requestAudioFocus(focus!!) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { "Audio is in use" }
            val minBuffer = AudioRecord.getMinBufferSize(MeetingAudioLimits.SAMPLE_RATE, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)
            check(minBuffer > 0) { "This device does not support 16 kHz PCM microphone capture" }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                throw SecurityException("Microphone permission revoked")
            recorder = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(android.media.AudioFormat.Builder().setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(MeetingAudioLimits.SAMPLE_RATE).setChannelMask(android.media.AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(maxOf(minBuffer * 2, MeetingAudioLimits.BYTES_PER_SECOND)).build()
            val source = checkNotNull(recorder)
            check(source.state == AudioRecord.STATE_INITIALIZED)
            recordingCallback = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                    if (configs.orEmpty().any { it.clientAudioSessionId == source.audioSessionId && it.isClientSilenced }) requestStop("Android silenced the microphone; recording stopped", false)
                }
            }.also { source.registerAudioRecordingCallback(mainExecutor, it) }
            var routedDevice: Int? = null
            routingListener = AudioRouting.OnRoutingChangedListener { routing ->
                val next = routing.routedDevice?.id
                if (routedDevice != null && next != routedDevice) requestStop("Microphone route changed; recording stopped", false)
                routedDevice = next
            }.also { source.addOnRoutingChangedListener(it, Handler(Looper.getMainLooper())) }
            if (!running.get()) return
            source.startRecording(); check(source.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val start = SystemClock.elapsedRealtime()
            var lastData = start
            var committedBytes = 0L
            var ordinal = 0
            var lastPermissionCheck = 0L
            var lastStateUpdate = 0L
            withContext(Dispatchers.IO) {
                val buffer = ByteArray(3200)
                try {
                    while (running.get()) {
                        ensureActive()
                        if (SystemClock.elapsedRealtime() - start >= MeetingAudioLimits.MAX_DURATION_MILLIS || ordinal >= MeetingAudioLimits.MAX_SEGMENTS) {
                            stopReason = "Two-hour recording limit reached"; break
                        }
                        if (SystemClock.elapsedRealtime() - lastPermissionCheck >= 1_000) {
                            if (!notificationsVisible(this@MeetingRecordingService)) { requestStop("Recording notifications were disabled", false); break }
                            if (ContextCompat.checkSelfPermission(this@MeetingRecordingService, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                requestStop("Microphone permission was revoked", false); break
                            }
                            lastPermissionCheck = SystemClock.elapsedRealtime()
                        }
                        val count = source.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
                        check(count >= 0) { "Microphone read failed" }
                        if (count == 0) {
                            check(SystemClock.elapsedRealtime() - lastData < 10_000) { "Microphone stopped delivering audio" }
                            delay(10); continue
                        }
                        check(count % 2 == 0) { "Incomplete PCM frame" }
                        lastData = SystemClock.elapsedRealtime()
                        var offset = 0
                        while (offset < count) {
                            val segment = writer ?: store.openSegment(sessionId!!, ordinal, System.currentTimeMillis()).also { writer = it }
                            val copied = minOf(count - offset, MeetingAudioLimits.remainingBytes(segment.pcmBytes))
                            segment.write(buffer, offset, copied); offset += copied
                            if (segment.pcmBytes == MeetingAudioLimits.SEGMENT_PCM_BYTES) {
                                store.commit(sessionId!!, segment); writer = null; ordinal++; committedBytes += segment.pcmBytes
                                if (ordinal >= MeetingAudioLimits.MAX_SEGMENTS) break
                            }
                        }
                        captured.value = CapturedPcm(committedBytes + (writer?.pcmBytes ?: 0))
                        if (SystemClock.elapsedRealtime() - lastStateUpdate >= 250 || mutableState.value.completedSegments != ordinal) {
                            var peak = 0
                            for (i in 0 until count step 2) {
                                val sample = ((buffer[i].toInt() and 255) or (buffer[i+1].toInt() shl 8)).toShort().toInt()
                                peak = maxOf(peak, kotlin.math.abs(sample))
                            }
                            mutableState.update { it.copy(durationMillis = MeetingAudioLimits.duration(committedBytes + (writer?.pcmBytes ?: 0)),
                                completedSegments = ordinal, level = peak / 32768f) }
                            lastStateUpdate = SystemClock.elapsedRealtime()
                        }
                    }
                } finally { buffer.fill(0) }
            }
            if (!stoppedByUser) terminal = MeetingRecordingStatus.INTERRUPTED
        } catch (cancelled: CancellationException) {
            terminal = MeetingRecordingStatus.INTERRUPTED; stopReason = "Recording service interrupted"
        } catch (_: SecurityException) {
            terminal = MeetingRecordingStatus.FAILED; stopReason = "Microphone permission was revoked"
        } catch (_: Exception) {
            terminal = MeetingRecordingStatus.FAILED; stopReason = "Recording stopped: microphone unavailable, interrupted audio, or storage limit reached"
        } finally { withContext(NonCancellable) {
            running.set(false)
            if (terminal == MeetingRecordingStatus.COMPLETE && !stoppedByUser) terminal = MeetingRecordingStatus.INTERRUPTED
            recorder?.let { source ->
                recordingCallback?.let { runCatching { source.unregisterAudioRecordingCallback(it) } }
                routingListener?.let { runCatching { source.removeOnRoutingChangedListener(it) } }
                runCatching { source.stop() }; source.release()
            }; recorder = null
            focus?.let { audio.abandonAudioFocusRequest(it) }; focus = null
            mutableState.update { it.copy(finishing = true, level = 0f, message = "Finishing transcript…") }
            withContext(Dispatchers.IO) {
                sessionId?.let { id ->
                    runCatching { writer?.let { store.commit(id, it) } }.onFailure {
                        runCatching { writer?.close() }
                        terminal = MeetingRecordingStatus.FAILED
                        stopReason = "Recording interrupted while saving; reopen Meetings to recover audio"
                    }
                }
            }
            captured.value = captured.value.copy(finished = true)
            withTimeoutOrNull(70_000) { sender?.join() }
            sender?.cancelAndJoin()
            if (wakeLock?.isHeld == true) wakeLock?.release()
            withContext(Dispatchers.IO) {
                sessionId?.let { id ->
                    if (store.get(id)?.streamComplete == false) stopReason += ". Saved audio can resume transcription"
                    store.finish(id, terminal, stopReason)
                }
            }
            mutableState.value = mutableState.value.copy(active = false, finishing = false, message = "$stopReason. Completed text is saved on this device.")
            capture = null; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
        } }
    }
    private fun requestStop(reason: String, byUser: Boolean) { if (running.getAndSet(false)) { stopReason = reason; stoppedByUser = byUser } }
    private fun notification(): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, MeetingRecordingService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = packageManager.getLaunchIntentForPackage(packageName)?.putExtra("open_meeting", true)?.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)?.let { PendingIntent.getActivity(this, 2, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Meeting microphone is recording").setContentText("Audio is being saved on this phone. Tap Stop to finish.")
            .setOngoing(true).setSilent(true).setCategory(NotificationCompat.CATEGORY_SERVICE).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open).addAction(android.R.drawable.ic_media_pause, "Stop recording", stop).build()
    }
    override fun onDestroy() { requestStop("Recording service interrupted", false); scope.cancel(); super.onDestroy() }
    data class RecordingUiState(val active: Boolean = false, val meetingId: String? = null, val sessionId: String? = null,
                                val durationMillis: Long = 0, val completedSegments: Int = 0, val message: String = "Ready for a meeting", val liveText: String = "", val finishing: Boolean = false, val level: Float = 0f)
    private data class GestureGrant(val ticket: String, val meetingId: String, val retain: Boolean, val createdAt: Long, val profile: SpeechProfile)
    companion object {
        private const val CHANNEL = "meeting-recording"
        private const val NOTIFICATION = 4702
        private const val STOP = "com.pocketbotwin.meetings.STOP"
        private const val TICKET = "gesture-ticket"
        private val GESTURE_LOCK = Any()
        private var pendingGesture: GestureGrant? = null
        private val mutableState = MutableStateFlow(RecordingUiState())
        val state = mutableState.asStateFlow()
        fun notificationsVisible(context: Context): Boolean {
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
            return context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }
        /** Caller must pass a resumed Activity, never an application/background Context. */
        fun startFromUserGesture(activity: Activity, meetingId: String, retain: Boolean, profile: SpeechProfile) {
            check(activity is androidx.lifecycle.LifecycleOwner && activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) { "Open Meetings before recording" }
            check(ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { "Microphone permission is required" }
            check(notificationsVisible(activity)) { "Enable recording notifications before recording" }
            require(meetingId.isNotBlank() && meetingId.length <= 100)
            check(!state.value.active) { "A recording is already active" }
            val grant = GestureGrant(UUID.randomUUID().toString(), meetingId, retain, SystemClock.elapsedRealtime(), profile)
            synchronized(GESTURE_LOCK) {
                if (pendingGesture?.let { SystemClock.elapsedRealtime() - it.createdAt > 5_000 } == true) pendingGesture = null
                check(pendingGesture == null); pendingGesture = grant
            }
            try { ContextCompat.startForegroundService(activity, Intent(activity, MeetingRecordingService::class.java).putExtra(TICKET, grant.ticket)) }
            catch (failure: Exception) { synchronized(GESTURE_LOCK) { pendingGesture = null }; throw failure }
        }
        fun stop(context: Context) { if (state.value.active) context.startService(Intent(context, MeetingRecordingService::class.java).setAction(STOP)) }
    }
}
