package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable
import java.net.URI
import java.security.MessageDigest

@Serializable data class NewsSource(val name:String="",val url:String="",val reliability:String?=null)
@Serializable data class NewsDisclosure(val summaryIsAiGenerated:Boolean?=null,val model:String?=null)
@Serializable data class NewsArticle(
    val id:String,val slug:String,val headline:String,val content:String,
    val category:String="other",val deck:String="",val summary:String="",val displayPosition:String="",
    val source:NewsSource=NewsSource(),val originalUrl:String="",val publishedAt:String="",val retrievedAt:String="",
    val readingTimeMin:Int=0,val tags:List<String> = emptyList(),val keyPoints:List<String> = emptyList(),
    val relatedArticleIds:List<String> = emptyList(),val aiDisclosure:NewsDisclosure?=null,
) {
    val storyKey:String get() {
        val identity=runCatching {URI(originalUrl).let {u->
            require(safeNewsUrl(originalUrl));URI(u.scheme.lowercase(),null,u.host.lowercase(),u.port,u.path,u.query,null).toASCIIString()
        }}.getOrElse {"slug:$slug"}
        return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString(""){"%02x".format(it)}
    }
}
@Serializable data class NewsSection(val id:String,val label:String,val order:Int=0,val visible:Boolean=true,val articleIds:List<String> = emptyList())
@Serializable data class NewsEdition(val schemaVersion:String,val editionId:String,val editionDate:String,val status:String,
    val updatedAt:String="",val publishedAt:String="",val timezone:String="UTC",val leadStoryId:String?=null,
    val articles:List<NewsArticle>,val sections:List<NewsSection> = emptyList(),val savedAt:Long=0)
@Serializable data class NewsArchiveEntry(val id:String,val editionDate:String,val status:String="published",val storyCount:Int=0,val leadHeadline:String="",val categories:List<String> = emptyList())
@Serializable data class NewsMark(val key:String,val read:Boolean=false,val bookmarked:Boolean=false,val paragraph:Int=0,val offset:Int=0)
data class NewsEditionInfo(val date:String,val id:String,val count:Int,val savedAt:Long,val bytes:Long,val pinned:Boolean=false)
data class NewsHit(val date:String,val article:NewsArticle)
data class NewsShelf(val editions:List<NewsEditionInfo> = emptyList(),val latestDate:String?=null,
    val archive:List<NewsArchiveEntry> = emptyList(),val marks:Map<String,NewsMark> = emptyMap(),
    val busy:Boolean=false,val message:String="",val requests:Int=0,val nextCheckAt:Long=0,val bytes:Long=0)
data class NewsResponse<T>(val value:T?=null,val notModified:Boolean=false,val etag:String?=null,val lastModified:String?=null)
class NewsRemoteFailure(val status:Int,val retryAt:Long=0):Exception("News server returned HTTP $status")

fun safeNewsUrl(value:String):Boolean=runCatching {
    val u=URI(value);value.length<=8192 && value.none(Char::isISOControl) && u.scheme?.lowercase() in listOf("https","http") && !u.host.isNullOrBlank() && u.userInfo==null
}.getOrDefault(false)

fun newsCategoryLabel(value:String)=when(value.lowercase()) {
    "world"->"World";"war"->"War";"technology"->"Technology";"business"->"Business"
    "science"->"Science";"culture"->"Culture";"crypto"->"Crypto";"politics"->"Politics"
    else->value.replace('_',' ').replaceFirstChar {it.uppercase()}
}
