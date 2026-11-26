package com.pocketbotwin.core.model

import java.net.IDN
import java.net.URI
import java.time.DateTimeException
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.regex.Pattern

sealed interface ValidationResult<out T> {
    data class Valid<T>(val value: T) : ValidationResult<T>
    data class Invalid(val issues: List<ValidationIssue>) : ValidationResult<Nothing>
}
data class ValidationIssue(val field: String, val code: String, val message: String)
fun <T> ValidationResult<T>.valueOrNull(): T? = (this as? ValidationResult.Valid)?.value
private fun invalid(field: String, code: String, message: String) = ValidationResult.Invalid(listOf(ValidationIssue(field, code, message)))

object AssistantNameValidator {
    // Java 17 \X implements extended grapheme clusters, including emoji ZWJ sequences.
    private val graphemes = Pattern.compile("\\X")
    fun graphemeCount(input: String): Int { val matcher = graphemes.matcher(input); var n = 0; while (matcher.find()) n++; return n }
    fun validate(input: String): ValidationResult<String> {
        if (input.length > 4096) return invalid("displayName", "TOO_LARGE", "Name is too large")
        if (input.codePoints().anyMatch { Character.isISOControl(it) || it == 0x2028 || it == 0x2029 || it in 0xd800..0xdfff || (Character.getType(it) == Character.FORMAT.toInt() && it !in setOf(0x200c, 0x200d) && it !in 0xe0020..0xe007f) })
            return invalid("displayName", "CONTROL_CHARACTER", "Name cannot contain line breaks or control characters")
        val normalized = input.trim { it.isWhitespace() || Character.isSpaceChar(it) }
        val count = graphemeCount(normalized)
        if (count !in 1..40) return invalid("displayName", "LENGTH", "Use between 1 and 40 characters")
        if (normalized.length > 4096) return invalid("displayName", "TOO_LARGE", "Name is too large")
        if (normalized.codePoints().allMatch { Character.getType(it) == Character.FORMAT.toInt() || Character.getType(it) == Character.NON_SPACING_MARK.toInt() })
            return invalid("displayName", "INVISIBLE", "Name must contain visible text")
        return ValidationResult.Valid(normalized)
    }
}

/** Release policy: TLS only; no inline credentials, query, fragment or encoded path ambiguity. */
object EndpointPolicy {
    fun validate(input: String, remoteProfile: String? = null): ValidationResult<EndpointIdentity> {
        if (input != input.trim() || input.any { it.isWhitespace() || it.isISOControl() }) return invalid("endpoint", "INVALID_URL", "Enter a valid HTTPS endpoint")
        val uri = try { URI(input) } catch (_: Exception) { return invalid("endpoint", "INVALID_URL", "Enter a valid HTTPS endpoint") }
        if (!uri.scheme.equals("https", true)) return invalid("endpoint", "HTTPS_REQUIRED", "HTTPS is required")
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return invalid("endpoint", "UNSAFE_COMPONENT", "Endpoint cannot include credentials, query or fragment")
        val host = uri.host ?: return invalid("endpoint", "HOST_REQUIRED", "Enter a valid host")
        if (uri.port !in -1..65535 || uri.port == 0) return invalid("endpoint", "INVALID_PORT", "Enter a valid port")
        val path = uri.rawPath.orEmpty().ifEmpty { "/" }
        if (path.contains('%') || path.contains('\\') || path.split('/').any { it == "." || it == ".." } || path.contains("//"))
            return invalid("endpoint", "AMBIGUOUS_PATH", "Endpoint path must be unambiguous")
        val canonicalHost = try { if (host.startsWith("[")) host.lowercase(Locale.ROOT) else IDN.toASCII(host).lowercase(Locale.ROOT) } catch (_: IllegalArgumentException) { return invalid("endpoint", "INVALID_HOST", "Enter a valid host") }
        val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
        return ValidationResult.Valid(EndpointIdentity("https://$canonicalHost$port", path.trimEnd('/').ifEmpty { "/" }, remoteProfile))
    }
}

object RecordValidators {
    fun title(input: String): ValidationResult<String> {
        val value = input.trim()
        return when {
            value.isEmpty() -> invalid("title", "REQUIRED", "Enter a title")
            value.length > 500 -> invalid("title", "TOO_LONG", "Title must be at most 500 characters")
            value.any { it.isISOControl() } -> invalid("title", "CONTROL_CHARACTER", "Title cannot contain control characters")
            else -> ValidationResult.Valid(value)
        }
    }
    fun note(note: Note): ValidationResult<Note> = when {
        title(note.title) is ValidationResult.Invalid -> invalid("title", "INVALID", "Enter a valid note title")
        note.body.length > ContractLimits.MAX_NOTE_CHARACTERS -> invalid("body", "TOO_LARGE", "Note is too large")
        note.provenance.size > 100 || note.provenance.any { it.source.isBlank() || it.source.length > 200 || it.source.any(Char::isISOControl) || (it.sourceId?.length ?: 0)>1000 || (it.capturedAtEpochMillis ?: 0)<0 } -> invalid("provenance", "INVALID", "Check the selected source references")
        note.createdAtEpochMillis < 0 || note.updatedAtEpochMillis < 0 -> invalid("time", "INVALID", "Record timestamps cannot be negative")
        note.revision < 0 -> invalid("revision", "INVALID", "Revision cannot be negative")
        else -> ValidationResult.Valid(note.copy(title = note.title.trim()))
    }
    fun event(event: CalendarEvent): ValidationResult<CalendarEvent> {
        if (title(event.title) is ValidationResult.Invalid) return invalid("title", "INVALID", "Enter a valid event title")
        if(event.revision<0 || event.createdAtEpochMillis<0 || event.updatedAtEpochMillis<0 || event.notes.length>100_000 || event.location.length>2_000 || event.reminderMinutesBefore?.let { it !in 0..525600 }==true)
            return invalid("event", "INVALID", "Check event fields and reminder limits")
        when (val schedule = event.schedule) {
            is EventSchedule.Timed -> {
                if (schedule.endEpochMillis <= schedule.startEpochMillis) return invalid("end", "BEFORE_START", "End must be after start")
                try { ZoneId.of(schedule.timeZoneId) } catch (_: DateTimeException) { return invalid("timeZone", "INVALID", "Choose a valid time zone") }
            }
            is EventSchedule.AllDay -> {
                try { if (!LocalDate.parse(schedule.endDateExclusive).isAfter(LocalDate.parse(schedule.startDate))) return invalid("endDate", "BEFORE_START", "End date must follow start date") }
                catch (_: DateTimeException) { return invalid("date", "INVALID", "Choose valid dates") }
            }
        }
        return ValidationResult.Valid(event.copy(title = event.title.trim()))
    }
    fun contact(contact: Contact): ValidationResult<Contact> = when {
        title(contact.displayName) is ValidationResult.Invalid -> invalid("displayName", "INVALID", "Enter a name")
        contact.revision<0 || contact.createdAtEpochMillis<0 || contact.updatedAtEpochMillis<0 -> invalid("revision", "INVALID", "Check the contact revision")
        contact.organization.length>2_000 || contact.notes.length>100_000 -> invalid("fields", "TOO_LARGE", "Contact fields exceed the supported limit")
        contact.sourceLinks.size>100 || contact.sourceLinks.distinctBy { it.provider to it.lookupKey }.size!=contact.sourceLinks.size || contact.sourceLinks.any { it.provider.isBlank() || it.provider.length>100 || it.provider.any(Char::isISOControl) || it.lookupKey.isBlank() || it.lookupKey.length>1000 || it.lookupKey.any(Char::isISOControl) || it.importedAtEpochMillis<0 } -> invalid("source", "INVALID", "Check the selected contact source links")
        (contact.phones+contact.emails).any {it.label.length>100 || it.label.any(Char::isISOControl)} -> invalid("label", "INVALID", "Check the contact field labels")
        contact.phones.size > 50 || contact.emails.size > 50 -> invalid("fields", "TOO_MANY", "Too many contact fields")
        (contact.phones + contact.emails).any { it.value.isBlank() || it.value.length > 320 || it.value.any(Char::isISOControl) } -> invalid("fields", "INVALID", "Enter valid contact fields")
        else -> ValidationResult.Valid(contact.copy(displayName = contact.displayName.trim()))
    }
    fun listItem(item: ListItem): ValidationResult<ListItem> = when {
        title(item.title) is ValidationResult.Invalid -> invalid("title", "INVALID", "Enter an item title")
        item.revision<0 || item.createdAtEpochMillis<0 || item.updatedAtEpochMillis<0 || item.notes.length>100_000 -> invalid("item", "INVALID", "Check the item fields and revision")
        item.position < 0 -> invalid("position", "INVALID", "Position cannot be negative")
        item.dueDate != null && runCatching { LocalDate.parse(item.dueDate) }.isFailure -> invalid("dueDate", "INVALID", "Choose a valid date")
        else -> ValidationResult.Valid(item.copy(title = item.title.trim()))
    }
}

object ContractLimits {
    const val MAX_MESSAGE_CHARACTERS = 100_000
    const val MAX_NOTE_CHARACTERS = 1_000_000
    const val MAX_CARD_CHARACTERS = 16_384
    const val MAX_EVENT_BYTES = 262_144
    const val MAX_ATTACHMENT_BYTES = 20L * 1024 * 1024
    const val MAX_ATTACHMENTS = 10
}
