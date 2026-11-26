package com.pocketbotwin.core.platform

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

sealed interface PlatformActionResult {
    data object OpenedSystemUi : PlatformActionResult
    data class Unavailable(val reason: String) : PlatformActionResult
}

/** Only a user-selected address reaches system UI. This helper never calls or sends automatically. */
object SystemContactActions {
    fun dial(context: Context, phone: String): PlatformActionResult {
        val number = phone.trim()
        if (number.length !in 1..100 || number.any { it.isISOControl() } || number.none { it.isDigit() })
            return PlatformActionResult.Unavailable("Select a valid phone number first.")
        return open(context, Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
    }
    fun composeEmail(context: Context, email: String): PlatformActionResult {
        val address = email.trim()
        if (address.length !in 3..254 || address.count { it == '@' } != 1 || address.any { it.isWhitespace() || it.isISOControl() } ||
            address.any { it in "?&#,;" }) return PlatformActionResult.Unavailable("Select one valid email address first.")
        return open(context, Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", address, null)))
    }
    private fun open(context: Context, intent: Intent): PlatformActionResult = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        PlatformActionResult.OpenedSystemUi
    } catch (_: ActivityNotFoundException) { PlatformActionResult.Unavailable("No compatible system app is installed.") }
    catch (_: SecurityException) { PlatformActionResult.Unavailable("The system app could not be opened. You can copy the selected value instead.") }
}
