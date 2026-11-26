package com.pocketbotwin.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.pdf.PdfDocument
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.adapter.companion.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import com.pocketbotwin.feature.home.cacheShared
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import java.io.File

class AttachmentWorkflowTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    @Test fun paginatePreviewPdfAndSaveExactBytes() {
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val root=app.root
        val profile=runBlocking {root.settings.get(ConnectionId("companion-live-acceptance"))}!!
        val local=runBlocking {
            val c=root.home.createConversation("Synthetic attachment UI test")
            val mapping=CompanionSessions(profile,SafeHttpTransport(),root.secrets).mapping(c.id,"synthetic-files")
            assertTrue(root.home.cacheShared(mapping,"synthetic-files","Synthetic attachment UI test",false,emptyList(),null,false,0,false) is WriteResult.Saved)
            c.id
        }
        val plain="Synthetic attachment preview".toByteArray()
        val d=PdfDocument()
        val pdf=try {repeat(2) {index->val p=d.startPage(PdfDocument.PageInfo.Builder(200,300,index+1).create());p.canvas.drawText("Synthetic page",10f,40f,android.graphics.Paint().apply {textSize=16f});d.finishPage(p)};java.io.ByteArrayOutputStream().use {d.writeTo(it);it.toByteArray()}} finally {d.close()}
        val rows=listOf(CompanionFile(CompanionFiles.hash(plain),"synthetic.txt","text/plain",plain.size.toLong()),CompanionFile(CompanionFiles.hash(pdf),"synthetic.pdf","application/pdf",pdf.size.toLong()))
        fun meta(f:CompanionFile)=buildJsonObject {put("id",f.id);put("name",f.name);put("mime",f.mime);put("size",f.size)}
        fun response(v:JsonElement)=HttpResponse(200,emptyMap(),v.toString().toByteArray())
        val transport=HttpTransport {request->
            if(request.url.endsWith("/files"))response(buildJsonObject {val later=request.queryParameters["offset"]=="1";put("items",JsonArray(listOf(meta(rows[if(later)1 else 0]))));put("next",if(later)JsonNull else buildJsonObject {put("offset",1)});put("scanned",1);put("unavailable",0)})
            else {
                val row=rows.first {request.url.contains(it.id)}
                when {request.url.endsWith("/info")->response(meta(row));request.url.endsWith("/text")->response(buildJsonObject {put("text",plain.decodeToString());put("truncated",false)});else->HttpResponse(200,emptyMap(),(if(row.mime=="application/pdf")pdf else plain).copyOf())}
            }
        }
        val controller=ConversationFilesController(app,root,local,transport)
        val destination=File(app.cacheDir,"companion-files/synthetic-output/test.txt").apply {parentFile!!.mkdirs();writeText("")}
        val uri=FileProvider.getUriForFile(app,app.packageName+".attachments",destination)
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        var saveRequested=false
        val monitor=object:Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent:Intent):Instrumentation.ActivityResult? {
                if(intent.action!=Intent.ACTION_CREATE_DOCUMENT)return null
                assertEquals("text/plain",intent.type);assertEquals("synthetic.txt",intent.getStringExtra(Intent.EXTRA_TITLE));saveRequested=true
                return Instrumentation.ActivityResult(Activity.RESULT_OK,Intent().setData(uri))
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            compose.activity.setContent {MaterialTheme {ConversationFilesDialog(local,root,controller){}}}
            compose.waitUntil(10_000){compose.onAllNodesWithText("synthetic.txt").fetchSemanticsNodes().isNotEmpty()}
            compose.onNodeWithText("Preview").performClick()
            try {compose.waitUntil(10_000){compose.onAllNodesWithText("Synthetic attachment preview").fetchSemanticsNodes().isNotEmpty()}}
            catch(e:AssertionError){throw AssertionError(compose.onRoot(useUnmergedTree=true).printToString(),e)}
            compose.onNodeWithText("Close preview").performClick()
            compose.onNodeWithText("Save").performClick()
            compose.waitUntil(10_000){destination.length()==plain.size.toLong()}
            assertTrue(saveRequested);assertArrayEquals(plain,destination.readBytes())
            compose.onNodeWithText("Load more files").performScrollTo().performClick()
            compose.waitUntil(5000){compose.onAllNodesWithText("synthetic.pdf").fetchSemanticsNodes().isNotEmpty()}
            compose.onAllNodesWithText("Preview")[1].performClick()
            compose.waitUntil(10_000){compose.onAllNodesWithText("1 / 2").fetchSemanticsNodes().isNotEmpty()}
            compose.onNodeWithText("Next").performClick()
            compose.waitUntil(10_000){compose.onAllNodesWithText("2 / 2").fetchSemanticsNodes().isNotEmpty()}
        } finally {instrumentation.removeMonitor(monitor);destination.delete();runBlocking {root.home.deleteLocal(local)}}
    }
}
