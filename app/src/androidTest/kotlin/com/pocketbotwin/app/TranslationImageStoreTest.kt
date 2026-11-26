package com.pocketbotwin.app

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class TranslationImageStoreTest {
    @Test fun selectedImageSurvivesReopenCropAndOriginalRestore()=runBlocking {
        val base=ApplicationProvider.getApplicationContext<Context>()
        val dir=File(base.cacheDir,"translation-test-${UUID.randomUUID()}").also {it.mkdirs()}
        val context=object:ContextWrapper(base){override fun getNoBackupFilesDir()=dir}
        try {
            val input=File(dir,"input.png")
            val bitmap=Bitmap.createBitmap(400,200,Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.GREEN)
            input.outputStream().use {bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
            val store=TranslationImageStore(context)
            val image=store.import(Uri.fromFile(input))
            assertEquals(400,image.width)
            store.crop(image,.25f.. .75f,0f..1f)
            assertEquals(200,TranslationImageStore(context).load()!!.width)
            assertEquals(400,store.resetCrop()!!.width)
            store.clear()
            assertNull(store.load())
        }finally {dir.deleteRecursively()}
    }
    @Test fun unreadableReplacementKeepsPreviousImage()=runBlocking {
        val base=ApplicationProvider.getApplicationContext<Context>()
        val dir=File(base.cacheDir,"translation-test-${UUID.randomUUID()}").also {it.mkdirs()}
        val context=object:ContextWrapper(base){override fun getNoBackupFilesDir()=dir}
        try {
            val input=File(dir,"input.png")
            val bitmap=Bitmap.createBitmap(40,20,Bitmap.Config.ARGB_8888)
            input.outputStream().use {bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
            val store=TranslationImageStore(context)
            store.import(Uri.fromFile(input))
            val bad=File(dir,"bad.png").also {it.writeText("not an image")}
            assertTrue(runCatching {store.import(Uri.fromFile(bad))}.isFailure)
            assertEquals(40,store.load()!!.width)
        }finally {dir.deleteRecursively()}
    }
}
