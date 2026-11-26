package com.pocketbotwin.app

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.pocketbotwin.adapter.companion.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.SafeHttpTransport
import kotlinx.coroutines.*

/** Authenticated content IDs only. Arbitrary Markdown URLs never receive credentials. */
@Composable fun SharedChatImages(message:Message,root:AppCompositionRoot) {
    val scope=rememberCoroutineScope()
    var busy by remember(message.id) {mutableStateOf(false)}
    var images by remember(message.id) {mutableStateOf<List<Pair<String,ImageBitmap>>>(emptyList())}
    var failed by remember(message.id) {mutableStateOf(false)}
    if(images.isEmpty())TextButton(enabled=!busy,onClick={scope.launch {
        busy=true;failed=false
        try {images=withContext(Dispatchers.IO) {
            val conversation=root.home.getConversation(message.conversationId)!!
            val profile=root.settings.get(conversation.connectionId!!)!!
            require(profile.mode==ConnectionMode.COMPANION)
            val mapping=root.home.getSessionMapping(message.conversationId,profile.id)!!
            require(CompanionSessions(profile,SafeHttpTransport(),root.secrets).belongs(mapping))
            val media=CompanionMedia(profile,SafeHttpTransport(),root.secrets)
            message.remoteImageIds.distinct().take(4).map {id ->
                val image=(media.download(id) as? Outcome.Success)?.value ?: error("Image unavailable")
                try {
                    val options=BitmapFactory.Options().apply {inJustDecodeBounds=true}
                    BitmapFactory.decodeByteArray(image.bytes,0,image.bytes.size,options)
                    require(options.outWidth>0 && options.outHeight>0 && options.outWidth.toLong()*options.outHeight<=50_000_000)
                    options.inSampleSize=1
                    while(options.outWidth/options.inSampleSize>768 || options.outHeight/options.inSampleSize>768)options.inSampleSize*=2
                    options.inJustDecodeBounds=false
                    image.name to requireNotNull(BitmapFactory.decodeByteArray(image.bytes,0,image.bytes.size,options)).asImageBitmap()
                } finally {image.bytes.fill(0)}
            }
        }} catch(e:CancellationException){throw e} catch(_:Exception){failed=true}
        finally {busy=false}
    }}) {Text(if(busy) "Loading images?" else if(failed) "Retry shared images" else "View shared images (${message.remoteImageIds.size})")}
    images.forEach {(name,bitmap)->Image(bitmap,contentDescription=name,contentScale=ContentScale.Fit,modifier=Modifier.fillMaxWidth().heightIn(max=220.dp))}
    if(failed)Text("Image unavailable. Reconnect to the original Companion and try again.",style=MaterialTheme.typography.bodySmall)
}
