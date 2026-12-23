package com.abhinavxt.novelforge.data.tts.export

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AudioBookSettingsEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AudioExportBackupTest {
    @Test
    fun bookSettingsDropFolderAndOutputs() {
        val spec = ExportSpec(output = OutputSpec(OutputKind.SAF, "content://tree/x"))
        val b = AudioExportBackup.bookSettings(AudioBookSettingsEntity("n", spec.toJson(), true, "[{}]", 7))!!
        val back = ExportSpec.fromJson(b.specJson)!!
        assertEquals(OutputKind.MEDIASTORE_MUSIC, back.output.kind)
        assertNull(back.output.treeUri)
        assertEquals(true, b.autoExport)
    }

    @Test
    fun prefsRoundTrip() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val a = ctx.getSharedPreferences("a", Context.MODE_PRIVATE)
        a.edit().putBoolean("x", true).putFloat("y", 1.5f).putString("z", "s").putLong("l", 9L).apply()
        val m = AudioExportBackup.readPrefs(a)
        val b = ctx.getSharedPreferences("b", Context.MODE_PRIVATE)
        AudioExportBackup.writePrefs(b, m)
        assertEquals(a.all, b.all)
    }

    @Test
    fun restoreFillsOnlyMissingPrefs() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val sp = ctx.getSharedPreferences("c", Context.MODE_PRIVATE)
        sp.edit().putBoolean("keep", true).apply()
        AudioExportBackup.writePrefs(sp, mapOf("keep" to "b:false", "new" to "b:true", "bad" to "i:x", "odd" to "q"))
        assertEquals(true, sp.getBoolean("keep", false))
        assertEquals(true, sp.getBoolean("new", false))
        assertEquals(false, sp.contains("bad") || sp.contains("odd"))
    }

    @Test
    fun olderBackupWithoutTheKeysParses() {
        val data = com.google.gson.Gson().fromJson("{\"version\":3}", com.abhinavxt.novelforge.data.BackupData::class.java)
        assertNull(data.audioBookSettings)
        assertNull(data.audioExportPrefs)
    }
}
