package com.pocketbotwin.feature.capture

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.feature.capture.data.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.util.UUID
import java.util.zip.*

class DocumentIntakeTest {
    private val context=ApplicationProvider.getApplicationContext<Context>()
    private val created=mutableListOf<File>()
    @After fun cleanup(){created.forEach {it.delete()}}
    private fun doc(xml:String)=File(context.cacheDir,"${UUID.randomUUID()}.docx").also {file->created+=file;ZipOutputStream(file.outputStream()).use {it.putNextEntry(ZipEntry("word/document.xml"));it.write(xml.toByteArray());it.closeEntry()}}
    @Test fun wordTextRetainsParagraphsAndDoesNotFollowRelationships() {
        val file=doc("""<w:document xmlns:w="urn:word"><w:body><w:p><w:r><w:t>Hello &amp; welcome</w:t></w:r></w:p><w:p><w:r><w:t>Second paragraph</w:t></w:r></w:p></w:body></w:document>""")
        assertEquals("Hello & welcome\nSecond paragraph",readDocxText(file))
    }
    @Test fun wordExternalEntitiesAreRejected() {
        val file=doc("""<!DOCTYPE x [<!ENTITY secret SYSTEM "file:///etc/passwd">]><document><t>&secret;</t></document>""")
        try {readDocxText(file);fail("Must reject external entities")}catch(_:IllegalArgumentException){}
    }
    @Test fun pdfPagesAreRecognizedOnDevice()=runBlocking {
        val id=AttachmentId(UUID.randomUUID().toString())
        val file=File(context.filesDir,"capture_sources/${id.value}.bin").apply {parentFile!!.mkdirs()};created+=file
        val d=android.graphics.pdf.PdfDocument()
        try {
            for((index,text) in listOf("Pocket attachment test","Review before sending").withIndex()){
                val page=d.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(600,800,index+1).create())
                page.canvas.drawColor(android.graphics.Color.WHITE)
                page.canvas.drawText(text,40f,100f,android.graphics.Paint().apply {textSize=32f;color=android.graphics.Color.BLACK})
                d.finishPage(page)
            }
            file.outputStream().use {d.writeTo(it)}
        } finally {d.close()}
        val a=Attachment(id,"test.pdf","application/pdf",file.length(),android.net.Uri.fromFile(file).toString())
        val text=BundledOcr(CaptureLocalStore(context)).recognize(a,OcrScript.LATIN)
        assertTrue(text.contains("Pocket",true));assertTrue(text.contains("Review",true));assertTrue(text.contains("Page 2"))
    }
}
