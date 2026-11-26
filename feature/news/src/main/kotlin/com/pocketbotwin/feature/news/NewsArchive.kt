package com.pocketbotwin.feature.news

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.contracts.NewsRepository
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.launch

@Composable internal fun NewsArchive(shelf:NewsShelf,repository:NewsRepository,onBack:()->Unit,onOpen:(String)->Unit) {
    val scope=rememberCoroutineScope();var removing by remember {mutableStateOf<String?>(null)};var error by remember {mutableStateOf("")}
    var pending by remember {mutableStateOf<String?>(null)}
    LaunchedEffect(shelf.editions,pending){pending?.takeIf {d->shelf.editions.any {it.date==d}}?.let {pending=null;onOpen(it)}}
    BackHandler(onBack=onBack)
    val entries=(shelf.archive+shelf.editions.filter {e->shelf.archive.none {it.editionDate==e.date}}.map {NewsArchiveEntry(it.id,it.date,storyCount=it.count)}).sortedByDescending {it.editionDate}
    LazyColumn(Modifier.fillMaxSize().padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(bottom=24.dp)) {
        item {Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        TextButton(onClick=onBack){Text("Back to news")}
        SectionHeader("ARCHIVE",compact=true)
        Text("%.1f MiB saved • %d editions".format(shelf.bytes/1048576.0,shelf.editions.size),style=MaterialTheme.typography.titleMedium)
        Text("Keeps the latest edition plus 14 downloaded editions, within 100 MiB. Pinned, displayed and latest editions are protected. Bookmarked articles survive removal.",style=MaterialTheme.typography.bodySmall,color=PocketTheme.colors.inkMuted)
        if(shelf.bytes>100L*1024*1024)Text("Protected content exceeds the normal budget. Remove pins or bookmarks to reclaim space.",color=MaterialTheme.colorScheme.error)
        TextButton(onClick={scope.launch {runCatching {repository.trim()}.onFailure {error="Could not clean cache; saved content is unchanged"}}}){Text("Clean unprotected older editions")}
        if(shelf.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        Text(shelf.message,style=MaterialTheme.typography.bodySmall)
        }}
            if(entries.isEmpty())item {Text("No archive index saved. Reopen Archive when online to check availability.")}
            items(entries,key={it.editionDate}) {entry->
                val cached=shelf.editions.firstOrNull {it.date==entry.editionDate}
                ClippedPanel(Modifier.fillMaxWidth()) {
                    Text(entry.editionDate,style=MaterialTheme.typography.titleLarge)
                    if(entry.leadHeadline.isNotBlank())Text(entry.leadHeadline,style=MaterialTheme.typography.bodyMedium)
                    Text(if(cached!=null)"${cached.count} stories • downloaded${if(cached.pinned)" • pinned" else ""}" else "${entry.storyCount} stories • not downloaded",style=MaterialTheme.typography.labelMedium)
                    LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        item {Button(enabled=!shelf.busy || cached!=null,onClick={if(cached!=null)onOpen(entry.editionDate) else {pending=entry.editionDate;scope.launch {repository.download(entry.editionDate);if(repository.state.value.editions.none {it.date==entry.editionDate})pending=null}}}){Text(if(cached!=null)"Read offline" else "Download")}}
                        if(cached!=null) {
                            item {TextButton(onClick={scope.launch {repository.pin(cached.date,!cached.pinned)}}){Text(if(cached.pinned)"Unpin" else "Pin")}}
                            if(cached.date!=shelf.latestDate)item {TextButton(onClick={removing=cached.date}){Text("Remove download")}}
                        }
                    }
                }
            }
    }
    removing?.let {date->AlertDialog(onDismissRequest={removing=null},title={Text("Remove $date download?")},text={Text("Bookmarked full articles and read state stay saved. This edition will only download again if you explicitly choose Download.")},confirmButton={TextButton(onClick={removing=null;scope.launch {runCatching {repository.remove(date)}.onFailure {error="Could not remove edition"}}}){Text("Remove")}},dismissButton={TextButton(onClick={removing=null}){Text("Cancel")}})}
}
