package com.pocketbotwin.app

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import com.pocketbotwin.adapter.stt.whisper.*
import android.media.MediaMetadataRetriever
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

@Serializable data class IngestPending(val operation:String,val payload:JsonObject,val key:String)
@Serializable data class IngestDisk(val connection:ScheduleConfiguration?=null,val sourceId:String?=null,val name:String="",val mime:String="",
    val size:Long=0,val digest:String="",val uploadId:String?=null,val offset:Long=0,val finished:Boolean=false,
    val jobId:String?=null,val pending:IngestPending?=null,val transcript:String="",val stage:String="Choose or record audio")
data class IngestUi(val disk:IngestDisk,val busy:Boolean=false,val message:String?=null)

/** Home microphone/import uses the same reviewed Whisper profile as Voice and Meetings. */
class IngestController(private val context:Context,private val secrets:SecretStore,
    private val transport:HttpTransport=SafeHttpTransport(),
    private val profiles:SpeechProfileRepository=(context.applicationContext as PocketApplication).root.settings,
    private val inspect:(File,String)->Pair<AudioFormat,Long> = ::inspectAudio) {
    private val dir=File(context.filesDir,"voice-ingest")
    private val file=AtomicFile(File(dir,"state.json"))
    private val json=Json {ignoreUnknownKeys=true;encodeDefaults=true}
    private var broken=false
    // Keep legacy recordings, reviewed transcripts and job metadata on upgrade. Never dispatch them to the old service.
    private var disk=try {if(file.baseFile.exists() || File(file.baseFile.path+".bak").exists())json.decodeFromString<IngestDisk>(file.readFully().decodeToString()) else IngestDisk()} catch(_:Exception){broken=true;IngestDisk()}
    private val mutable=MutableStateFlow(IngestUi(disk,message=if(broken) "Saved voice state needs recovery; it has not been reset" else null))
    val state=mutable.asStateFlow()
    val speechProfiles=profiles.observeProfiles()
    private val lock=Mutex()
    private suspend fun save(next:IngestDisk)=withContext(Dispatchers.IO+NonCancellable) {
        check(!broken);dir.mkdirs();val out=file.startWrite()
        try {out.write(json.encodeToString(next).toByteArray());file.finishWrite(out)} catch(e:Exception){file.failWrite(out);throw e}
        disk=next;mutable.update {it.copy(disk=next)}
    }
    private suspend fun action(block:suspend ()->Unit)=lock.withLock {
        if(broken)return@withLock
        mutable.update {it.copy(busy=true,message=null)}
        try {withContext(Dispatchers.IO){block()}}
        catch(e:CancellationException){mutable.update {it.copy(message="Transcription interrupted. Saved audio is retained; retry explicitly.")};throw e}
        catch(_:Exception){mutable.update {it.copy(message="Could not transcribe. Check the Whisper profile and select audio no longer than two minutes. Saved audio and reviewed text are retained.")}}
        finally {mutable.update {it.copy(busy=false)}}
    }
    suspend fun importAudio(uri:Uri)=action {
        check(disk.sourceId==null)
        val mime=context.contentResolver.getType(uri).orEmpty().let {if(it in setOf("audio/x-wav","audio/wave"))"audio/wav" else it}
        check(mime in WhisperProtocol.MIME_EXTENSIONS)
        val id=UUID.randomUUID().toString();dir.mkdirs();val target=File(dir,"$id.audio")
        try {
            context.contentResolver.openInputStream(uri)!!.use {input->target.outputStream().use {out->
                val buffer=ByteArray(64*1024);var size=0L
                while(true){val n=input.read(buffer);if(n<0)break;size+=n;check(size<=MAX_BYTES);out.write(buffer,0,n)}
            }}
            check(target.length()>0)
            check(inspect(target,mime).second in 1..WhisperEndpoint.MAX_DURATION_MILLIS)
            save(disk.copy(sourceId=id,name="Voice recording",mime=mime,size=target.length(),digest=hash(target),stage="Ready to upload"))
        } finally {if(disk.sourceId!=id)target.delete()}
    }
    suspend fun acceptRecording(recording:File)=action {
        check(disk.sourceId==null && recording.canonicalFile==File(dir,"recording.m4a").canonicalFile)
        check(recording.length() in 1..MAX_BYTES)
        check(inspect(recording,"audio/mp4").second in 1..WhisperEndpoint.MAX_DURATION_MILLIS)
        val id=UUID.randomUUID().toString();val target=File(dir,"$id.audio")
        recording.copyTo(target,overwrite=false)
        try {save(disk.copy(sourceId=id,name="Voice recording.m4a",mime="audio/mp4",size=target.length(),digest=hash(target),stage="Ready to upload"));recording.delete()}
        finally {if(disk.sourceId!=id)target.delete()}
    }
    fun recordingFile():File {dir.mkdirs();return File(dir,"recording.m4a")}
    private fun source():File {val id=requireNotNull(disk.sourceId);require(id.matches(Regex("[a-f0-9-]{36}")));return File(dir,"$id.audio").also {check(it.length()==disk.size && hash(it)==disk.digest)}}
    suspend fun begin(approvedProfile:SpeechProfile?=null)=action {
        check(disk.sourceId!=null)
        if(disk.stage=="Transcription: complete")return@action
        val current=profiles.observeProfiles().first().firstOrNull {it.id.value=="voice-stt"}
        val selected=requireNotNull(approvedProfile ?: current)
        check(selected==current){"Speech settings changed; review the destination again"}
        check(WhisperProtocol.validate(selected)==null)
        val source=source()
        val (format,duration)=inspect(source,disk.mime)
        check(duration in 1..WhisperEndpoint.MAX_DURATION_MILLIS)
        val pinned=selected.copy(audioFormat=format,retention=AudioRetentionPolicy(deleteAfterProcessing=false))
        val adapter=WhisperTranscriptionService(profiles,secrets,transport,{ref,max ->
            check(ref==disk.sourceId && source.length()<=max);source().readBytes()
        },{})
        save(disk.copy(stage="Transcribing with Whisper"))
        val result=adapter.forApprovedProfile(pinned).start(SpeechInput(ActionId(UUID.randomUUID().toString()),pinned.id,
            requireNotNull(disk.sourceId),format,disk.size,duration,remoteTransmissionApproved=true))
        when(result) {
            is Outcome.Success -> {
                check(result.value.text.length<=16_000){"Transcript exceeds the chat review limit"}
                save(disk.copy(transcript=result.value.text,stage="Transcription: complete"))
            }
            is Outcome.Failure -> {save(disk.copy(stage="Transcription: failed"));mutable.update {it.copy(message=result.error.userMessage)}}
            is Outcome.Unsupported -> {save(disk.copy(stage="Transcription: failed"));mutable.update {it.copy(message=result.reason)}}
        }
    }
    // Legacy remote jobs have no meaning on the new device. No polling or automatic replay.
    suspend fun checkStatus()=action {
        if(disk.stage!="Transcription: complete")mutable.update {it.copy(message="Saved audio is ready for an explicit Whisper retry. No request was sent.")}
    }
    suspend fun edit(text:String)=action {require(text.length<=16_000);save(disk.copy(transcript=text))}
    suspend fun clear()=action {
        val old=disk.sourceId;save(IngestDisk());old?.let {File(dir,"$it.audio").delete()}
    }
    companion object {
        const val MAX_BYTES=20L*1024*1024
        internal fun inspectAudio(file:File,mime:String):Pair<AudioFormat,Long> {
            if(mime=="audio/wav") {
                require(file.length() in 1..MAX_BYTES)
                val bytes=file.readBytes()
                try {return requireNotNull(WhisperProtocol.wavMetadata(bytes))}finally{bytes.fill(0)}
            }
            val retriever=MediaMetadataRetriever()
            return try {
                retriever.setDataSource(file.absolutePath)
                AudioFormat(mime) to requireNotNull(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull())
            }finally{retriever.release()}
        }
        private fun hash(file:File):String {val digest=java.security.MessageDigest.getInstance("SHA-256");file.inputStream().use {input->val bytes=ByteArray(65536);while(true){val n=input.read(bytes);if(n<0)break;digest.update(bytes,0,n)}};return digest.digest().joinToString(""){"%02x".format(it)}}
    }
}
