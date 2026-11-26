package com.pocketbotwin.feature.contacts.domain

import java.util.Locale

object ContactValidation {
    fun normalizePhone(value: String): String = value.filter { it.isDigit() || it == '+' }.let {
        if (it.startsWith("00")) "+${it.drop(2)}" else it
    }
    fun normalizeEmail(value: String): String = value.trim().lowercase(Locale.ROOT)
    fun splitValues(value: String): List<String> = value.lines().map(String::trim).filter(String::isNotEmpty).distinct()
    fun error(name: String, phones: List<String>, emails: List<String>, notes: String): String? = when {
        name.isBlank() -> "Add a contact name."
        name.trim().length > 200 -> "Keep the name within 200 characters."
        name.any { it.isISOControl() } -> "The name cannot contain control characters."
        phones.size > 20 || emails.size > 20 -> "A contact can hold up to 20 phone numbers and 20 email addresses."
        phones.any { it.length > 100 || normalizePhone(it).count(Char::isDigit) < 3 || it.any(Char::isISOControl) } -> "Check each phone number."
        emails.any { it.length > 254 || !it.matches(Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) } -> "Check each email address."
        notes.length > 100_000 -> "Keep contact notes within 100,000 characters."
        else -> null
    }
    /** A matching number or address is a review candidate, never an automatic merge. */
    fun hasCandidateMatch(phones: List<String>, emails: List<String>, otherPhones: List<String>, otherEmails: List<String>): Boolean {
        val phoneKeys = phones.map(::normalizePhone).filter(String::isNotEmpty).toSet()
        val emailKeys = emails.map(::normalizeEmail).filter(String::isNotEmpty).toSet()
        return otherPhones.any { normalizePhone(it) in phoneKeys } || otherEmails.any { normalizeEmail(it) in emailKeys }
    }
}
