package com.pocketbotwin.app

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketbotwin.adapter.companion.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import java.io.File

@Composable internal fun TransferPreview(meta:com.pocketbotwin.core.model.TransferAttachment,load:suspend ()->File,onClose:()->Unit) {
    var page by remember(meta.id){mutableIntStateOf(0)}
    var pages by remember(meta.id){mutableIntStateOf(1)}
    var retry by remember(meta.id){mutableIntStateOf(0)}
    var bitmap by remember(meta.id){mutableStateOf<ImageBitmap?>(null)}
    var text by remember(meta.id){mutableStateOf<CompanionText?>(null)}
    var error by remember(meta.id){mutableStateOf(false)}
    var loading by remember(meta.id){mutableStateOf(true)}
    LaunchedEffect(meta.id,page,retry) {
        loading=true;error=false;bitmap=null
        try {
            if(meta.mediaType.startsWith("text/") || meta.mediaType in setOf("application/json","application/xml")){
                val file=load()
                val value=withContext(Dispatchers.IO){file.inputStream().use {input->val bytes=ByteArray(262145);var count=0;while(count<bytes.size){val n=input.read(bytes,count,bytes.size-count);if(n<0)break;count+=n};bytes.copyOf(count)}}
                text=CompanionText(value.take(262144).toByteArray().toString(Charsets.UTF_8),value.size>262144)
            }
            else {
                val file=load()
                val rendered=withContext(Dispatchers.IO) {
                    if(meta.mediaType=="application/pdf")ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY).use {fd->PdfRenderer(fd).use {pdf->
                        val count=pdf.pageCount;require(count>0)
                        pdf.openPage(page.coerceAtMost(count-1)).use {p->
                            require(p.width>0 && p.height>0)
                            val scale=minOf(1080f/p.width,1800f/p.height)
                            val b=Bitmap.createBitmap((p.width*scale).toInt().coerceAtLeast(1),(p.height*scale).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
                            b.eraseColor(android.graphics.Color.WHITE);p.render(b,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            b.asImageBitmap() to count
                        }
                    }} else {
                        val o=BitmapFactory.Options().apply {inJustDecodeBounds=true};BitmapFactory.decodeFile(file.path,o)
                        require(o.outWidth>0 && o.outHeight>0 && o.outWidth.toLong()*o.outHeight<=50_000_000)
                        o.inSampleSize=1;while(o.outWidth/o.inSampleSize>1280 || o.outHeight/o.inSampleSize>1280)o.inSampleSize*=2
                        o.inJustDecodeBounds=false;requireNotNull(BitmapFactory.decodeFile(file.path,o)).asImageBitmap() to 1
                    }
                }
                bitmap=rendered.first;pages=rendered.second
            }
        }catch(e:CancellationException){throw e}catch(_:Exception){error=true}finally{loading=false}
    }
    Dialog(onDismissRequest=onClose,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxWidth(.96f).fillMaxHeight(.9f),shape=MaterialTheme.shapes.large) {
            Column(Modifier.padding(16.dp)) {
                Text(meta.filename,style=MaterialTheme.typography.titleMedium)
                Row {if(pages>1){TextButton(onClick={page--},enabled=page>0 && !loading){Text("Previous")};Text("${page+1} / $pages");TextButton(onClick={page++},enabled=page<pages-1 && !loading){Text("Next")}};Spacer(Modifier.weight(1f));TextButton(onClick=onClose){Text("Close preview")}}
                if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(error){Text("Preview unavailable. You can save the file or open it in another app.");TextButton(onClick={retry++}){Text("Retry preview")}}
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    bitmap?.let {Image(it,meta.filename,modifier=Modifier.fillMaxWidth())}
                    text?.let {SelectionContainer {Text(it.text)};if(it.truncated)Text("Preview shortened. Save the file for its full contents.")}
                }
            }
        }
    }
}
