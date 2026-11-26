package com.pocketbotwin.feature.lists.domain

import java.time.LocalDate
import java.time.format.DateTimeParseException

object ListValidation {
    fun titleError(title: String): String? = when {
        title.isBlank() -> "Add a title."
        title.trim().length > 240 -> "Keep the title within 240 characters."
        title.any(Char::isISOControl) -> "The title cannot contain line breaks or control characters."
        else -> null
    }
    fun itemError(title: String, notes: String): String? = titleError(title)
        ?: if (notes.length > 100_000) "Keep item notes within 100000 characters." else null
    fun dueDateError(value: String): String? = if (value.isBlank()) null else try {
        LocalDate.parse(value.trim()); null
    } catch (_: DateTimeParseException) { "Use a due date such as 2026-09-30, or leave it empty." }
    fun <T> move(values: List<T>, from: Int, to: Int): List<T> {
        require(from in values.indices && to in values.indices) { "Item position is no longer available." }
        return values.toMutableList().apply { add(to, removeAt(from)) }
    }
}
