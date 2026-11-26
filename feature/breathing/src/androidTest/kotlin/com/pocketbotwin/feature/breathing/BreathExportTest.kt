package com.pocketbotwin.feature.breathing

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
class BreathExportTest {
    private val context=ApplicationProvider.getApplicationContext<Context>()
    private fun sample():BreathSession {
        val id=UUID.randomUUID().toString()
        return BreathSession(id,1700000000000L,device="PRIVATE_SERIAL",notes=(1..300).joinToString("\n") {"PRIVATE_NOTE line $it"},trials=listOf(BreathTrial("trial",1700000000000L,mapOf("fvc" to 3.5),listOf(BreathPoint(0.0,0.0),BreathPoint(0.2,6.0)),rawPackets=listOf("PRIVATE_RAW"))))
    }
    @Test fun zipKeepsValuesButExcludesPrivateNotesAndDevicePacketsByDefault()=runBlocking {
        val repo=BreathingStore(context);val session=sample();repo.save(session);repo.updateTrialNote(session.id,"trial","PRIVATE_TRIAL_NOTE")
        try {
            val out=ByteArrayOutputStream();BreathExport.write(repo,listOf(session.id),false,"Data ZIP",out){}
            val entries=mutableMapOf<String,String>()
            ZipInputStream(out.toByteArray().inputStream()).use {zip->while(true){val entry=zip.nextEntry?:break;entries[entry.name]=zip.readBytes().toString(Charsets.UTF_8)}}
            assertEquals(setOf("manifest.json","session-1.json","measurements.csv"),entries.keys)
            val text=entries.values.joinToString()
            assertFalse(text.contains("PRIVATE_"));assertTrue(text.contains("3.5"));assertTrue(text.contains("flowVolume"))
        } finally {repo.delete(session.id)}
    }
    @Test fun newlineHeavyNotesPaginateAndPdfRemainsReadable()=runBlocking {
        val repo=BreathingStore(context);val session=sample();repo.save(session)
        val file=File(context.cacheDir,"${session.id}.pdf")
        try {
            file.outputStream().use {BreathExport.write(repo,listOf(session.id),true,"PDF",it){}}
            file.copyTo(File(context.filesDir,"breathing-synthetic-report.pdf"),overwrite=true)
            ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY).use {fd->PdfRenderer(fd).use {pdf->
                assertTrue(pdf.pageCount>=7)
                listOf(0,pdf.pageCount-1).forEach {number->pdf.openPage(number).use {page->
                    assertEquals(595,page.width);assertEquals(842,page.height)
                    val bitmap=android.graphics.Bitmap.createBitmap(1190,1684,android.graphics.Bitmap.Config.ARGB_8888)
                    try {bitmap.eraseColor(android.graphics.Color.WHITE);page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);File(context.filesDir,"breathing-report-page-$number.png").outputStream().use {bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}}finally {bitmap.recycle()}
                }}
            }}
        } finally {repo.delete(session.id);file.delete()}
    }
}
