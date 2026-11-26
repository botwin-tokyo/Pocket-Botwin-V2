package com.pocketbotwin.core.platform

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/** Uses only the temporary read grant of the selected contact; never queries the whole address book. */
object SelectedContactReader {
    suspend fun readSelected(context: Context, uri: Uri): Outcome<Contact> = withContext(Dispatchers.IO) {
        try {
            if (uri.scheme != "content" || uri.authority != ContactsContract.AUTHORITY || uri.pathSegments.firstOrNull() != "contacts" || uri.pathSegments.size < 2)
                return@withContext Outcome.Unsupported("Choose a contact using the Android contact picker.")
            var name = ""
            var lookup = ""
            val resolver = context.contentResolver
            resolver.query(uri, arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY, ContactsContract.Contacts.LOOKUP_KEY), null, null, null)?.use { cursor ->
                if (cursor.count != 1 || !cursor.moveToFirst()) return@withContext Outcome.Unsupported("Choose one contact to review.")
                name = cursor.getString(0).orEmpty().take(200)
                lookup = cursor.getString(1).orEmpty()
            } ?: return@withContext Outcome.Unsupported("The selected contact is no longer available.")
            if (lookup.isBlank()) return@withContext Outcome.Unsupported("The selected contact has no stable source identity.")
            val phones = mutableListOf<ContactField>()
            val emails = mutableListOf<ContactField>()
            var organization = ""
            val dataUri = Uri.withAppendedPath(uri, ContactsContract.Contacts.Data.CONTENT_DIRECTORY)
            resolver.query(dataUri, arrayOf(ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1, ContactsContract.Data.DATA3, ContactsContract.Data.DATA2), null, null, null)?.use { cursor ->
                var count = 0
                while (cursor.moveToNext() && count++ < 1_000) {
                    val mime = cursor.getString(0)
                    val value = cursor.getString(1).orEmpty().take(300)
                    val customLabel = cursor.getString(2).orEmpty().take(80)
                    val type=cursor.getInt(3)
                    when (mime) {
                        ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> if (phones.size < 20 && value.isNotBlank()) phones += ContactField(value, ContactsContract.CommonDataKinds.Phone.getTypeLabel(context.resources,type,customLabel).toString())
                        ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> if (emails.size < 20 && value.isNotBlank()) emails += ContactField(value, ContactsContract.CommonDataKinds.Email.getTypeLabel(context.resources,type,customLabel).toString())
                        ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> if (organization.isBlank()) organization = value
                    }
                }
            }
            Outcome.Success(Contact(RecordId(UUID.randomUUID().toString()), name.ifBlank { "Selected contact" }, phones.distinct(), emails.distinct(), organization,
                sourceLinks = listOf(ContactSourceLink("android_contacts", lookup, System.currentTimeMillis()))))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: SecurityException) { Outcome.Failure(AppError("contacts", "selected_import", "SELECTION_PERMISSION_DENIED", "Access to the selected contact was denied or revoked. Choose it again, or create a local contact manually.")) }
        catch (_: Exception) { Outcome.Failure(AppError("contacts", "selected_import", "SELECTED_CONTACT_UNAVAILABLE", "The selected contact could not be read. Local contacts and text chat are still available.")) }
    }
}
