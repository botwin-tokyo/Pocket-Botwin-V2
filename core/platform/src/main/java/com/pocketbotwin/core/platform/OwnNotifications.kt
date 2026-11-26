package com.pocketbotwin.core.platform

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

sealed interface OwnNoticeResult {
    data object Posted : OwnNoticeResult
    data object ScheduledInexactly : OwnNoticeResult
    data object PermissionRequired : OwnNoticeResult
    data object AlreadyFinished : OwnNoticeResult
    data class Unavailable(val reason: String) : OwnNoticeResult
}

/** Only app-owned notifications. Does not request permissions, read other apps, or approve actions. */
class OwnNotificationCenter(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    fun permissionGranted(): Boolean = (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) && manager.areNotificationsEnabled()
    fun allowed(kind: OwnNoticeKind): Boolean = permissionGranted() && manager.getNotificationChannel(channelId(kind))?.importance != NotificationManager.IMPORTANCE_NONE
    fun createChannels() {
        OwnNoticeKind.entries.forEach { kind -> manager.createNotificationChannel(NotificationChannel(channelId(kind), when (kind) {
            OwnNoticeKind.REMINDER -> "Local reminders"; OwnNoticeKind.REPLY -> "Assistant replies"; OwnNoticeKind.APPROVAL -> "Action reviews"
        }, NotificationManager.IMPORTANCE_DEFAULT).apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE; setShowBadge(true) }) }
    }
    fun post(notice: OwnNotice): OwnNoticeResult {
        if (!OwnReminderPlanner.valid(notice)) return OwnNoticeResult.Unavailable("This notification has invalid display or route data")
        createChannels()
        if (!allowed(notice.kind)) return OwnNoticeResult.PermissionRequired
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: return OwnNoticeResult.Unavailable("Open the app to view this update")
        // The app validates these opaque IDs again when routing. There is no broadcast/service trampoline.
        launch.data = Uri.parse("pocketbotwin://notice/${noticeDigest(notice.id)}")
        launch.putExtra(EXTRA_ROUTE, notice.route.name); launch.putExtra(EXTRA_RECORD_ID, notice.recordId)
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val contentIntent = PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val public = Notification.Builder(context, channelId(notice.kind)).setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Pocket Botwin").setContentText("Open the app to view an update").setVisibility(Notification.VISIBILITY_PUBLIC).build()
        val notification = Notification.Builder(context, channelId(notice.kind)).setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(notice.title).setContentText(notice.body).setStyle(Notification.BigTextStyle().bigText(notice.body))
            .setContentIntent(contentIntent).setAutoCancel(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public).setCategory(if (notice.kind == OwnNoticeKind.REMINDER) Notification.CATEGORY_REMINDER else Notification.CATEGORY_STATUS).build()
        // Keep the action-time check explicit for Android lint and a permission revoked after preview.
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            return OwnNoticeResult.PermissionRequired
        return try { manager.notify(noticeDigest(notice.id), 1, notification); OwnNoticeResult.Posted }
        catch (_: SecurityException) { OwnNoticeResult.PermissionRequired }
    }
    fun cancel(id: String) { manager.cancel(noticeDigest(id), 1) }
    companion object {
        const val EXTRA_ROUTE = "com.pocketbotwin.notice.ROUTE"
        const val EXTRA_RECORD_ID = "com.pocketbotwin.notice.RECORD_ID"
        private fun channelId(kind: OwnNoticeKind) = "pocket_${kind.name.lowercase()}_v1"
    }
}

/** One-shot inexact windows. No exact-alarm access, repeating worker, socket or background sensor. */
class OwnReminderScheduler(private val context: Context, private val now: () -> Long = System::currentTimeMillis) {
    private val file = File(context.noBackupFilesDir, "own-notifications/reminders.json")
    private val lock = locks.getOrPut(file.absolutePath) { Any() }
    private val store = FileOwnReminderStore(file)
    private val center = OwnNotificationCenter(context)
    private val alarms = context.getSystemService(AlarmManager::class.java)
    fun schedule(reminder: OwnReminder): OwnNoticeResult = safely {
        synchronized(lock) { store.put(reminder); apply(reminder) }
    }
    fun cancel(id: String): OwnNoticeResult = safely {
        synchronized(lock) { alarms.cancel(alarmIntent(id)); center.cancel(id); store.get(id)?.let { store.put(it.copy(cancelled = true)) }; OwnNoticeResult.AlreadyFinished }
    }
    fun rehydrate(): List<OwnNoticeResult> = synchronized(lock) {
        try { store.all().map { reminder -> apply(reminder) } }
        catch (_: Exception) { listOf(OwnNoticeResult.Unavailable("Saved reminders could not be read. Open the app to review local storage")) }
    }
    internal fun deliver(id: String): OwnNoticeResult = safely {
        synchronized(lock) {
            val reminder = store.get(id) ?: return@synchronized OwnNoticeResult.AlreadyFinished
            val current = now()
            if (reminder.cancelled || reminder.deliveredAtEpochMillis != null || current >= reminder.expiresAtEpochMillis) return@synchronized OwnNoticeResult.AlreadyFinished
            if (current < reminder.dueAtEpochMillis) return@synchronized apply(reminder)
            when (val posted = center.post(reminder.notice)) {
                OwnNoticeResult.Posted -> { store.put(reminder.copy(deliveredAtEpochMillis = current)); posted }
                else -> posted
            }
        }
    }
    private fun apply(reminder: OwnReminder): OwnNoticeResult {
        center.createChannels()
        return when (val plan = OwnReminderPlanner.plan(reminder, now(), center.allowed(OwnNoticeKind.REMINDER))) {
            is ReminderPlan.Schedule -> {
                alarms.setWindow(AlarmManager.RTC_WAKEUP, plan.triggerAtEpochMillis, plan.windowMillis, alarmIntent(reminder.notice.id))
                OwnNoticeResult.ScheduledInexactly
            }
            ReminderPlan.PermissionRequired -> { alarms.cancel(alarmIntent(reminder.notice.id)); OwnNoticeResult.PermissionRequired }
            ReminderPlan.Expired, ReminderPlan.Finished -> { alarms.cancel(alarmIntent(reminder.notice.id)); OwnNoticeResult.AlreadyFinished }
        }
    }
    private fun alarmIntent(id: String): PendingIntent {
        val intent = Intent(context, OwnReminderReceiver::class.java).setAction(ACTION_DELIVER)
            .setData(Uri.parse("pocketbotwin://reminder/${noticeDigest(id)}")).putExtra(EXTRA_ID, id)
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
    private fun safely(block: () -> OwnNoticeResult) = try { block() }
        catch (_: SecurityException) { OwnNoticeResult.PermissionRequired }
        catch (_: Exception) { OwnNoticeResult.Unavailable("The local reminder could not be saved or scheduled. Open the app to review it") }
    companion object {
        internal const val ACTION_DELIVER = "com.pocketbotwin.OWN_REMINDER"
        internal const val EXTRA_ID = "reminder_id"
        private val locks = ConcurrentHashMap<String, Any>()
    }
}

class OwnReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != OwnReminderScheduler.ACTION_DELIVER) return
        val id = intent.getStringExtra(OwnReminderScheduler.EXTRA_ID)?.takeIf { it.isNotBlank() && it.length <= 200 } ?: return
        val pending = goAsync(); val executor = Executors.newSingleThreadExecutor()
        executor.execute { try { OwnReminderScheduler(context.applicationContext).deliver(id) } finally { pending.finish(); executor.shutdown() } }
    }
}
class OwnReminderRehydrateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val pending = goAsync(); val executor = Executors.newSingleThreadExecutor()
        executor.execute { try { OwnReminderScheduler(context.applicationContext).rehydrate() } finally { pending.finish(); executor.shutdown() } }
    }
}
