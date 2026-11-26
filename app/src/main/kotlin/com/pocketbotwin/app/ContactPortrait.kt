package com.pocketbotwin.app

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

@Composable fun ContactPortrait(controller:SharedContactsController,frame:JsonObject?,name:String,thumb:Boolean) {
    val id=frame?.get("id")?.jsonPrimitive?.contentOrNull
    var retry by remember(id,thumb) {mutableIntStateOf(0)}
    val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null,id,thumb,retry) {
        value=try {withContext(Dispatchers.IO) {
            if(id==null)return@withContext null
            val bytes=(controller.portrait(id,thumb,refresh=retry>0) as? Outcome.Success)?.value ?: return@withContext null
            val options=BitmapFactory.Options().apply {inJustDecodeBounds=true}
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
            require(options.outWidth>0 && options.outHeight>0 && options.outWidth.toLong()*options.outHeight<=50_000_000)
            options.inSampleSize=1;while(options.outWidth/options.inSampleSize>1024 || options.outHeight/options.inSampleSize>1024)options.inSampleSize*=2
            options.inJustDecodeBounds=false
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)?.asImageBitmap()
        }} catch(e:CancellationException){throw e} catch(_:Exception){null}
    }
    val bitmap=image
    if(bitmap!=null) {
        val x=frame?.get("focusX")?.jsonPrimitive?.floatOrNull?.takeIf {it.isFinite()}?.coerceIn(0f,1f) ?: .5f
        val y=frame?.get("focusY")?.jsonPrimitive?.floatOrNull?.takeIf {it.isFinite()}?.coerceIn(0f,1f) ?: .5f
        val zoom=frame?.get("zoom")?.jsonPrimitive?.floatOrNull?.takeIf {it.isFinite()}?.coerceIn(1f,8f) ?: 1f
        Canvas(Modifier.size(if(thumb)56.dp else 192.dp).clip(if(thumb)CircleShape else MaterialTheme.shapes.medium).semantics {contentDescription="Portrait of $name"}) {
            val crop=(minOf(bitmap.width,bitmap.height)/zoom).toInt().coerceAtLeast(1)
            drawImage(bitmap,srcOffset=IntOffset(((bitmap.width-crop)*x).toInt(),((bitmap.height-crop)*y).toInt()),srcSize=IntSize(crop,crop),dstSize=IntSize(size.width.toInt(),size.height.toInt()))
        }
    } else if(id!=null)TextButton(onClick={retry++}) {Text(if(thumb) "Photo" else "Load linked portrait")}
    else Surface(shape=CircleShape,color=MaterialTheme.colorScheme.surfaceVariant,modifier=Modifier.size(if(thumb)56.dp else 80.dp)) {Box(contentAlignment=androidx.compose.ui.Alignment.Center){Text(name.firstOrNull()?.uppercase().orEmpty(),style=MaterialTheme.typography.headlineMedium)}}
}
