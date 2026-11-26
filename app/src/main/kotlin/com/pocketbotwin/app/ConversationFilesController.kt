package com.pocketbotwin.app

import android.content.Context
import android.util.AtomicFile
import com.pocketbotwin.adapter.companion.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.SafeHttpTransport
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

class ConversationFilesController(private val context:Context,private val root:AppCompositionRoot,private val local:ConversationId,private val transport:com.pocketbotwin.core.network.HttpTransport=SafeHttpTransport()) {
    data class State(val items:List<CompanionFile> = emptyList(),val busy:Boolean=false,val loaded:Boolean=false,val hasMore:Boolean=false,val unavailable:Int=0,val message:String?=null)
    private val mutable=MutableStateFlow(State());val state=mutable.asStateFlow()
    private val lock=Mutex();private var cursor:Map<String,String>?=null
    private var binding:Pair<ConnectionProfile,SessionMapping>?=null
    private suspend fun bound():Pair<ConnectionProfile,SessionMapping> {
        val c=root.home.getConversation(local) ?: error("No conversation")
        val p=root.settings.get(c.connectionId!!) ?: error("No connection")
        require(p.mode==ConnectionMode.COMPANION)
        val m=root.home.getSessionMapping(local,p.id) ?: error("No shared thread")
        require(CompanionSessions(p,SafeHttpTransport(),root.secrets).belongs(m))
        val now=p to m
        require(binding==null || binding==now)
        binding=now;return now
    }
    private fun client(p:ConnectionProfile)=CompanionFiles(p,transport,root.secrets)
    suspend fun load(more:Boolean=false)=lock.withLock {withContext(Dispatchers.IO) {
        mutable.update {it.copy(busy=true,message=null)}
        try {
            if(more && cursor==null)return@withContext
            val (p,m)=bound();val r=client(p).list(m.remoteSessionId,if(more)cursor else null)
            when(r) {
                is Outcome.Success->{cursor=r.value.next;mutable.update {it.copy(items=((if(more)it.items else emptyList())+r.value.items).distinctBy {it.id},loaded=true,hasMore=cursor!=null,unavailable=(if(more)it.unavailable else 0)+r.value.unavailable)}}
                is Outcome.Failure->mutable.update {it.copy(message=if(r.error.code=="REMOTE_CONFLICT") "This thread continued elsewhere. Close Files and refresh shared history before reopening." else r.error.userMessage)}
                is Outcome.Unsupported->mutable.update {it.copy(message=r.reason)}
            }
        } catch(e:CancellationException){throw e} catch(_:Exception){mutable.update {it.copy(message="Open a shared conversation and refresh it, then reopen Files.")}}
        finally{mutable.update {it.copy(busy=false)}}
    }}
    suspend fun download(meta:CompanionFile):File=withContext(Dispatchers.IO) {
        val (p,_)=bound();require(state.value.items.any {it==meta})
        val scope=CompanionFiles.hash((p.id.value+p.endpointIdentity.toString()).toByteArray())
        val dir=File(context.cacheDir,"companion-files/$scope").apply {mkdirs()}
        val file=File(dir,meta.id)
        if(file.exists() && file.length()==meta.size && CompanionFiles.hash(file.readBytes())==meta.id)return@withContext file
        val bytes=when(val r=client(p).download(meta)){is Outcome.Success->r.value;else->error("Download unavailable")}
        val atomic=AtomicFile(file);val out=atomic.startWrite()
        try {out.write(bytes);atomic.finishWrite(out)}catch(e:Exception){atomic.failWrite(out);throw e}finally{bytes.fill(0)}
        // Bounded cache. Shared files are private until the user chooses Save or Open.
        var total=dir.listFiles().orEmpty().sumOf {it.length()}
        dir.listFiles().orEmpty().filter {it!=file}.sortedBy {it.lastModified()}.forEach {if(total>50*1024*1024){val size=it.length();if(it.delete())total-=size}}
        file
    }
    suspend fun text(meta:CompanionFile):CompanionText=withContext(Dispatchers.IO) {
        val (p,_)=bound();require(state.value.items.any {it==meta})
        (client(p).text(meta.id) as? Outcome.Success)?.value ?: error("Preview unavailable")
    }
}
class AttachmentFileProvider:androidx.core.content.FileProvider()
