package com.pocketbotwin.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Explicit opt-in only. Credentials arrive in private app storage, never test assets. */
class TranslationDeviceTest {
    @Test fun configure()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("translationSetup")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val file=File(app.filesDir,"translation-setup-private.json")
        val data=try {Json.parseToJsonElement(file.readText()).jsonObject}finally {file.delete()}
        val services=ServiceAddresses(app)
        services.save(services.read("news"),data.getValue("ocrUrl").jsonPrimitive.content,data.getValue("translationUrl").jsonPrimitive.content)
        val api=services.translationApi(app.root.secrets)
        api.configure(data.getValue("ocr").jsonPrimitive.content,data.getValue("translation").jsonPrimitive.content)
        assertTrue(api.configured())
    }
    @Test fun liveSyntheticPipeline()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("translationLive")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val input=File(app.filesDir,"translation-synthetic.jpg")
        try {
            val api=ServiceAddresses(app).translationApi(app.root.secrets)
            assertTrue(api.configured())
            val ocr=api.ocr(input.readBytes())
            assertTrue(ocr.text.contains("09:00"))
            val translated=api.translate(ocr.text,"Chinese","English")
            assertTrue(translated.text.contains("library",ignoreCase=true))
            assertTrue(translated.text.contains("quiet",ignoreCase=true))
        }finally {input.delete()}
    }
}
