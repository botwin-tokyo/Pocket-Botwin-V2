package com.pocketbotwin.app

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.pocketbotwin.adapter.companion.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.capture.data.CaptureLocalStore
import com.pocketbotwin.feature.home.HomeRepository
import kotlinx.coroutines.*

class ChatImageStore(context:Context,private val home:HomeRepository):CompanionImageSource {
    private val files=CaptureLocalStore(context)
    override suspend fun read(id:AttachmentId):Outcome<CompanionImage> = withContext(Dispatchers.IO) {
        try {
            val a=home.getAttachment(id) ?: return@withContext Outcome.Unsupported("The selected image is unavailable")
            if(a.mimeType !in CompanionMedia.MIME_TYPES || a.sizeBytes !in 1..CompanionMedia.MAX_BYTES.toLong())return@withContext Outcome.Unsupported("Companion accepts images up to 4 MiB each; documents can be added as reviewed text.")
            val bytes=ByteArray(a.sizeBytes.toInt())
            java.io.DataInputStream(files.file(a).inputStream()).use {it.readFully(bytes);require(it.read()==-1)}
            val image=CompanionImage(a.displayName,a.mimeType,bytes,a.sha256.orEmpty())
            if(!CompanionMedia.valid(image)){bytes.fill(0);return@withContext Outcome.Unsupported("The saved image changed. Select it again.")}
            Outcome.Success(image)
        } catch(e:CancellationException){throw e} catch (_:Exception){Outcome.Unsupported("The selected image cannot be read; your draft is retained")}
    }
    suspend fun preview(id:AttachmentId)=withContext(Dispatchers.IO) {
        val a=home.getAttachment(id) ?: return@withContext null
        val file=files.file(a)
        val options=BitmapFactory.Options().apply {inJustDecodeBounds=true}
        BitmapFactory.decodeFile(file.path,options)
        require(options.outWidth>0 && options.outHeight>0 && options.outWidth.toLong()*options.outHeight<=50_000_000)
        options.inSampleSize=1
        while(options.outWidth/options.inSampleSize>768 || options.outHeight/options.inSampleSize>768)options.inSampleSize*=2
        options.inJustDecodeBounds=false
        a.displayName to BitmapFactory.decodeFile(file.path,options)?.asImageBitmap()
    }
}

@Composable fun ChatImagePreviews(ids:List<AttachmentId>,store:ChatImageStore) {
    ids.forEach { id -> key(id) {
        val preview by produceState<Pair<String,androidx.compose.ui.graphics.ImageBitmap?>?>(null,id,store) {
            value=try {store.preview(id)} catch(e:CancellationException){throw e} catch(_:Exception){"Attachment preview unavailable" to null}
        }
        Column(Modifier.fillMaxWidth().padding(vertical=4.dp)) {
            Text(preview?.first ?: "Loading attachment…",style=MaterialTheme.typography.labelSmall)
            preview?.second?.let {Image(it,contentDescription=preview?.first,contentScale=ContentScale.Fit,modifier=Modifier.fillMaxWidth().heightIn(max=220.dp))}
        }
    } }
}
