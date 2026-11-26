package com.pocketbotwin.feature.workout

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

internal class WorkoutImages(private val context:Context) {
    private val cache=object:LruCache<String,Bitmap>(16*1024*1024) {override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount}
    private val archive:ZipFile by lazy {
        val file=File(context.cacheDir,"workout-media-86b0874f.zip")
        if(!file.exists() || file.length()!=616L) {
            val temp=File(context.cacheDir,"workout-media.tmp")
            context.assets.open("workout/media.zip").use {source->temp.outputStream().use {source.copyTo(it)}}
            check(temp.renameTo(file))
        }
        ZipFile(file)
    }
    @Synchronized fun bitmap(path:String,large:Boolean):Bitmap? {
        val key="$path:$large";cache.get(key)?.let {return it}
        val options=BitmapFactory.Options().apply {inSampleSize=if(large)1 else 2}
        val bitmap=if(path.startsWith("custom:")) {
            val name=path.removePrefix("custom:");require(!name.contains('/') && !name.contains('\\'))
            BitmapFactory.decodeFile(File(context.noBackupFilesDir,"workout-images/$name").absolutePath,options)
        } else archive.getEntry(path)?.let {entry->archive.getInputStream(entry).use {BitmapFactory.decodeStream(it,null,options)}}
        bitmap?.let {cache.put(key,it)};return bitmap
    }
    companion object {
        @Volatile private var instance:WorkoutImages?=null
        fun get(context:Context)=instance ?: synchronized(this) {instance ?: WorkoutImages(context.applicationContext).also {instance=it}}
    }
}

@Composable internal fun ExerciseImage(path:String?,label:String,modifier:Modifier=Modifier,large:Boolean=false,zoom:Boolean=false) {
    val context=LocalContext.current
    val bitmap by produceState<Bitmap?>(null,path,large) {
        value=withContext(Dispatchers.IO) {runCatching {path?.let {WorkoutImages.get(context).bitmap(it,large)}}.getOrNull()}
    }
    var scale by remember(path) {mutableFloatStateOf(1f)}
    var x by remember(path) {mutableFloatStateOf(0f)};var y by remember(path) {mutableFloatStateOf(0f)}
    Box(modifier.clipToBounds().background(Color.White),contentAlignment=androidx.compose.ui.Alignment.Center) {
        bitmap?.let {Image(it.asImageBitmap(),label,Modifier.fillMaxSize().then(if(zoom)Modifier.pointerInput(path){detectTransformGestures {_,pan,z,_->scale=(scale*z).coerceIn(1f,5f);x+=pan.x;y+=pan.y}} else Modifier).graphicsLayer {scaleX=scale;scaleY=scale;translationX=x;translationY=y},contentScale=ContentScale.Fit)}
            ?: Text(if(path==null)"Instruction image unavailable" else "Loading image…",color=Color.DarkGray,modifier=Modifier.padding(12.dp))
    }
}
