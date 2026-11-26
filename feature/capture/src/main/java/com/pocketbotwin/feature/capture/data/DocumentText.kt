package com.pocketbotwin.feature.capture.data

import com.pocketbotwin.feature.capture.domain.CaptureSelection
import java.io.File
import java.util.zip.ZipFile
import org.xmlpull.v1.XmlPullParser

/** Extracts document text only, never macros, embedded files, relationships or external resources. */
fun readDocxText(file:File):String=ZipFile(file).use {zip->
    val entry=zip.getEntry("word/document.xml") ?: throw IllegalArgumentException("This file does not contain a Word document")
    require(entry.size in 1..4_000_000) {"Word document text exceeds the supported size"}
    val bytes=zip.getInputStream(entry).use {input->
        val out=java.io.ByteArrayOutputStream();val buf=ByteArray(8192)
        while(true){val n=input.read(buf);if(n<0)break;require(out.size()+n<=4_000_000);out.write(buf,0,n)}
        out.toByteArray()
    }
    val parser=android.util.Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
    parser.setInput(bytes.inputStream(),null)
    val text=StringBuilder();var inText=false
    while(parser.eventType!=XmlPullParser.END_DOCUMENT) {
        when(parser.eventType) {
            XmlPullParser.DOCDECL->throw IllegalArgumentException("Document type declarations are not supported")
            XmlPullParser.START_TAG->when(parser.name){"t"->inText=true;"tab"->text.append('\t');"br"->text.append('\n')}
            XmlPullParser.TEXT,XmlPullParser.ENTITY_REF->if(inText)text.append(parser.text.orEmpty())
            XmlPullParser.END_TAG->when(parser.name){"t"->inText=false;"p"->text.append('\n')}
        }
        require(text.length<=CaptureSelection.MAX_REVIEW_CHARACTERS) {"Word document text exceeds the review limit"}
        parser.nextToken()
    }
    text.toString().trimEnd()
}
