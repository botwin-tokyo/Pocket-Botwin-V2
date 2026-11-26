package com.pocketbotwin.feature.news

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketbotwin.core.contracts.NewsRepository
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@OptIn(FlowPreview::class)
@Composable internal fun NewsReader(hit:NewsHit,mark:NewsMark?,repository:NewsRepository,onBack:()->Unit) {
    val a=hit.article;val context=LocalContext.current;val scope=rememberCoroutineScope()
    val prefs=remember {context.getSharedPreferences("news_reader",0)}
    var size by rememberSaveable {mutableFloatStateOf(prefs.getFloat("size",18f).coerceIn(16f,28f))}
    val paragraphs=remember(a.content){a.content.split(Regex("\\n\\s*\\n")).filter {it.isNotBlank()}}
    val list=rememberLazyListState((mark?.paragraph?:0).coerceIn(0,paragraphs.size+2),mark?.offset?:0)
    var notice by remember {mutableStateOf("")}
    BackHandler(onBack=onBack)
    LaunchedEffect(a.storyKey){repository.mark(a,hit.date,read=true)}
    LaunchedEffect(list,a.storyKey) {
        snapshotFlow {list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset}.distinctUntilChanged().debounce(350).collect {(p,o)->repository.mark(a,hit.date,paragraph=p,offset=o)}
    }
    Column(Modifier.fillMaxSize().padding(horizontal=12.dp)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton(onClick=onBack){Text("Back to news")}
            TextButton(onClick={scope.launch {repository.mark(a,hit.date,bookmarked=mark?.bookmarked!=true)}}){Text(if(mark?.bookmarked==true)"Bookmarked" else "Bookmark")}
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton(onClick={size=(size-2).coerceAtLeast(16f);prefs.edit().putFloat("size",size).apply()},enabled=size>16){Text("Smaller text")}
            TextButton(onClick={size=(size+2).coerceAtMost(28f);prefs.edit().putFloat("size",size).apply()},enabled=size<28){Text("Larger text")}
        }
        LazyColumn(state=list,verticalArrangement=Arrangement.spacedBy(16.dp),contentPadding=PaddingValues(bottom=32.dp)) {
            item {
                Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text("MORNING WIRE / ${newsCategoryLabel(a.category).uppercase()}",style=MaterialTheme.typography.labelMedium,color=PocketTheme.colors.accentStrong)
                    Text(a.headline,style=MaterialTheme.typography.headlineMedium,modifier=Modifier.semantics {heading()})
                    Text("${a.source.name} • ${a.readingTimeMin.coerceAtLeast(1)} min • Edition ${hit.date}",style=MaterialTheme.typography.bodySmall,color=PocketTheme.colors.inkMuted)
                    if(a.publishedAt.isNotBlank())Text("Published ${newsDisplayTime(a.publishedAt)}",style=MaterialTheme.typography.bodySmall)
                    if(a.deck.isNotBlank())Text(a.deck,style=MaterialTheme.typography.titleMedium)
                }
            }
            if(a.keyPoints.isNotEmpty())item {ClippedPanel {Text("KEY POINTS",style=MaterialTheme.typography.labelLarge);a.keyPoints.forEach {Text("• $it",fontSize=size.sp,lineHeight=(size*1.5f).sp)}}}
            items(paragraphs){p->SelectionContainer {Text(p,fontSize=size.sp,lineHeight=(size*1.6f).sp)}}
            item {
                ClippedPanel(Modifier.fillMaxWidth()) {
                    Text("ABOUT THIS STORY",style=MaterialTheme.typography.labelLarge)
                    Text("Source: ${a.source.name.ifBlank {"Not supplied"}}")
                    a.aiDisclosure?.let {d->Text(if(d.summaryIsAiGenerated==true)"AI-generated summary${d.model?.let {" • $it"}.orEmpty()}" else "AI disclosure: summary not marked AI-generated")}
                    if(a.aiDisclosure==null)Text("AI disclosure not supplied by publisher")
                    if(safeNewsUrl(a.originalUrl))OutlinedButton(onClick={notice=runCatching {context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(a.originalUrl)));""}.getOrDefault("No browser available")}){Text("Open original source ↗")}
                    Text("Full text stored on this device. Opening the source uses your browser and may need internet.",style=MaterialTheme.typography.bodySmall)
                    if(notice.isNotBlank())Text(notice)
                }
            }
        }
    }
}

internal fun newsDisplayTime(value:String)=runCatching {java.time.Instant.parse(value).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("MMM d, h:mm a"))}.getOrDefault(value)
