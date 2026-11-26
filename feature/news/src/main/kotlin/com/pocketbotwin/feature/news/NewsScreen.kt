package com.pocketbotwin.feature.news

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketbotwin.core.contracts.NewsRepository
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

@Composable fun NewsScreen(repository:NewsRepository) {
    val shelf by repository.state.collectAsStateWithLifecycle()
    val scope=rememberCoroutineScope()
    var date by rememberSaveable {mutableStateOf<String?>(null)}
    var category by rememberSaveable {mutableStateOf("Top stories")}
    var edition by remember {mutableStateOf<NewsEdition?>(null)}
    var articleKey by rememberSaveable {mutableStateOf<String?>(null)}
    var query by rememberSaveable {mutableStateOf("")}
    var bookmarks by rememberSaveable {mutableStateOf(false)}
    var hits by remember {mutableStateOf<List<NewsHit>>(emptyList())}
    var readerHit by remember {mutableStateOf<NewsHit?>(null)}
    var archive by rememberSaveable {mutableStateOf(false)}
    var overrideCheck by remember {mutableStateOf(false)}
    val listState=rememberLazyListState()
    val selectedDate=date?:shelf.latestDate
    LaunchedEffect(repository) {date=null;articleKey=null;archive=false;query="";bookmarks=false;category="Top stories";listState.scrollToItem(0)}
    NewsLifecycle(repository)
    LaunchedEffect(selectedDate,shelf.editions){edition=selectedDate?.let {repository.edition(it)}}
    LaunchedEffect(query,bookmarks,shelf.editions,shelf.marks) {delay(200);hits=if(query.isNotBlank()||bookmarks)repository.search(query,bookmarks) else emptyList()}
    LaunchedEffect(articleKey,edition) {
        readerHit=articleKey?.let {key->edition?.articles?.firstOrNull {it.storyKey==key}?.let {NewsHit(edition!!.editionDate,it)}?:repository.search("",true).firstOrNull {it.article.storyKey==key}?:hits.firstOrNull {it.article.storyKey==key}}
    }
    fun open(hit:NewsHit){readerHit=hit;articleKey=hit.article.storyKey}
    if(archive) {
        NewsArchive(shelf,repository,onBack={archive=false},onOpen={date=it;category="Top stories";query="";bookmarks=false;archive=false})
        return
    }
    if(articleKey!=null && readerHit!=null) {
        NewsReader(readerHit!!,shelf.marks[articleKey],repository,onBack={articleKey=null;readerHit=null})
        return
    }
    if(overrideCheck)AlertDialog(onDismissRequest={overrideCheck=false},title={Text("Check website for updates?")},text={Text("This checks the website even if today's edition is saved. A 15-minute minimum cooldown and server retry delays still apply.")},confirmButton={TextButton(onClick={overrideCheck=false;scope.launch {repository.checkLatest(true)}}){Text("Check website")}},dismissButton={TextButton(onClick={overrideCheck=false}){Text("Cancel")}})
    LazyColumn(Modifier.fillMaxSize().padding(horizontal=12.dp),state=listState,verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(bottom=24.dp)) {
        item(key="header") {Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        SectionHeader("NEWS",TerminalDestination.News.secondaryLabel(LocalPocketPreferences.current.navigationLabelLanguage)+" • MORNING WIRE",compact=true)
        Text(selectedDate?.let {"Edition $it"}?:"Your daily briefing",style=MaterialTheme.typography.titleMedium)
        shelf.editions.firstOrNull {it.date==selectedDate}?.let {saved->Text("Saved ${newsDisplayTime(java.time.Instant.ofEpochMilli(saved.savedAt).toString())}",style=MaterialTheme.typography.labelSmall,color=PocketTheme.colors.inkMuted)}
        if(shelf.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(shelf.message.ifBlank {"Saved on this device • daily updates after 9 AM"},style=MaterialTheme.typography.bodySmall,color=PocketTheme.colors.inkMuted)
        LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            item {FilterChip(selected=bookmarks,onClick={bookmarks=!bookmarks},label={Text("Bookmarks")})}
            item {TextButton(onClick={archive=true;scope.launch {repository.openArchive()}}){Text("Archive & storage")}}
            if(date!=null)item {TextButton(onClick={date=null;category="Top stories"}){Text("Latest edition")}}
            item {TextButton(onClick={scope.launch {repository.checkLatest()}},enabled=!shelf.busy){Text("Retry update")}}
            item {TextButton(onClick={overrideCheck=true},enabled=!shelf.busy){Text("Check website for updates")}}
        }
        OutlinedTextField(value=query,onValueChange={query=it},modifier=Modifier.fillMaxWidth(),singleLine=true,label={Text("Search downloaded news")},trailingIcon={if(query.isNotEmpty())TextButton(onClick={query=""}){Text("Clear")}})
        }}
        val current=edition
        if(query.isNotBlank() || bookmarks) {
            item {Text("${hits.size} local results${if(hits.size==200)" (first 200)" else ""} • downloaded articles only",style=MaterialTheme.typography.labelMedium)}
                if(hits.isEmpty())item {Text(if(bookmarks)"Bookmark a story to keep its full text here." else "No matching downloaded articles.")}
                items(hits,key={it.article.storyKey}) {hit->NewsStoryCard(hit.article,shelf.marks[hit.article.storyKey]){open(hit)}}
        } else if(current==null) {
            item {ClippedPanel(Modifier.fillMaxWidth()) {
                Text(if(shelf.busy)"Downloading your first edition…" else "No edition downloaded yet",style=MaterialTheme.typography.titleLarge)
                Text("Open News online once to save full articles for offline reading.")
                OutlinedButton(onClick={scope.launch {repository.checkLatest() }},enabled=!shelf.busy){Text("Retry")}
            }}
        } else {
            val categories=listOf("Top stories","All")+current.articles.map {it.category}.distinct().sorted()
            item {LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {items(categories){c->FilterChip(selected=category==c,onClick={category=c;scope.launch {listState.scrollToItem(0)}},label={Text(newsCategoryLabel(c))})}}}
            val topIds=current.sections.firstOrNull {it.id.contains("top",true)}?.articleIds.orEmpty()
            val articles=when(category){"All"->current.articles;"Top stories"->if(topIds.isEmpty())(current.articles.filter {it.id==current.leadStoryId}+current.articles.take(12)).distinctBy {it.id} else current.articles.filter {it.id==current.leadStoryId || it.id in topIds};else->current.articles.filter {it.category==category}}
            item {Text("${articles.size} stories • full text saved",style=MaterialTheme.typography.labelMedium)}
                items(articles,key={it.id}) {a->NewsStoryCard(a,shelf.marks[a.storyKey],a.id==current.leadStoryId){open(NewsHit(current.editionDate,a))}}
        }
    }
}

@Composable internal fun NewsStoryCard(article:NewsArticle,mark:NewsMark?,lead:Boolean=false,onClick:()->Unit) {
    ClippedPanel(Modifier.fillMaxWidth(),borderColor=if(lead)PocketTheme.colors.accent else PocketTheme.colors.outline,onClick=onClick) {
        Text(newsCategoryLabel(article.category).uppercase()+if(lead)" / LEAD STORY" else "",style=MaterialTheme.typography.labelMedium,color=PocketTheme.colors.accentStrong)
        Text(article.headline,style=if(lead)MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge)
        val preview=article.deck.ifBlank {article.summary}
        if(preview.isNotBlank())Text(preview,maxLines=3,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodyMedium,color=PocketTheme.colors.inkMuted)
        Text(listOfNotNull(article.source.name.takeIf {it.isNotBlank()},"${article.readingTimeMin.coerceAtLeast(1)} min",if(mark?.read==true)"Read" else null,if(mark?.bookmarked==true)"Saved" else null).joinToString(" • "),style=MaterialTheme.typography.labelSmall)
    }
}
