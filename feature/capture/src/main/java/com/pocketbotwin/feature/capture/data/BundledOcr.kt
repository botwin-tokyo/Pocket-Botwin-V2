package com.pocketbotwin.feature.capture.data

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.pocketbotwin.core.model.Attachment
import com.pocketbotwin.feature.capture.domain.CaptureSelection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max

enum class OcrScript(val label: String) { LATIN("Latin"), JAPANESE("Japanese") }

/** Bundled models: recognition remains on-device; no upload path or Play-services model download. */
class BundledOcr(private val store: CaptureLocalStore) {
    suspend fun recognize(attachment: Attachment, script: OcrScript): String {
        if(attachment.mimeType=="application/pdf")return withContext(Dispatchers.IO) {
            android.os.ParcelFileDescriptor.open(store.file(attachment),android.os.ParcelFileDescriptor.MODE_READ_ONLY).use {fd->
                android.graphics.pdf.PdfRenderer(fd).use {pdf->
                    require(pdf.pageCount in 1..20) {"PDF OCR supports up to 20 pages. Choose a shorter PDF."}
                    val text=StringBuilder()
                    for(index in 0 until pdf.pageCount) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val bitmap=pdf.openPage(index).use {p->
                            require(p.width>0 && p.height>0)
                            val scale=2048f/maxOf(p.width,p.height)
                            Bitmap.createBitmap((p.width*scale).toInt().coerceAtLeast(1),(p.height*scale).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888).also {b->b.eraseColor(android.graphics.Color.WHITE);p.render(b,null,null,android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)}
                        }
                        text.append("Page ${index+1}\n").append(recognizeBitmap(bitmap,script)).append("\n\n")
                        require(text.length<=CaptureSelection.MAX_REVIEW_CHARACTERS) {"PDF text exceeds the review limit. Choose a shorter PDF."}
                    }
                    text.toString().trimEnd()
                }
            }
        }
        require(attachment.mimeType.startsWith("image/")) {"Select an image or PDF"}
        return recognizeBitmap(boundedBitmap(store.file(attachment),2_048),script)
    }
    private suspend fun recognizeBitmap(bitmap:Bitmap,script:OcrScript):String {
        val recognizer = when (script) {
            OcrScript.LATIN -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            OcrScript.JAPANESE -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
        }
        // Task cancellation cannot interrupt native OCR; dispose only after its completion callback.
        return suspendCancellableCoroutine { continuation ->
            try {
                recognizer.process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener { task ->
                    try {
                        if (continuation.isActive) {
                            if (task.isSuccessful) {
                                val text = task.result.text
                                if (text.length <= CaptureSelection.MAX_REVIEW_CHARACTERS) continuation.resume(text)
                                else continuation.resumeWithException(IllegalArgumentException("Recognized text exceeds the review limit."))
                            } else continuation.resumeWithException(task.exception ?: IllegalStateException("Recognition could not finish."))
                        }
                    } finally { recognizer.close(); bitmap.recycle() }
                }
            } catch (error: Exception) {
                recognizer.close(); bitmap.recycle()
                if (continuation.isActive) continuation.resumeWithException(error)
            }
        }
    }
}

suspend fun boundedBitmap(file: File, maxDimension: Int = 1_200): Bitmap = withContext(Dispatchers.IO) {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        require(info.size.width in 1..40_000 && info.size.height in 1..40_000) { "Image dimensions are unsupported." }
        val ratio = max(info.size.width, info.size.height).toDouble() / maxDimension
        if (ratio > 1) decoder.setTargetSize(max(1, (info.size.width / ratio).toInt()), max(1, (info.size.height / ratio).toInt()))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
}
