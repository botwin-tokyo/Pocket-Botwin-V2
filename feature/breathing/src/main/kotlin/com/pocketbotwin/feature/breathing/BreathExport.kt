package com.pocketbotwin.feature.breathing
import android.graphics.*
import android.graphics.pdf.PdfDocument
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.contracts.BreathingRepository
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object BreathExport {
    suspend fun write(repo:BreathingRepository,ids:List<String>,includeNotes:Boolean,format:String,output:OutputStream,progress:(String)->Unit) = withContext(Dispatchers.IO) {
        require(format in setOf("PDF","PNG ZIP","Data ZIP")){"Unsupported export format"}
        require(ids.isNotEmpty()&&ids.size<=500){"Choose 1–500 sessions per batch"}
        val sessions=ids.distinct().map {id->requireNotNull(repo.get(id)){"A selected session was deleted; select again"}}.map {s->
            val linked=if(includeNotes)repo.notes.value.filter {s.id in it.sessionIds}.joinToString("\n\n") {"${breathDate(it.at)}: ${it.text}"} else ""
            s.copy(device="",contextHistory=emptyList(),notes=if(includeNotes)listOf(s.notes,linked).filter {it.isNotBlank()}.joinToString("\n\n") else "",tags=if(includeNotes)s.tags else emptyList(),trials=s.trials.map {it.copy(rawPackets=emptyList(),notes=if(includeNotes)it.notes else "")})
        }
        val json=Json {encodeDefaults=true;prettyPrint=true}
        if(format=="PDF") {
            val pdf=PdfDocument();try {var pageNo=0
                sessions.forEachIndexed {index,s->currentCoroutineContext().ensureActive();progress("Rendering ${index+1}/${sessions.size}")
                    s.trials.ifEmpty {listOf(BreathTrial("empty",s.at))}.forEachIndexed {trial,t->
                        val page=pdf.startPage(PdfDocument.PageInfo.Builder(595,842,++pageNo).create());drawReport(page.canvas,595f,842f,s,t,trial+1);pdf.finishPage(page)
                    }
                    val reportNotes=listOf(s.notes,s.trials.mapIndexedNotNull {i,t->t.notes.takeIf {it.isNotBlank()}?.let {"Trial ${i+1}: $it"}}.joinToString("\n\n")).filter {it.isNotBlank()}.joinToString("\n\n")
                    if(reportNotes.isNotBlank())pageNo=drawNotePages(pdf,s.copy(notes=reportNotes),pageNo)
                };pdf.writeTo(output)
            }finally {pdf.close()}
        } else ZipOutputStream(output).use {zip->
            zip.putNextEntry(ZipEntry("manifest.json"));zip.write("{\"schema\":1,\"sessions\":${sessions.size},\"notesIncluded\":$includeNotes,\"curveUnits\":\"flowVolume L,L/s; volumeTime s,L\",\"deviceIdentifiersIncluded\":false}".toByteArray());zip.closeEntry()
            sessions.forEachIndexed {index,s->currentCoroutineContext().ensureActive();progress("Exporting ${index+1}/${sessions.size}");val name="session-${index+1}"
                zip.putNextEntry(ZipEntry("$name.json"));zip.write(json.encodeToString(s).toByteArray());zip.closeEntry()
                if(format=="PNG ZIP")s.trials.ifEmpty {listOf(BreathTrial("empty",s.at))}.forEachIndexed {trial,t->
                    currentCoroutineContext().ensureActive();val bitmap=Bitmap.createBitmap(1190,1684,Bitmap.Config.ARGB_8888)
                    try {val canvas=Canvas(bitmap);canvas.scale(2f,2f);drawReport(canvas,595f,842f,s,t,trial+1);zip.putNextEntry(ZipEntry("$name-trial-${trial+1}.png"));check(bitmap.compress(Bitmap.CompressFormat.PNG,100,zip));zip.closeEntry()}finally {bitmap.recycle()}
                }
            }
            zip.putNextEntry(ZipEntry("measurements.csv"));zip.write("session,at,source,trial,metric,value,unit\n".toByteArray())
            sessions.forEachIndexed {i,s->s.trials.forEachIndexed {j,t->t.metrics.filterKeys {it in breathUnits}.forEach {(key,value)->zip.write("${i+1},${s.at},${s.source.filter {it.isLetterOrDigit()||it=='_'}},${j+1},$key,$value,${breathUnits[key]}\n".toByteArray())}}};zip.closeEntry()
        }
        progress("Export complete: ${sessions.size} sessions")
    }
    private fun drawReport(c:Canvas,w:Float,h:Float,s:BreathSession,t:BreathTrial,index:Int) {
        c.drawColor(Color.WHITE);val p=Paint(Paint.ANTI_ALIAS_FLAG).apply {color=Color.BLACK;textSize=20f}
        c.drawText("POCKET BOTWIN • SPIROMETRY",24f,32f,p);p.textSize=12f
        c.drawText("${breathDate(s.at,java.time.ZoneId.of(s.zone))} • ${s.zone} • ${s.source}",24f,54f,p);c.drawText("Trial $index • ${s.status} • ${t.quality.take(65)}",24f,74f,p)
        var saved=c.save();c.translate(12f,88f);BreathChartRenderer.draw(c,w-24,270f,listOf(t),true);c.restoreToCount(saved)
        saved=c.save();c.translate(12f,370f);BreathChartRenderer.draw(c,w-24,270f,listOf(t),false);c.restoreToCount(saved)
        var y=665f;breathUnits.forEach {(key,unit)->c.drawText("${breathLabel(key)}: ${t.metrics[key]?.let {"%.3f".format(java.util.Locale.US,it)}?:"Not recorded"} $unit",28f,y,p);y+=19}
        p.textSize=10f;c.drawText("${if(t.complete)"Recorded result" else "Partial capture"} • personal tracking report • no diagnostic interpretation",24f,h-32,p)
        if(s.notes.isNotBlank())c.drawText("Personal notes included in companion data / PDF notes pages.",24f,h-17,p)
    }
    private suspend fun drawNotePages(pdf:PdfDocument,s:BreathSession,previous:Int):Int {
        val paint=android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {textSize=13f;color=Color.BLACK}
        val layout=android.text.StaticLayout.Builder.obtain(s.notes,0,s.notes.length,paint,540).setLineSpacing(3f,1f).build()
        var line=0;var pageNo=previous
        while(line<layout.lineCount) {
            currentCoroutineContext().ensureActive()
            val top=layout.getLineTop(line);var end=line+1
            while(end<layout.lineCount&&layout.getLineBottom(end)-top<=740)end++
            val page=pdf.startPage(PdfDocument.PageInfo.Builder(595,842,++pageNo).create())
            val c=page.canvas;c.drawColor(Color.WHITE)
            c.drawText("Personal notes - ${breathDate(s.at,java.time.ZoneId.of(s.zone))}",24f,30f,paint)
            val save=c.save();c.clipRect(24f,55f,564f,55f+layout.getLineBottom(end-1)-top)
            c.translate(24f,55f-top);layout.draw(c);c.restoreToCount(save)
            pdf.finishPage(page);line=end
        }
        return pageNo
    }
}
