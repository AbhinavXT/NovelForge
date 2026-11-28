package com.abhinavxt.novelforge.worker

import org.junit.Assert.assertEquals
import org.junit.Test

class ExtensionUpdateWorkerTest {
    private fun decide(p: Set<String>, n: Set<String>) = ExtensionUpdateWorker.decideNotification(p, n)

    @Test fun firstSeenIsNotified() {
        val d = decide(setOf("a@2"), emptySet())
        assertEquals(setOf("a@2"), d.toNotify)
        assertEquals(setOf("a@2"), d.newNotified)
    }

    @Test fun alreadyNotifiedIsSilent() {
        val d = decide(setOf("a@2"), setOf("a@2"))
        assertEquals(emptySet<String>(), d.toNotify)
        assertEquals(setOf("a@2"), d.newNotified)
    }

    @Test fun newVersionNotifiesAgainAndOldIsPruned() {
        val d = decide(setOf("a@3", "b@1"), setOf("a@2", "b@1"))
        assertEquals(setOf("a@3"), d.toNotify)
        assertEquals(setOf("a@3", "b@1"), d.newNotified)
    }

    @Test fun resolvedUpdatesArePruned() {
        val d = decide(emptySet(), setOf("a@2"))
        assertEquals(emptySet<String>(), d.toNotify)
        assertEquals(emptySet<String>(), d.newNotified)
    }
}
