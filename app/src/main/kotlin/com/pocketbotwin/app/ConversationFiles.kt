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

@Composable fun ConversationFilesButton(local:ConversationId?,root:AppCompositionRoot) {
    var open by rememberSaveable(local?.value) {mutableStateOf(false)}
    if(local!=null) {
        TextButton(onClick={open=true}){Text("Conversation files")}
        if(open)ConversationFilesDialog(local,root){open=false}
    }
}
@Composable internal fun ConversationFilesDialog(local:ConversationId,root:AppCompositionRoot,controllerOverride:ConversationFilesController?=null,onClose:()->Unit) {
    val context=LocalContext.current
    val controller=remember(local,root,controllerOverride){controllerOverride ?: ConversationFilesController(context.applicationContext,root,local)}
    val state by controller.state.collectAsStateWithLifecycle()
    val scope=rememberCoroutineScope()
    var busy by remember {mutableStateOf(false)}
    var message by remember {mutableStateOf<String?>(null)}
    var preview by remember {mutableStateOf<CompanionFile?>(null)}
    var pendingPath by rememberSaveable {mutableStateOf<String?>(null)}
    val save=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {result->
        val path=pendingPath;pendingPath=null
        if(result.resultCode==Activity.RESULT_OK && result.data?.data!=null && path!=null)scope.launch {
            busy=true
            try {withContext(Dispatchers.IO) {
                val source=File(path).canonicalFile;val base=File(context.cacheDir,"companion-files").canonicalFile
                require(source.path.startsWith(base.path+File.separator) && source.isFile && source.length()<=CompanionFiles.MAX_BYTES)
                context.contentResolver.openOutputStream(result.data!!.data!!,"wt")!!.use {out->source.inputStream().use {it.copyTo(out)}}
            };message="Attachment saved"} catch(e:CancellationException){throw e} catch(_:Exception){message="Could not save the attachment. The original is retained; try Save again."}finally{busy=false}
        }
    }
    LaunchedEffect(controller){controller.load()}
    Dialog(onDismissRequest=onClose,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxWidth(.96f).fillMaxHeight(.92f),shape=MaterialTheme.shapes.large) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("Conversation files",style=MaterialTheme.typography.headlineSmall)
                Row {TextButton(onClick={scope.launch {controller.load()}},enabled=!state.busy && !busy){Text("Refresh")};Spacer(Modifier.weight(1f));TextButton(onClick=onClose){Text("Close")}}
                if(state.busy || busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                (message ?: state.message)?.let {Text(it)}
                if(state.unavailable>0)Text("${state.unavailable} sources could not be scanned. Available files are shown.")
                if(state.loaded && state.items.isEmpty())Text(if(state.hasMore) "No files in this page. Load more to continue scanning." else "No attachments found in this conversation.")
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    items(state.items,key={it.id}) {file -> OutlinedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(file.name,style=MaterialTheme.typography.titleMedium)
                            Text("${file.mime} · ${file.size/1024} KiB",style=MaterialTheme.typography.bodySmall)
                            Row {
                                if(file.mime.startsWith("image/") || file.mime=="application/pdf" || file.mime.startsWith("text/") || file.mime in setOf("application/json","application/xml"))TextButton(onClick={preview=file},enabled=!busy){Text("Preview")}
                                TextButton(enabled=!busy,onClick={scope.launch {
                                    busy=true;message=null
                                    try {val downloaded=controller.download(file);pendingPath=downloaded.path
                                        save.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(file.mime).putExtra(Intent.EXTRA_TITLE,file.name))
                                    }catch(e:CancellationException){throw e}catch(_:Exception){message="Download failed. Check the connection and retry."}finally{busy=false}
                                }}){Text("Save")}
                                TextButton(enabled=!busy,onClick={scope.launch {
                                    busy=true;message=null
                                    try {val downloaded=controller.download(file)
                                        val uri=FileProvider.getUriForFile(context,context.packageName+".attachments",downloaded,file.name)
                                        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,file.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                                    }catch(e:CancellationException){throw e}catch(_:android.content.ActivityNotFoundException){message="No installed app can open this file. Use Save to keep a copy."}catch(_:Exception){message="Could not open the attachment. Try Save instead."}finally{busy=false}
                                }}){Text("Open")}
                            }
                        }
                    }}
                    if(state.hasMore)item {Button(onClick={scope.launch {controller.load(true)}},enabled=!state.busy && !busy){Text("Load more files")}}
                }
            }
        }
    }
    preview?.let {FilePreview(it,controller){preview=null}}
}
@Composable private fun FilePreview(meta:CompanionFile,controller:ConversationFilesController,onClose:()->Unit) {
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
            if(meta.mime.startsWith("text/") || meta.mime in setOf("application/json","application/xml"))text=controller.text(meta)
            else {
                val file=controller.download(meta)
                val rendered=withContext(Dispatchers.IO) {
                    if(meta.mime=="application/pdf")ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY).use {fd->PdfRenderer(fd).use {pdf->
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
                Text(meta.name,style=MaterialTheme.typography.titleMedium)
                Row {if(pages>1){TextButton(onClick={page--},enabled=page>0 && !loading){Text("Previous")};Text("${page+1} / $pages");TextButton(onClick={page++},enabled=page<pages-1 && !loading){Text("Next")}};Spacer(Modifier.weight(1f));TextButton(onClick=onClose){Text("Close preview")}}
                if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(error){Text("Preview unavailable. You can save the file or open it in another app.");TextButton(onClick={retry++}){Text("Retry preview")}}
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    bitmap?.let {Image(it,meta.name,modifier=Modifier.fillMaxWidth())}
                    text?.let {SelectionContainer {Text(it.text)};if(it.truncated)Text("Preview shortened. Save the file for its full contents.")}
                }
            }
        }
    }
}
