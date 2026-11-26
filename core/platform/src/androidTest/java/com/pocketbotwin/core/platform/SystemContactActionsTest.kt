package com.pocketbotwin.core.platform

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SystemContactActionsTest {
    private class RecordingContext(context: Context) : ContextWrapper(context) {
        var launched: Intent? = null
        override fun startActivity(intent: Intent) { launched = intent }
    }
    @Test fun selectedNumberOpensDialerWithoutCalling() {
        val context = RecordingContext(ApplicationProvider.getApplicationContext())
        assertEquals(PlatformActionResult.OpenedSystemUi, SystemContactActions.dial(context, "+1 202 555 0100"))
        assertEquals(Intent.ACTION_DIAL, context.launched?.action)
        assertEquals("tel", context.launched?.data?.scheme)
        assertEquals("+1 202 555 0100", context.launched?.data?.schemeSpecificPart)
    }
    @Test fun selectedEmailOpensComposerWithoutSending() {
        val context = RecordingContext(ApplicationProvider.getApplicationContext())
        assertEquals(PlatformActionResult.OpenedSystemUi, SystemContactActions.composeEmail(context, "person@example.com"))
        assertEquals(Intent.ACTION_SENDTO, context.launched?.action)
        assertEquals("mailto", context.launched?.data?.scheme)
        assertNull(context.launched?.extras)
    }
    @Test fun injectedRecipientOrHeaderIsRejectedBeforeOpening() {
        val context = RecordingContext(ApplicationProvider.getApplicationContext())
        assertTrue(SystemContactActions.composeEmail(context, "person@example.com?bcc=other@example.com") is PlatformActionResult.Unavailable)
        assertTrue(SystemContactActions.composeEmail(context, "person@example.com\nBcc:other@example.com") is PlatformActionResult.Unavailable)
        assertTrue(SystemContactActions.dial(context, "123\n456") is PlatformActionResult.Unavailable)
        assertNull(context.launched)
    }
}
