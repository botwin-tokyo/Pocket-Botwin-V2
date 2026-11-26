package com.pocketbotwin.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.NavigationLabelLanguage
import kotlinx.coroutines.*
import java.io.File
import android.util.AtomicFile

/** Local image workspace only. No OCR, translation, or network request is performed here. */
internal class TranslationImageStore(private val context:Context) {
    private val directory=File(context.noBackupFilesDir,"translation").also {it.mkdirs()}
    val original=File(directory,"source.jpg")
    val cropped=File(directory,"crop.jpg")
    val current get()=if(cropped.isFile)cropped else original
    suspend fun import(uri:Uri):Bitmap=withContext(Dispatchers.IO) {
        val image=ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver,uri)) {decoder,info,_ ->
            require(info.size.width.toLong()*info.size.height<=80_000_000) {"Image is too large. Choose a smaller photo."}
            decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
            val scale=(2048.0/maxOf(info.size.width,info.size.height)).coerceAtMost(1.0)
            decoder.setTargetSize(maxOf(1,(info.size.width*scale).toInt()),maxOf(1,(info.size.height*scale).toInt()))
        }
        ensureActive()
        write(original,image);cropped.delete();image
    }
    suspend fun load():Bitmap?=withContext(Dispatchers.IO) {
        if(!current.isFile)null else ImageDecoder.decodeBitmap(ImageDecoder.createSource(current)) {decoder,_,_->decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE}
    }
    suspend fun crop(image:Bitmap,horizontal:ClosedFloatingPointRange<Float>,vertical:ClosedFloatingPointRange<Float>):Bitmap=withContext(Dispatchers.IO) {
        val left=(horizontal.start*image.width).toInt().coerceIn(0,image.width-1)
        val top=(vertical.start*image.height).toInt().coerceIn(0,image.height-1)
        val width=((horizontal.endInclusive-horizontal.start)*image.width).toInt().coerceIn(1,image.width-left)
        val height=((vertical.endInclusive-vertical.start)*image.height).toInt().coerceIn(1,image.height-top)
        Bitmap.createBitmap(image,left,top,width,height).also {write(cropped,it)}
    }
    suspend fun resetCrop():Bitmap? {withContext(Dispatchers.IO){cropped.delete()};return load()}
    suspend fun clear()=withContext(Dispatchers.IO){original.delete();cropped.delete();Unit}
    private fun write(file:File,image:Bitmap) {
        val atomic=AtomicFile(file);val stream=atomic.startWrite()
        try {check(image.compress(Bitmap.CompressFormat.JPEG,95,stream));atomic.finishWrite(stream)}
        catch(t:Throwable){atomic.failWrite(stream);throw t}
    }
}

@Composable
fun TranslationRoute(controller:TranslationController) {
    val model by controller.state.collectAsState()
    var settingsOpen by remember {mutableStateOf(false)}
    val clipboard=androidx.compose.ui.platform.LocalClipboardManager.current
    val context=LocalContext.current
    val store=remember(context){TranslationImageStore(context.applicationContext)}
    val scope=rememberCoroutineScope()
    var image by remember {mutableStateOf<Bitmap?>(null)}
    var imageBusy by remember {mutableStateOf(true)}
    val busy=imageBusy || model.busy
    var error by remember {mutableStateOf<String?>(null)}
    var from by rememberSaveable {mutableStateOf("Chinese")}
    var to by rememberSaveable {mutableStateOf("English")}
    var extractedOpen by rememberSaveable {mutableStateOf(false)}
    var enlarged by remember {mutableStateOf(false)}
    var cropping by remember {mutableStateOf(false)}
    val chinese=LocalPocketPreferences.current.navigationLabelLanguage==NavigationLabelLanguage.CHINESE_SIMPLIFIED
    fun work(block:suspend ()->Unit) {
        imageBusy=true;error=null
        scope.launch {try {block()}catch(c:CancellationException){throw c}catch(e:Exception){error=e.message ?: "Image could not be opened. Try another photo."}finally{imageBusy=false}}
    }
    LaunchedEffect(store) {try {image=store.load()}catch(c:CancellationException){throw c}catch(_:Exception){error="Saved image unavailable. Choose another photo."}finally{imageBusy=false}}
    val cameraFile=remember(context){File(context.cacheDir,"translation-camera/pending.jpg")}
    val camera=rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) {success->
        if(success)work {try {image=store.import(Uri.fromFile(cameraFile));controller.invalidate()}finally{cameraFile.delete()}}
        else cameraFile.delete()
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->if(uri!=null)work {image=store.import(uri);controller.invalidate()}}
    fun takePhoto() {try {
        cameraFile.parentFile?.mkdirs()
        camera.launch(FileProvider.getUriForFile(context,"${context.packageName}.attachments",cameraFile))
    }catch(_:Exception){error="Camera unavailable. Use Choose image instead."}}
    fun chooseImage() {try {picker.launch(arrayOf("image/*"))}catch(_:Exception){error="Image picker unavailable. Try taking a photo."}}
    val colors=PocketTheme.colors
    Column(Modifier.fillMaxSize().testTag("translation-page").verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
        SectionHeader("TRANSLATE",if(chinese)"\u7ffb\u8bd1  /  PHOTO TO TEXT" else "\u7ffb\u8a33\u3059\u308b  /  PHOTO TO TEXT",compact=true)
        TextButton(onClick={settingsOpen=true},enabled=!busy){Text(if(model.ready)"Models connected \u00b7 Settings" else "Connect local models")}
        HazardDivider()
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            LanguageSelect("FROM",from,Modifier.weight(1f),enabled=!busy){from=it}
            TextButton(enabled=!busy && from!="Auto detect",onClick={val old=from;from=to;to=old},contentPadding=PaddingValues(0.dp),modifier=Modifier.width(48.dp).padding(top=20.dp).semantics {contentDescription="Swap source and target languages"}) {Text("\u21c4")}
            LanguageSelect("TO",to,Modifier.weight(1f),allowAuto=false,enabled=!busy){to=it}
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Button(onClick=::takePhoto,enabled=!busy,shape=PocketShapes.button,modifier=Modifier.weight(1f).heightIn(min=56.dp),contentPadding=PaddingValues(8.dp)) {TranslationActionIcon(true);Spacer(Modifier.width(6.dp));Text("Take photo")}
            OutlinedButton(onClick=::chooseImage,enabled=!busy,shape=PocketShapes.button,modifier=Modifier.weight(1f).heightIn(min=56.dp),contentPadding=PaddingValues(8.dp)) {TranslationActionIcon(false);Spacer(Modifier.width(6.dp));Text("Choose image")}
        }
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        model.error?.let {Text(it,color=MaterialTheme.colorScheme.error)}
        if(model.busy)TextButton(onClick=controller::cancel){Text("Cancel request")}
        error?.let {Text(it,color=MaterialTheme.colorScheme.error)}
        ClippedPanel(Modifier.fillMaxWidth(),contentPadding=PaddingValues(12.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("SOURCE IMAGE",style=PocketTypography.label,modifier=Modifier.weight(1f))
                TextButton(enabled=!busy,onClick=::takePhoto){Text("Retake")}
            }
            Box(Modifier.fillMaxWidth().heightIn(min=220.dp,max=340.dp).background(colors.canvas),contentAlignment=Alignment.Center) {
                image?.let {Image(it.asImageBitmap(),"Selected source image",Modifier.fillMaxWidth().height(280.dp),contentScale=ContentScale.Fit)}
                    ?: Column(Modifier.padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)) {
                        Text("Aa  /  \u6587",style=MaterialTheme.typography.displaySmall,color=colors.accentStrong)
                        Text("A sign, menu, note, or document",style=MaterialTheme.typography.titleMedium)
                        Text("Take a photo or choose an image to begin.",style=MaterialTheme.typography.bodySmall)
                    }
            }
            if(image!=null) {
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    TextButton(enabled=!busy,onClick={enlarged=true}){Text("Expand")}
                    TextButton(enabled=!busy,onClick={cropping=true}){Text("Crop")}
                    TextButton(enabled=!busy,onClick={work {image=store.resetCrop();controller.invalidate()}}){Text("Original")}
                    TextButton(enabled=!busy,onClick={work {store.clear();image=null;controller.invalidate()}}){Text("Clear")}
                }
                Text("Image ready on this device",style=MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(onClick={controller.translate(store.current,from,to)},enabled=!busy && image!=null && model.ready,shape=PocketShapes.button,modifier=Modifier.fillMaxWidth().heightIn(min=52.dp)) {Text("Translate image  \u2192")}
            Text(model.status.ifBlank {if(model.ready)"Ready \u00b7 OCR \u00b7 translation" else "Add the model keys to begin."},style=MaterialTheme.typography.bodySmall)
        }
        // The reference's paper result panel stays readable in every app palette.
        ClippedPanel(Modifier.fillMaxWidth(),containerColor=Color(0xFFF1EEDC),contentColor=Color(0xFF192723),borderColor=colors.accentStrong) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("${to.uppercase()} TRANSLATION",style=MaterialTheme.typography.labelLarge,modifier=Modifier.weight(1f))
                TextButton(onClick={clipboard.setText(androidx.compose.ui.text.AnnotatedString(model.result.translated))},enabled=model.result.translated.isNotBlank() && model.result.source==from && model.result.target==to){Text("Copy")}
            }
            HorizontalDivider(color=Color(0xFF9AAB9B))
            Text(if(model.result.source==from && model.result.target==to)model.result.translated.ifBlank {"Your translation,\nright here."} else "Translate into ${to.lowercase()} to see the result.",style=MaterialTheme.typography.headlineMedium,modifier=Modifier.padding(vertical=20.dp))
            Text("Photo \u00b7 OCR \u00b7 translation",style=MaterialTheme.typography.bodySmall)
            HorizontalDivider(Modifier.padding(top=16.dp),color=Color(0xFF9AAB9B))
            Text(if(model.result.translated.isNotBlank() && model.result.source==from && model.result.target==to)"Translation complete" else "Waiting for translation",style=MaterialTheme.typography.labelLarge,modifier=Modifier.padding(vertical=8.dp))
        }
        ClippedPanel(Modifier.fillMaxWidth(),onClick={extractedOpen=!extractedOpen}) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("View extracted text",modifier=Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                Text(if(extractedOpen)"\u2303" else "\u2304")
            }
            if(extractedOpen)Text(model.result.extracted.ifBlank {"No text extracted yet."},style=MaterialTheme.typography.bodySmall)
        }
        HazardDivider()
        Text("PHOTO  \u2192  TEXT  \u2192  TRANSLATION",style=MaterialTheme.typography.labelSmall,color=colors.inkMuted)
    }
    if(settingsOpen)TranslationConnectionDialog(controller,model,onDismiss={settingsOpen=false})
    if(enlarged && image!=null)Dialog(onDismissRequest={enlarged=false},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize(),color=colors.canvas) {Column(Modifier.fillMaxSize().padding(16.dp)) {
            TextButton(onClick={enlarged=false}){Text("Close preview")}
            Image(image!!.asImageBitmap(),"Expanded source image",Modifier.fillMaxWidth().weight(1f),contentScale=ContentScale.Fit)
        }}
    }
    if(cropping && image!=null)TranslationCropDialog(image!!,onDismiss={cropping=false},onApply={h,v->
        val source=image!!;cropping=false;work {image=store.crop(source,h,v);controller.invalidate()}
    })
}

@Composable private fun LanguageSelect(label:String,value:String,modifier:Modifier,allowAuto:Boolean=true,enabled:Boolean=true,onSelect:(String)->Unit) {
    var expanded by remember {mutableStateOf(false)}
    Column(modifier) {
        Text(label,style=MaterialTheme.typography.labelSmall)
        Box {
            OutlinedButton(onClick={expanded=true},enabled=enabled,shape=PocketShapes.button,modifier=Modifier.fillMaxWidth().heightIn(min=54.dp),contentPadding=PaddingValues(horizontal=8.dp)) {Text("$value \u2304")}
            DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}) {
                (listOfNotNull(if(allowAuto)"Auto detect" else null)+listOf("Chinese","English","Japanese","Korean","Spanish","French","German")).forEach {language->
                    DropdownMenuItem(text={Text(language)},onClick={expanded=false;onSelect(language)})
                }
            }
        }
    }
}

@Composable private fun TranslationCropDialog(image:Bitmap,onDismiss:()->Unit,onApply:(ClosedFloatingPointRange<Float>,ClosedFloatingPointRange<Float>)->Unit) {
    var horizontal by remember {mutableStateOf(0f..1f)}
    var vertical by remember {mutableStateOf(0f..1f)}
    AlertDialog(onDismissRequest=onDismiss,title={Text("Crop source image")},text={Column(Modifier.verticalScroll(rememberScrollState())) {
        Box(Modifier.fillMaxWidth().aspectRatio(image.width.toFloat()/image.height).heightIn(max=250.dp)) {
            Image(image.asImageBitmap(),"Crop source",Modifier.fillMaxSize(),contentScale=ContentScale.FillBounds)
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                val left=size.width*horizontal.start;val right=size.width*horizontal.endInclusive
                val top=size.height*vertical.start;val bottom=size.height*vertical.endInclusive
                drawRect(Color.Black.copy(alpha=.55f),size=androidx.compose.ui.geometry.Size(size.width,top))
                drawRect(Color.Black.copy(alpha=.55f),topLeft=androidx.compose.ui.geometry.Offset(0f,bottom),size=androidx.compose.ui.geometry.Size(size.width,size.height-bottom))
                drawRect(Color.Black.copy(alpha=.55f),topLeft=androidx.compose.ui.geometry.Offset(0f,top),size=androidx.compose.ui.geometry.Size(left,bottom-top))
                drawRect(Color.Black.copy(alpha=.55f),topLeft=androidx.compose.ui.geometry.Offset(right,top),size=androidx.compose.ui.geometry.Size(size.width-right,bottom-top))
                drawRect(Color.White,topLeft=androidx.compose.ui.geometry.Offset(left,top),size=androidx.compose.ui.geometry.Size(right-left,bottom-top),style=androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
            }
        }
        Text("Left / right edges")
        RangeSlider(value=horizontal,onValueChange={if(it.endInclusive-it.start>=.1f)horizontal=it})
        Text("Top / bottom edges")
        RangeSlider(value=vertical,onValueChange={if(it.endInclusive-it.start>=.1f)vertical=it})
    }},confirmButton={TextButton(onClick={onApply(horizontal,vertical)}){Text("Apply crop")}},dismissButton={TextButton(onClick=onDismiss){Text("Cancel")}})
}

@Composable private fun TranslationActionIcon(camera:Boolean) {
    val color=LocalContentColor.current
    androidx.compose.foundation.Canvas(Modifier.size(20.dp)) {
        val stroke=androidx.compose.ui.graphics.drawscope.Stroke(1.6.dp.toPx())
        drawRect(color,topLeft=androidx.compose.ui.geometry.Offset(size.width*.1f,size.height*.25f),size=androidx.compose.ui.geometry.Size(size.width*.8f,size.height*.65f),style=stroke)
        if(camera) {
            drawCircle(color,radius=size.width*.2f,center=androidx.compose.ui.geometry.Offset(size.width*.5f,size.height*.57f),style=stroke)
            drawRect(color,topLeft=androidx.compose.ui.geometry.Offset(size.width*.35f,size.height*.12f),size=androidx.compose.ui.geometry.Size(size.width*.3f,size.height*.13f))
        } else {
            drawCircle(color,radius=size.width*.06f,center=androidx.compose.ui.geometry.Offset(size.width*.7f,size.height*.42f))
            drawLine(color,androidx.compose.ui.geometry.Offset(size.width*.15f,size.height*.8f),androidx.compose.ui.geometry.Offset(size.width*.4f,size.height*.5f),strokeWidth=1.6.dp.toPx())
            drawLine(color,androidx.compose.ui.geometry.Offset(size.width*.4f,size.height*.5f),androidx.compose.ui.geometry.Offset(size.width*.8f,size.height*.85f),strokeWidth=1.6.dp.toPx())
        }
    }
}

@Composable internal fun TranslationConnectionDialog(controller:TranslationController,state:TranslationState,onDismiss:()->Unit) {
    var ocr by remember {mutableStateOf("")}
    var translation by remember {mutableStateOf("")}
    AlertDialog(onDismissRequest=onDismiss,title={Text("Local translation models")},text={Column(verticalArrangement=Arrangement.spacedBy(12.dp),modifier=Modifier.verticalScroll(rememberScrollState())) {
        Text("Set your OCR and translation URLs in Settings → Service addresses.")
        Text("Keys are stored securely on this device. Leave a field blank to keep its saved key.")
        OutlinedTextField(value=ocr,onValueChange={ocr=it},label={Text("OCR API key")},singleLine=true,visualTransformation=androidx.compose.ui.text.input.PasswordVisualTransformation())
        OutlinedTextField(value=translation,onValueChange={translation=it},label={Text("Translation API key")},singleLine=true,visualTransformation=androidx.compose.ui.text.input.PasswordVisualTransformation())
        TextButton(onClick=controller::checkHealth,enabled=!state.busy){Text("Check model availability")}
        state.error?.let {Text(it,color=MaterialTheme.colorScheme.error)}
        Text(state.status)
    }},confirmButton={TextButton(enabled=!state.busy,onClick={controller.configure(ocr.trim(),translation.trim());ocr="";translation=""}){Text("Save keys")}},dismissButton={TextButton(onClick=onDismiss){Text("Close")}})
}
