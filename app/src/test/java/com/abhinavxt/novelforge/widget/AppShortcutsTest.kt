package com.abhinavxt.novelforge.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppShortcutsTest {

    @Test fun knownActionsMap() {
        assertEquals(ShortcutTarget.SEARCH, AppShortcuts.targetForAction(AppShortcuts.ACTION_OPEN_SEARCH))
        assertEquals(ShortcutTarget.LIBRARY, AppShortcuts.targetForAction(AppShortcuts.ACTION_OPEN_LIBRARY))
        assertEquals(ShortcutTarget.UPDATES, AppShortcuts.targetForAction(AppShortcuts.ACTION_OPEN_UPDATES))
    }

    @Test fun unknownActionsRejected() {
        assertNull(AppShortcuts.targetForAction(null))
        assertNull(AppShortcuts.targetForAction("android.intent.action.VIEW"))
        assertNull(AppShortcuts.targetForAction("com.abhinavxt.novelforge.action.OPEN_SETTINGS"))
    }

    @Test fun offlineBuildFallsBackToLibrary() {
        assertEquals(ShortcutTarget.LIBRARY, AppShortcuts.effectiveTarget(ShortcutTarget.SEARCH, false))
        assertEquals(ShortcutTarget.LIBRARY, AppShortcuts.effectiveTarget(ShortcutTarget.UPDATES, false))
        assertEquals(ShortcutTarget.SEARCH, AppShortcuts.effectiveTarget(ShortcutTarget.SEARCH, true))
    }

    @Test fun extraValidation() {
        assertTrue(AppShortcuts.isValidExtra("src_123"))
        assertFalse(AppShortcuts.isValidExtra(null))
        assertFalse(AppShortcuts.isValidExtra("   "))
        assertFalse(AppShortcuts.isValidExtra("a\u0000b"))
        assertFalse(AppShortcuts.isValidExtra("x".repeat(5000)))
    }

    @Test fun readerExtrasNeedAllFour() {
        assertTrue(AppShortcuts.areReaderExtrasValid("n", "u", "c", "cu"))
        assertFalse(AppShortcuts.areReaderExtrasValid("n", "u", null, "cu"))
        assertFalse(AppShortcuts.areReaderExtrasValid("n", "", "c", "cu"))
    }

    @Test fun labelClipsAndCollapsesWhitespace() {
        assertEquals("Continue: A B", AppShortcuts.continueLabel("  A \n B "))
        val l = AppShortcuts.continueLabel("x".repeat(100))
        assertEquals("Continue: ".length + 40, l.length)
        assertTrue(l.endsWith("…"))
    }
}
