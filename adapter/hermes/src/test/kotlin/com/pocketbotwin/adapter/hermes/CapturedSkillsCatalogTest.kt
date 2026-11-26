package com.pocketbotwin.adapter.hermes

import com.pocketbotwin.core.model.SkillCatalogResult
import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in private workstation evidence. Captures and their contents never enter test output. */
class CapturedSkillsCatalogTest {
    @Test fun decoderPreservesEveryCapturedCatalogEntry() {
        val path = System.getenv("POCKET_SKILLS_CAPTURE")
        assumeTrue("Set POCKET_SKILLS_CAPTURE to a private local catalog envelope", !path.isNullOrBlank())
        val file = File(path!!)
        require(file.length() <= 4 * 1024 * 1024)
        val bytes = file.readBytes()
        val raw = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject["data"]!!.jsonArray
        val result = HermesSkillsClient.decode(bytes)
        assertTrue("Captured catalog must decode without loss", result is SkillCatalogResult.Loaded)
        val decoded = (result as SkillCatalogResult.Loaded).entries
        assertEquals("Entry count", raw.size, decoded.size)
        assertTrue("Every returned name and description must be preserved", raw.zip(decoded).all { (row, entry) ->
            row.jsonObject["name"]!!.jsonPrimitive.content == entry.name &&
                (row.jsonObject["description"]?.jsonPrimitive?.contentOrNull ?: "") == entry.description &&
                row.jsonObject["category"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } == entry.category
        })
        assertEquals("Distinct identities", decoded.size, decoded.map { it.id }.distinct().size)
    }
}
