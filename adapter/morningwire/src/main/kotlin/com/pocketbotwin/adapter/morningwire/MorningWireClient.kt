package com.pocketbotwin.adapter.morningwire

import com.pocketbotwin.core.contracts.NewsRemote
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.serialization.json.Json
import java.time.*
import java.time.format.DateTimeFormatter

object MorningWireCodec {
    private val json=Json {ignoreUnknownKeys=true;coerceInputValues=true}
    fun edition(text:String):NewsEdition {
        require(text.length<=20*1024*1024){"Edition too large"}
        val d=json.decodeFromString<NewsEdition>(text)
        require(d.schemaVersion.substringBefore('.')=="1"){"Unsupported news schema"}
        LocalDate.parse(d.editionDate)
        require(d.editionId.length in 1..300 && d.status=="published"){"Edition is not published"}
        require(d.articles.size in 1..5000){"Edition has no usable articles"}
        require(d.articles.map {it.id}.distinct().size==d.articles.size){"Duplicate article identifiers"}
        require(d.sections.size<=100 && d.sections.map {it.id}.distinct().size==d.sections.size){"Invalid sections"}
        val articles=d.articles.filterNot {it.category.equals("weather",true)}.map {a->
            require(a.id.length in 1..300 && a.slug.length in 1..500 && a.headline.isNotBlank() && a.headline.length<=2000)
            require(a.content.isNotBlank() && a.content.length<=1_000_000){"An article body is incomplete"}
            require(a.summary.length<=1_000_000 && a.deck.length<=10000 && a.category.length<=100)
            require(a.readingTimeMin in 0..10000)
            listOf(a.publishedAt,a.retrievedAt).filter {it.isNotBlank()}.forEach {Instant.parse(it)}
            a.copy(category=a.category.lowercase())
        }
        require(articles.isNotEmpty()){ "No non-weather articles available" }
        val ids=articles.map {it.id}.toSet()
        return d.copy(articles=articles,leadStoryId=d.leadStoryId?.takeIf {it in ids} ?: articles.first().id,
            sections=d.sections.filterNot {it.id.equals("weather",true)}.sortedBy {it.order}.map {it.copy(articleIds=it.articleIds.filter {id->id in ids}.distinct())})
    }
    fun archive(text:String):List<NewsArchiveEntry> {
        val rows=json.decodeFromString<List<NewsArchiveEntry>>(text)
        require(rows.size<=10000)
        rows.forEach {LocalDate.parse(it.editionDate);require(it.id.length in 1..300)}
        require(rows.map {it.editionDate}.distinct().size==rows.size){"Duplicate archive dates"}
        return rows.filter {it.status=="published"}.map {it.copy(categories=it.categories.filterNot {c->c.equals("weather",true)})}.sortedByDescending {it.editionDate}
    }
}

class MorningWireClient(private val baseUrl:String, private val transport:HttpTransport=SafeHttpTransport(),private val now:()->Long=System::currentTimeMillis):NewsRemote {
    private suspend fun get(path:String,etag:String?=null,lastModified:String?=null):HttpResponse {
        val endpoint = requireNotNull(EndpointPolicy.validate(baseUrl).valueOrNull()) { "Configure News in Settings." }
        val headers=mutableMapOf("User-Agent" to "PocketBotwin/0.1 MorningWireReader","Accept" to "application/json")
        etag?.let {headers["If-None-Match"]=it};lastModified?.let {headers["If-Modified-Since"]=it}
        val r=transport.execute(HttpRequest(endpoint.origin + endpoint.pathScope.trimEnd('/') + path,headers=headers,maxResponseBytes=20*1024*1024,timeoutMillis=25000,allowNotModified=true))
        if(r.status!=200 && r.status!=304) {
            val value=r.header("Retry-After")
            val retry=value?.toLongOrNull()?.coerceIn(0,604800)?.let {now()+it*1000} ?: runCatching {ZonedDateTime.parse(value,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()}.getOrDefault(0)
            throw NewsRemoteFailure(r.status,retry)
        }
        if(r.status==200)require(r.header("Content-Type")?.substringBefore(';')?.trim() in listOf("application/json","application/problem+json")){"News response was not JSON"}
        return r
    }
    override suspend fun latest(etag:String?,lastModified:String?):NewsResponse<NewsEdition> {
        val r=get("/api/edition/latest",etag,lastModified)
        return NewsResponse(if(r.status==200)MorningWireCodec.edition(r.text()) else null,r.status==304,r.header("ETag"),r.header("Last-Modified"))
    }
    override suspend fun archive()=MorningWireCodec.archive(get("/api/editions").text())
    override suspend fun edition(date:String):NewsEdition {
        require(LocalDate.parse(date).toString()==date)
        return MorningWireCodec.edition(get("/api/editions/$date").text()).also {require(it.editionDate==date){"Archive date mismatch"}}
    }
    private fun HttpResponse.header(name:String)=headers.entries.firstOrNull {it.key.equals(name,true)}?.value?.firstOrNull()
}
