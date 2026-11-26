package com.pocketbotwin.app

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaRecorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*

@Composable fun IngestScreen(controller:IngestController,onInsert:(String)->Unit,onBack:()->Unit,onOtherVoice:()->Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    val disk=state.disk
    val profiles by controller.speechProfiles.collectAsStateWithLifecycle(initialValue=emptyList())
    val whisper=profiles.firstOrNull {it.id.value=="voice-stt" && it.route==SpeechRoute.WHISPER_COMPATIBLE && it.protocol==WhisperEndpoint.PROTOCOL}
    val scope=rememberCoroutineScope()
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current
    var recorder by remember {mutableStateOf<MediaRecorder?>(null)}
    var recorded by remember {mutableStateOf(controller.recordingFile().exists())}
    var recordingError by remember {mutableStateOf<String?>(null)}
    var review by rememberSaveable(disk.sourceId) {mutableStateOf(disk.transcript)}
    var loadedTranscript by rememberSaveable(disk.sourceId) {mutableStateOf(disk.transcript)}
    LaunchedEffect(disk.transcript) {if(review==loadedTranscript){review=disk.transcript};loadedTranscript=disk.transcript}
    fun stopRecording() {
        val active=recorder ?: return
        recorder=null
        try {active.stop();recorded=true} catch(_:Exception){recordingError="Recording was too short or interrupted. Record again.";controller.recordingFile().delete();recorded=false}
        finally {active.release()}
    }
    fun startRecording() {
        if(state.busy || disk.sourceId!=null || recorder!=null)return
        if(com.pocketbotwin.feature.meetings.MeetingRecordingService.state.value.active){recordingError="Stop the meeting recording first";return}
        val active=MediaRecorder()
        try {
            active.setAudioSource(MediaRecorder.AudioSource.MIC)
            active.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            active.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            active.setAudioSamplingRate(16000);active.setAudioEncodingBitRate(64000)
            active.setMaxDuration(WhisperEndpoint.MAX_DURATION_MILLIS.toInt()-1000);active.setMaxFileSize(IngestController.MAX_BYTES)
            active.setOutputFile(controller.recordingFile().absolutePath)
            active.setOnInfoListener {_,what,_->if(what==MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED || what==MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED)stopRecording()}
            active.prepare();active.start();recorder=active;recorded=false;recordingError=null
        } catch(_:Exception){active.release();recordingError="Microphone recording could not start. Import an audio file instead."}
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {if(it)startRecording() else recordingError="Microphone permission was denied. Audio import remains available."}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->uri?.let {scope.launch {controller.importAudio(it)}}}
    val latestStop by rememberUpdatedState(::stopRecording)
    DisposableEffect(lifecycle) {
        val observer=LifecycleEventObserver {_,event->if(event==Lifecycle.Event.ON_STOP)latestStop()}
        lifecycle.lifecycle.addObserver(observer)
        onDispose {lifecycle.lifecycle.removeObserver(observer);latestStop()}
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Row {TextButton(onClick=onBack){Text("Back")};TextButton(onClick=onOtherVoice){Text("Other voice options")}}
        Text("Voice input",style=MaterialTheme.typography.headlineSmall)
        Text("Record up to two minutes or choose an audio file up to 20 MiB. Review the transcript before inserting it into chat.")
        if(whisper==null) Button(onClick=onOtherVoice,enabled=!state.busy){Text("Configure Whisper")}
        else Text("Whisper: ${whisper.endpoint?.origin}${whisper.endpoint?.pathScope} ? English / Mandarin auto-detect")
        if(disk.sourceId==null) {
            Row {
                Button(onClick={if(recorder!=null)stopRecording() else if(ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)startRecording() else permission.launch(Manifest.permission.RECORD_AUDIO)},enabled=!state.busy){Text(if(recorder!=null) "Stop recording" else "Record")}
                TextButton(onClick={picker.launch(arrayOf("audio/*"))},enabled=!state.busy && recorder==null){Text("Choose audio")}
            }
            if(recorded && recorder==null)Button(onClick={scope.launch {controller.acceptRecording(controller.recordingFile());if(controller.state.value.disk.sourceId!=null)recorded=false}},enabled=!state.busy){Text("Use saved recording")}
        }
        recordingError?.let {Text(it)}
        if(recorder!=null)Text("Recording microphone audio. Leaving this screen stops recording.")
        if(disk.sourceId!=null) {
            Text("${disk.name} ? ${disk.size/1024} KiB")
            Text(disk.stage)
            if(disk.stage!="Transcription: complete")Button(onClick={whisper?.let {profile->scope.launch {controller.begin(profile)}}},enabled=!state.busy && whisper!=null){Text("Upload and transcribe")}
            if(disk.stage=="Transcription: complete") {
                OutlinedTextField(review,{if(it.length<=16000)review=it},label={Text("Review transcript")},modifier=Modifier.fillMaxWidth(),minLines=4,maxLines=12)
                Text(if(review==disk.transcript) "Review saved on this device" else "Review has unsaved edits")
                Row {
                    TextButton(onClick={scope.launch {controller.edit(review)}},enabled=!state.busy){Text("Save review")}
                    Button(onClick={scope.launch {controller.edit(review);if(controller.state.value.disk.transcript==review)onInsert(review)}},enabled=!state.busy && review.isNotBlank() && review.length<=16000){Text("Insert into chat")}
                }
            }
            TextButton(onClick={scope.launch {controller.clear()}},enabled=!state.busy){Text("Start another recording")}
        }
        if(state.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        state.message?.let {Text(it,color=MaterialTheme.colorScheme.error)}
        Text("Upload and transcribe sends this recording to the Whisper device shown above. Review the result before inserting it into chat. Local audio stays until you start another recording; interrupted requests are not automatically resent.",style=MaterialTheme.typography.bodySmall)
    }
}
