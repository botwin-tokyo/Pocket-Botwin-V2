package com.pocketbotwin.core.platform

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable enum class OwnNoticeKind { REMINDER, REPLY, APPROVAL }
@Serializable enum class OwnNoticeRoute { HOME, CALENDAR_EVENT, NOTE, TASK_LIST, PHONE_APPROVAL }
@Serializable data class OwnNotice(val id: String, val kind: OwnNoticeKind, val title: String, val body: String,
    val route: OwnNoticeRoute = OwnNoticeRoute.HOME, val recordId: String? = null)
@Serializable data class OwnReminder(val notice: OwnNotice, val dueAtEpochMillis: Long, val expiresAtEpochMillis: Long,
    val deliveredAtEpochMillis: Long? = null, val cancelled: Boolean = false)
sealed interface ReminderPlan {
    data class Schedule(val triggerAtEpochMillis: Long, val windowMillis: Long) : ReminderPlan
    data object PermissionRequired : ReminderPlan
    data object Expired : ReminderPlan
    data object Finished : ReminderPlan
}
object OwnReminderPlanner {
    const val WINDOW_MILLIS = 600_000L
    const val MAX_REMINDERS = 1_000
    fun valid(notice: OwnNotice): Boolean = notice.id.isNotBlank() && notice.id.length <= 200 && notice.id.none(Char::isISOControl) &&
        notice.title.isNotBlank() && notice.title.length <= 200 && notice.body.length <= 2_000 &&
        (notice.recordId == null || notice.recordId.isNotBlank() && notice.recordId.length <= 200 && notice.recordId.none(Char::isISOControl)) &&
        (notice.route == OwnNoticeRoute.HOME || notice.recordId != null)
    fun plan(reminder: OwnReminder, now: Long, notificationsAllowed: Boolean): ReminderPlan {
        require(valid(reminder.notice) && reminder.notice.kind == OwnNoticeKind.REMINDER)
        require(reminder.dueAtEpochMillis >= 0 && reminder.expiresAtEpochMillis > reminder.dueAtEpochMillis &&
            reminder.expiresAtEpochMillis - reminder.dueAtEpochMillis <= 86_400_000L)
        if (reminder.cancelled || reminder.deliveredAtEpochMillis != null) return ReminderPlan.Finished
        if (now >= reminder.expiresAtEpochMillis) return ReminderPlan.Expired
        if (!notificationsAllowed) return ReminderPlan.PermissionRequired
        return ReminderPlan.Schedule(maxOf(reminder.dueAtEpochMillis, now + 1_000L), WINDOW_MILLIS)
    }
    /** Epoch-based timed events remain fixed across timezone changes; all-day callers supply chosen local time. */
    fun forTimedEvent(eventId: String, title: String, startEpochMillis: Long, minutesBefore: Int): OwnReminder {
        require(minutesBefore in 0..525_600)
        val due = Math.subtractExact(startEpochMillis, minutesBefore.toLong() * 60_000L)
        return OwnReminder(OwnNotice("calendar:$eventId", OwnNoticeKind.REMINDER, title, "Open your calendar to review this event", OwnNoticeRoute.CALENDAR_EVENT, eventId),
            due, Math.addExact(due, 86_400_000L))
    }
}

/** Private, bounded durable schedule; no notification content is placed in an alarm Intent. */
class FileOwnReminderStore(private val file: File) {
    private val lock = locks.getOrPut(file.canonicalPath) { Any() }
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    fun all(): List<OwnReminder> = synchronized(lock) { read() }
    fun get(id: String): OwnReminder? = all().singleOrNull { it.notice.id == id }
    fun put(reminder: OwnReminder) = synchronized(lock) {
        OwnReminderPlanner.plan(reminder, 0, false)
        val values = read().filterNot { it.notice.id == reminder.notice.id } + reminder
        require(values.size <= OwnReminderPlanner.MAX_REMINDERS)
        write(values)
    }
    fun remove(id: String) = synchronized(lock) { write(read().filterNot { it.notice.id == id }) }
    private fun read(): List<OwnReminder> {
        if (!file.exists()) return emptyList()
        require(file.length() <= 4_000_000)
        return json.decodeFromString<List<OwnReminder>>(file.readText()).also { rows ->
            require(rows.size <= OwnReminderPlanner.MAX_REMINDERS && rows.map { it.notice.id }.distinct().size == rows.size)
            rows.forEach { OwnReminderPlanner.plan(it, 0, false) }
        }
    }
    private fun write(values: List<OwnReminder>) {
        val parent = requireNotNull(file.parentFile); check(parent.isDirectory || parent.mkdirs())
        val bytes = json.encodeToString(values).toByteArray(); require(bytes.size <= 4_000_000)
        val temp = File.createTempFile("reminders-", ".pending", parent)
        try { FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }; Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
        finally { temp.delete() }
    }
    private companion object { val locks = ConcurrentHashMap<String, Any>() }
}
internal fun noticeDigest(id: String): String = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }
