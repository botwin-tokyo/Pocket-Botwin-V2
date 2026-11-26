package com.pocketbotwin.feature.news

import androidx.room.withTransaction
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.ZoneId

class RoomNewsRepository(private val db:NewsDatabase,private val remote:NewsRemote,
    private val online:()->Boolean={true},private val now:()->Long=System::currentTimeMillis,
    private val zone:()->ZoneId=ZoneId::systemDefault):NewsRepository {
    private val dao=db.news();private val json=Json {ignoreUnknownKeys=true;encodeDefaults=true}
    private val network=Mutex();private val mutable=MutableStateFlow(NewsShelf())
    override val state:StateFlow<NewsShelf> = mutable.asStateFlow()
    private var activeDate:String?=null
    private suspend fun fetchState()=dao.setting("fetch")?.let {json.decodeFromString<NewsFetchState>(it)}?:NewsFetchState()
    private suspend fun saveFetch(value:NewsFetchState)=dao.put(NewsSetting("fetch",json.encodeToString(value)))
    override suspend fun load() {
        val rows=dao.editions();val f=fetchState()
        mutable.update {it.copy(editions=rows.map {r->NewsEditionInfo(r.date,json.decodeFromString<NewsEdition>(r.metadata).editionId,r.count,r.savedAt,r.bytes,r.pinned)},
            latestDate=dao.setting("latest"),archive=dao.setting("archive")?.let {v->json.decodeFromString<List<NewsArchiveEntry>>(v)}?:emptyList(),
            marks=dao.marks().associate {r->r.key to json.decodeFromString<NewsMark>(r.payload)},requests=f.requests,nextCheckAt=f.nextAt,
            bytes=rows.sumOf {r->r.bytes}+dao.savedBytes() )}
    }
    override suspend fun edition(date:String):NewsEdition? {
        activeDate=date
        val row=dao.edition(date)?:return null
        return json.decodeFromString<NewsEdition>(row.metadata).copy(articles=dao.articles(date).map {json.decodeFromString<NewsArticle>(it.payload)}.sortedBy {it.displayPosition})
    }
    private fun searchText(a:NewsArticle)="${a.headline}\n${a.summary}\n${a.content}\n${a.category}".lowercase()
    private suspend fun saveEdition(e:NewsEdition) {
        val rows=e.articles.map {a->val body=json.encodeToString(a);require(body.toByteArray().size<900_000){"An article exceeds the safe local storage limit"};ArticleRow(e.editionDate,a.id,a.storyKey,body,searchText(a))}
        val bytes=rows.sumOf {it.payload.toByteArray().size.toLong()+it.searchText.toByteArray().size}
        require(bytes<100L*1024*1024){"Edition exceeds cache budget"}
        val old=dao.edition(e.editionDate)
        val metadata=json.encodeToString(e.copy(articles=emptyList(),savedAt=now()))
        require(metadata.toByteArray().size<900_000){"Edition metadata exceeds safe storage limit"}
        dao.deleteArticles(e.editionDate);dao.putArticles(rows)
        dao.put(EditionRow(e.editionDate,metadata,rows.size,now(),bytes,old?.pinned?:false))
    }
    private suspend fun networkAction(block:suspend ()->Unit) {
        if(!network.tryLock())return
        try {
            load()
            if(!online()){mutable.update {it.copy(message="Offline — downloaded news is available")};return}
            mutable.update {it.copy(busy=true)}
            block()
        } catch(e:CancellationException){throw e}
        catch(e:Exception){mutable.update {it.copy(message="Could not update news. Saved articles are safe. ${if(e is NewsRemoteFailure)"HTTP ${e.status}" else "Try again later."}")}}
        finally {mutable.update {it.copy(busy=false)};network.unlock()}
    }
    override suspend fun checkLatest(explicit:Boolean)=networkAction {
        val reserved=db.withTransaction {
            val s=NewsFetchPolicy.reserve(fetchState(),now(),zone(),dao.setting("latest")!=null,explicit)
            if(s!=null)saveFetch(s);s
        }
        if(reserved==null){
            val s=fetchState();val today=java.time.Instant.ofEpochMilli(now()).atZone(zone()).toLocalDate().toString()
            mutable.update {it.copy(message=when {s.completedDay==today && !explicit->"Today's edition is saved • reading offline";s.nextAt>now()->"Saved news available • next check no earlier than ${newsDisplayTime(java.time.Instant.ofEpochMilli(s.nextAt).toString())}";s.day==today && s.attempts>=3->"Automatic check budget reached • saved news is available";else->"Reading saved news • daily updates after 9 AM"})};return@networkAction
        }
        load()
        var committed=false
        try {
            val result=remote.latest(reserved.etag,reserved.modified)
            val date=db.withTransaction {
                val body=result.value
                val date=if(result.notModified)reserved.bodyDate?.takeIf {dao.edition(it)!=null}?:error("No cached body for validation") else body?.editionDate?:error("Missing edition")
                if(body!=null) {saveEdition(body);dao.put(NewsSetting("latest",date))}
                saveFetch(NewsFetchPolicy.complete(reserved,now(),zone(),date).copy(etag=if(result.notModified)result.etag?:reserved.etag else result.etag,modified=if(result.notModified)result.lastModified?:reserved.modified else result.lastModified))
                date
            }
            committed=true;trim();load()
            val today=java.time.Instant.ofEpochMilli(now()).atZone(zone()).toLocalDate().toString()
            mutable.update {it.copy(message=if(date==today)"Edition saved for offline reading" else "Latest published edition: $date • today's edition is not available yet")}
        }catch(e:Exception){
            if(!committed)withContext(NonCancellable){db.withTransaction {saveFetch(reserved.copy(leaseUntil=0,nextAt=maxOf(reserved.nextAt,(e as? NewsRemoteFailure)?.retryAt?:0)))};load()}
            throw e
        }
    }
    override suspend fun openArchive()=networkAction {
        val day=java.time.Instant.ofEpochMilli(now()).atZone(zone()).toLocalDate().toString()
        val last=dao.setting("archiveAttempt")?.toLongOrNull()?:0
        if(dao.setting("archiveDay")==day || now()<last+60*60_000 || now()<(dao.setting("archiveRetry")?.toLongOrNull()?:0))return@networkAction
        dao.put(NewsSetting("archiveAttempt",now().toString()))
        val entries=try{remote.archive()}catch(e:NewsRemoteFailure){dao.put(NewsSetting("archiveRetry",e.retryAt.toString()));throw e}
        db.withTransaction {dao.put(NewsSetting("archive",json.encodeToString(entries)));dao.put(NewsSetting("archiveDay",day))}
        load()
    }
    override suspend fun download(date:String)=networkAction {
        java.time.LocalDate.parse(date)
        if(dao.edition(date)!=null)return@networkAction
        val key="download:$date";val last=dao.setting(key)?.toLongOrNull()?:0
        if(now()<last+15*60_000 || now()<(dao.setting("retry:$date")?.toLongOrNull()?:0)){mutable.update {it.copy(message="Please wait before retrying this archive download")};return@networkAction}
        dao.put(NewsSetting(key,now().toString()))
        val e=try{remote.edition(date)}catch(e:NewsRemoteFailure){dao.put(NewsSetting("retry:$date",e.retryAt.toString()));throw e}
        db.withTransaction {saveEdition(e)};activeDate=date;trim();load()
    }
    override suspend fun mark(article:NewsArticle,date:String,read:Boolean?,bookmarked:Boolean?,paragraph:Int?,offset:Int?) {
        db.withTransaction {
            val key=article.storyKey
            val old=dao.marks().firstOrNull {it.key==key}?.let {json.decodeFromString<NewsMark>(it.payload)}?:NewsMark(key)
            val next=old.copy(read=read?:old.read,bookmarked=bookmarked?:old.bookmarked,paragraph=paragraph?.coerceAtLeast(0)?:old.paragraph,offset=offset?.coerceAtLeast(0)?:old.offset)
            dao.put(MarkRow(key,json.encodeToString(next)))
            if(next.bookmarked)dao.put(SavedRow(key,date,json.encodeToString(article),searchText(article))) else dao.deleteSaved(key)
        };load()
    }
    override suspend fun search(query:String,bookmarksOnly:Boolean):List<NewsHit> {
        val pattern="%"+query.trim().lowercase().take(200).replace("!","!!").replace("%","!%").replace("_","!_")+"%"
        val saved=dao.searchSaved(pattern).map {NewsHit(it.date,json.decodeFromString<NewsArticle>(it.payload))}
        if(bookmarksOnly)return saved
        return (saved+dao.search(pattern).map {NewsHit(it.date,json.decodeFromString<NewsArticle>(it.payload))}).distinctBy {it.article.storyKey}.take(200)
    }
    override suspend fun pin(date:String,pinned:Boolean){db.withTransaction {dao.edition(date)?.let {dao.put(it.copy(pinned=pinned))}};load()}
    override suspend fun remove(date:String){db.withTransaction {require(date!=dao.setting("latest")){"Keep the current edition for offline reading"};dao.deleteArticles(date);dao.deleteEdition(date)};load()}
    override suspend fun trim(){db.withTransaction {
        val rows=dao.editions();val latest=dao.setting("latest");var count=rows.size;var bytes=rows.sumOf {it.bytes}+dao.savedBytes()
        for(r in rows.asReversed()) {
            if(count<=15 && bytes<=100L*1024*1024)break
            if(r.date==latest || r.date==activeDate || r.pinned)continue
            dao.deleteArticles(r.date);dao.deleteEdition(r.date);count--;bytes-=r.bytes
        }
    };load()}
}
