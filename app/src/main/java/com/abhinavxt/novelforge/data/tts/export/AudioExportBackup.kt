package com.abhinavxt.novelforge.data.tts.export

import android.content.SharedPreferences
import com.abhinavxt.novelforge.data.AudioBookSettingsBackup
import com.abhinavxt.novelforge.data.database.AudioBookSettingsEntity

/** Backup/restore helpers for the audiobook export settings (design §2: no folder grants, no output locations). */
object AudioExportBackup {
    /** The row without its SAF folder (grants do not survive a restore) or output list; null if the spec is unreadable. */
    fun bookSettings(e: AudioBookSettingsEntity): AudioBookSettingsBackup? {
        val spec = ExportSpec.fromJson(e.specJson) ?: return null
        val local = spec.copy(output = spec.output.copy(kind = OutputKind.MEDIASTORE_MUSIC, treeUri = null))
        return AudioBookSettingsBackup(e.novelId, local.toJson(), e.autoExport, e.updatedAt)
    }

    fun readPrefs(sp: SharedPreferences): Map<String, String> = sp.all.mapNotNull { (k, v) ->
        when (v) {
            is Boolean -> k to "b:$v"
            is Int -> k to "i:$v"
            is Long -> k to "l:$v"
            is Float -> k to "f:$v"
            is String -> k to "s:$v"
            else -> null
        }
    }.toMap()

    /** Fills only keys the device does not have yet, like per-book rows. */
    fun writePrefs(sp: SharedPreferences, values: Map<String, String>) {
        val ed = sp.edit()
        for ((k, raw) in values) {
            if (sp.contains(k)) continue
            val body = raw.drop(2)
            when (raw.take(2)) {
                "b:" -> ed.putBoolean(k, body.toBooleanStrictOrNull() ?: continue)
                "i:" -> ed.putInt(k, body.toIntOrNull() ?: continue)
                "l:" -> ed.putLong(k, body.toLongOrNull() ?: continue)
                "f:" -> ed.putFloat(k, body.toFloatOrNull() ?: continue)
                "s:" -> ed.putString(k, body)
            }
        }
        ed.apply()
    }
}
