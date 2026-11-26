package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable data class SharedContactValues(
    val displayName: String = "", val altName: String = "", val subtitle: String = "",
    val twitter: String = "", val phone: String = "", val email: String = "",
    val postalAddress: String = "", val notes: String = "",
    val eth: String = "", val btc: String = "", val sol: String = "", val portrait: JsonObject? = null,
) {
    fun validation(): String? = when {
        displayName.isBlank() -> "Enter a display name"
        listOf(displayName, altName, subtitle).any { it.length > 200 } -> "Names and subtitle must be at most 200 characters"
        twitter.length > 300 || phone.length > 100 || email.length > 320 || postalAddress.length > 2000 || notes.length > 20000 -> "A contact field exceeds its allowed length"
        listOf(eth, btc, sol).any { it.length > 256 } -> "Wallet addresses must be at most 256 characters"
        else -> null
    }
}
@Serializable data class SharedContact(val id: String, val revision: Long, val values: SharedContactValues, val updatedAt: String)
@Serializable data class SharedContactRow(val id: String, val revision: Long, val displayName: String,
    val altName: String = "", val subtitle: String = "", val search: List<String> = emptyList(), val portrait: JsonObject? = null)
@Serializable data class SharedContactCatalog(val contacts: List<SharedContactRow>, val revision: Long)
@Serializable data class SharedContactDraft(val identity: String, val base: SharedContact? = null, val values: SharedContactValues = base?.values ?: SharedContactValues())
@Serializable data class ContactWrite(val key: String, val operation: String, val payload: JsonObject,
    val draftIdentity: String? = null, val state: String = "prepared")
