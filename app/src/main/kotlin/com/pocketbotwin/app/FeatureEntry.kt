package com.pocketbotwin.app
import androidx.compose.runtime.*
import com.pocketbotwin.core.designsystem.InlineError
/** Expected initialization failures remain at the selected feature boundary; native/OOM faults are not masked. */
@Composable fun <T> FeatureEntry(name:String,create:()->T,content:@Composable (T)->Unit) {
 var retry by remember(name) { mutableStateOf(0) }
 val result=remember(name,retry) { try { Result.success(create()) } catch(e:Exception){Result.failure(e)} }
 result.getOrNull()?.let { content(it) } ?: InlineError("$name is unavailable. Its existing files were preserved; other destinations remain available.",onRetry={retry++})
}
