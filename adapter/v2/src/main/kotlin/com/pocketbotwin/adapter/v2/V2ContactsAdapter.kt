package com.pocketbotwin.adapter.v2

import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.HttpTransport
import kotlinx.serialization.json.*

class V2ContactsAdapter(connection: V2ScheduleConnection, transport: HttpTransport, secrets: SecretStore) {
    private val client = V2DispatchClient(connection, transport, secrets, PROTOCOL, "contacts",
        setOf("capabilities", "list", "get", "portrait", "requestStatus", "harnessStatus", "check"),
        setOf("createContact", "updateContact", "deleteContact", "retryHarness", "beginPortrait", "portraitChunk", "finishPortrait"), 20_000_000)
    suspend fun dispatch(operation: String, payload: JsonObject = buildJsonObject {}, key: String? = null) = client.dispatch(operation, payload, key)
    suspend fun list(): Outcome<SharedContactCatalog> = decode(dispatch("list")) { value ->
        val root = value.jsonObject
        val rows = root.getValue("contacts").jsonArray.also { require(it.size <= 10000) }.map { item ->
            val row = item.jsonObject
            SharedContactRow(id(row), revision(row), string(row, "displayName"), string(row,"altName"), string(row,"subtitle"),
                (row["search"] as? JsonObject)?.values?.filter { it != JsonNull }?.map { it.jsonPrimitive.content }.orEmpty(), row["portrait"]?.takeUnless {it==JsonNull}?.jsonObject)
        }
        require(rows.map { it.id }.distinct().size == rows.size && root.getValue("total").jsonPrimitive.int == rows.size)
        SharedContactCatalog(rows.sortedBy { it.displayName.lowercase() }, root.getValue("catalogRevision").jsonPrimitive.long.also { require(it >= 0) })
    }
    suspend fun get(id: String): Outcome<SharedContact> = decode(dispatch("get", identity(id))) { parse(it.jsonObject).also { require(it.id == id) } }
    suspend fun portrait(id:String,thumb:Boolean):Outcome<ByteArray> {
        if(!id.matches(Regex("p_[0-9a-f]{32}")))return Outcome.Unsupported("Invalid linked portrait")
        return decode(dispatch("portrait",buildJsonObject {put("id",id);put("variant",if(thumb) "thumb" else "display")})) {
            val row=it.jsonObject
            require(row.getValue("mime").jsonPrimitive.content in setOf("image/webp","image/png","image/jpeg"))
            val w=row.getValue("width").jsonPrimitive.int;val h=row.getValue("height").jsonPrimitive.int
            require(w>0 && h>0 && w.toLong()*h<=50_000_000)
            val encoded=row.getValue("base64").jsonPrimitive.content;require(encoded.length<=14_000_000)
            java.util.Base64.getDecoder().decode(encoded).also {require(it.size in 1..10*1024*1024)}
        }
    }
    companion object {
        const val PROTOCOL = "agent-v2-contacts-v1"
        fun identity(id: String) = buildJsonObject { require(id.matches(Regex("[A-Za-z0-9_-]{1,128}"))); put("id", id) }
        private fun id(row: JsonObject) = string(row,"id").also { identity(it) }
        private fun revision(row: JsonObject) = row.getValue("revision").jsonPrimitive.long.also { require(it >= 1) }
        private fun string(row: JsonObject, key: String) = row[key]?.takeUnless { it == JsonNull }?.jsonPrimitive?.also { require(it.isString) }?.content.orEmpty()
        fun parse(row: JsonObject): SharedContact {
            val wallet = row["wallets"] as? JsonObject ?: buildJsonObject {}
            val values = SharedContactValues(string(row,"displayName"),string(row,"altName"),string(row,"subtitle"),string(row,"twitter"),
                string(row,"phone"),string(row,"email"),string(row,"postalAddress"),string(row,"notes"),
                string(wallet,"eth"),string(wallet,"btc"),string(wallet,"sol"),row["portrait"]?.takeUnless { it == JsonNull }?.jsonObject)
            require(values.validation() == null)
            return SharedContact(id(row), revision(row), values, string(row,"updatedAt"))
        }
        fun values(value: SharedContactValues): JsonObject = buildJsonObject {
            require(value.validation() == null)
            put("displayName",value.displayName)
            mapOf("altName" to value.altName, "subtitle" to value.subtitle, "twitter" to value.twitter, "phone" to value.phone,
                "email" to value.email, "postalAddress" to value.postalAddress, "notes" to value.notes).forEach { (k,v) -> put(k, if(v.isEmpty()) JsonNull else JsonPrimitive(v)) }
            put("wallets",buildJsonObject { mapOf("eth" to value.eth,"btc" to value.btc,"sol" to value.sol).forEach { (k,v) -> put(k,if(v.isEmpty()) JsonNull else JsonPrimitive(v)) } })
            put("portrait", value.portrait ?: JsonNull)
        }
        fun save(draft: SharedContactDraft) = buildJsonObject {
            val base = draft.base
            if(base == null) put("contact", values(draft.values))
            else { put("id",identity(base.id).getValue("id")); put("baseRevision",base.revision); put("patch",values(draft.values)) }
        }
        fun delete(contact: SharedContact) = buildJsonObject { put("id",identity(contact.id).getValue("id")); put("baseRevision", contact.revision); put("confirm",true) }
        private fun <T> decode(r: Outcome<JsonElement>, block: (JsonElement) -> T): Outcome<T> = when(r) {
            is Outcome.Success -> try { Outcome.Success(block(r.value)) } catch (_: Exception) { Outcome.Failure(AppError("contacts","decode","SCHEMA","The shared Contacts response was incompatible. Cached records and drafts are retained.")) }
            is Outcome.Failure -> r
            is Outcome.Unsupported -> r
        }
    }
}
