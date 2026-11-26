package com.pocketbotwin.adapter.v2

import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.HttpTransport
import kotlinx.serialization.json.*

class V2NotesAdapter(connection: V2ScheduleConnection, transport: HttpTransport, secrets: SecretStore) {
    private val client = V2DispatchClient(connection, transport, secrets, PROTOCOL, "notes",
        setOf("capabilities", "listNotes", "getNote", "syncStatus"),
        setOf("createNote", "updateNote", "setPinned", "setArchived", "trashNote", "restoreNote", "retrySync", "refreshFromPi"), 20_000_000)
    suspend fun dispatch(operation: String, payload: JsonObject = buildJsonObject {}, key: String? = null) = client.dispatch(operation, payload, key)
    suspend fun list(filter: SharedNoteFilter): Outcome<List<SharedNote>> = decode(dispatch("listNotes", filterPayload(filter))) {
        it.jsonArray.also { a -> require(a.size <= 10000) }.map { note -> parseNote(note.jsonObject) }.also { notes -> require(notes.map { n -> n.id }.distinct().size == notes.size) }
    }
    suspend fun get(id: String, status: Boolean = false): Outcome<SharedNote> = decode(dispatch(if(status) "syncStatus" else "getNote", identity(id))) {
        parseNote(it.jsonObject).also { n -> require(n.id == id) }
    }
    companion object {
        const val PROTOCOL = "agent-v2-notes-v1"
        fun identity(id: String) = buildJsonObject { require(id.matches(Regex("[A-Za-z0-9_-]{1,160}"))); put("id", id) }
        fun change(note: SharedNote, value: Boolean? = null) = buildJsonObject {
            require(note.revision >= 1); put("id", identity(note.id)["id"]!!); put("expectedRevision", note.revision); value?.let { put("value", it) }
        }
        fun save(values: SharedNoteValues, base: SharedNote? = null) = buildJsonObject {
            require(values.validation() == null) { values.validation().orEmpty() }
            if(base != null) { put("id", identity(base.id)["id"]!!); require(base.revision >= 1); put("expectedRevision", base.revision) }
            put("values", buildJsonObject { put("title", values.title); put("body", values.body); put("category", values.category?.let(::JsonPrimitive) ?: JsonNull); put("tags", JsonArray(values.tags.map(::JsonPrimitive))) })
        }
        fun filterPayload(filter: SharedNoteFilter) = buildJsonObject {
            require(filter.collection in setOf("all", "pinned", "archive", "trash") && filter.query.length <= 1000 && filter.tags.size <= 100)
            put("collection", filter.collection); put("query", filter.query); put("category", filter.category?.let(::JsonPrimitive) ?: JsonNull); put("tags", JsonArray(filter.tags.map(::JsonPrimitive)))
        }
        fun parseNote(root: JsonObject): SharedNote {
            fun string(key: String) = root[key]!!.jsonPrimitive.also { require(it.isString) }.content
            fun delivery(key: String): NoteDelivery {
                val d = root[key] as? JsonObject ?: return NoteDelivery()
                return NoteDelivery(d["status"]?.jsonPrimitive?.content ?: "unknown", d["revision"]?.jsonPrimitive?.longOrNull,
                    d["acknowledgedRevision"]?.jsonPrimitive?.longOrNull, d["error"] != null && d["error"] != JsonNull)
            }
            val id = string("id"); identity(id)
            val revision = root["revision"]!!.jsonPrimitive.long.also { require(it >= 1) }
            val values = SharedNoteValues(string("title"), string("body"), root["category"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content,
                root["tags"]!!.jsonArray.map { it.jsonPrimitive.content })
            require(values.validation() == null)
            return SharedNote(id, revision, values, root["pinned"]!!.jsonPrimitive.boolean, root["archived"]!!.jsonPrimitive.boolean,
                root["trashed"]!!.jsonPrimitive.boolean, root["updatedAt"]!!.jsonPrimitive.long, delivery("backup"), delivery("memory"))
        }
        private fun <T> decode(result: Outcome<JsonElement>, block: (JsonElement) -> T): Outcome<T> = when(result) {
            is Outcome.Success -> try { Outcome.Success(block(result.value)) } catch (_: Exception) { Outcome.Failure(AppError("notes", "decode", "SCHEMA", "The backend returned an incompatible Notes response. Your saved draft and cache are retained.")) }
            is Outcome.Failure -> result
            is Outcome.Unsupported -> result
        }
    }
}
