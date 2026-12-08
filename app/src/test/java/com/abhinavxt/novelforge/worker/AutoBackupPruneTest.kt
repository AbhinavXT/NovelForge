package com.abhinavxt.novelforge.worker

import org.junit.Assert.assertEquals
import org.junit.Test

class AutoBackupPruneTest {
    private fun auto(ts: String) = "novel_forge_auto_$ts.json"

    @Test fun keepsNewestN() {
        val names = listOf(auto("2026-01-01_000000"), auto("2026-01-03_000000"), auto("2026-01-02_000000"))
        assertEquals(listOf(auto("2026-01-01_000000")), autoBackupsToDelete(names, 2))
    }

    @Test fun ignoresManualAndOtherFiles() {
        val names = listOf(
            "novel_forge_backup_2020-01-01_000000.json",
            "notes.txt",
            auto("2026-01-01_000000"),
            auto("2026-01-02_000000"),
        )
        assertEquals(listOf(auto("2026-01-01_000000")), autoBackupsToDelete(names, 1))
    }

    @Test fun nothingToDeleteUnderLimit() {
        assertEquals(emptyList<String>(), autoBackupsToDelete(listOf(auto("2026-01-01_000000")), 5))
    }
}
