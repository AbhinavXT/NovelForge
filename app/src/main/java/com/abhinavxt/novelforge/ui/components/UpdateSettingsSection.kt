package com.abhinavxt.novelforge.ui.components

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.CategoryEntity
import com.abhinavxt.novelforge.worker.UPDATE_INTERVAL_HOURS
import com.abhinavxt.novelforge.worker.UpdateCheckerWorker as W
import com.abhinavxt.novelforge.worker.intervalLabel

/** Opens the Failed updates screen; provided by the navigation host. */
val LocalOpenUpdateErrors = androidx.compose.runtime.staticCompositionLocalOf<(() -> Unit)?> { null }

/** The "Chapter Updates" block of Settings: checking, smart update, auto-download and its limits. */
@Composable
fun UpdateSettingsSection(onOpenAudioExports: (() -> Unit)? = null) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(W.PREFS_NAME, Context.MODE_PRIVATE) }
    var enabled by remember { mutableStateOf(prefs.getBoolean(W.PREF_ENABLED, false)) }
    var autoDownload by remember { mutableStateOf(prefs.getBoolean(W.PREF_AUTO_DOWNLOAD, false)) }
    var skipCompleted by remember { mutableStateOf(prefs.getBoolean(W.PREF_SKIP_COMPLETED, true)) }
    var smart by remember { mutableStateOf(prefs.getBoolean(W.PREF_SMART_UPDATE, false)) }
    var wifiOnly by remember { mutableStateOf(prefs.getBoolean(W.PREF_WIFI_ONLY, false)) }
    var chargingOnly by remember { mutableStateOf(prefs.getBoolean(W.PREF_CHARGING_ONLY, false)) }
    var skipNotStarted by remember { mutableStateOf(prefs.getBoolean(W.PREF_SKIP_NOT_STARTED, false)) }
    var skipUnread by remember { mutableStateOf(prefs.getBoolean(W.PREF_SKIP_UNREAD, false)) }
    var interval by remember { mutableStateOf(prefs.getLong(W.PREF_INTERVAL_HOURS, 12)) }
    var include by remember { mutableStateOf(prefs.getStringSet(W.PREF_AUTO_DL_INCLUDE, emptySet()).orEmpty()) }
    var exclude by remember { mutableStateOf(prefs.getStringSet(W.PREF_AUTO_DL_EXCLUDE, emptySet()).orEmpty()) }
    var maxPerTitle by remember { mutableStateOf(prefs.getInt(W.PREF_AUTO_DL_MAX, 0)) }
    var unreadLimit by remember { mutableStateOf(prefs.getInt(W.PREF_AUTO_DL_UNREAD_LIMIT, 0)) }
    var categories by remember { mutableStateOf<List<CategoryEntity>>(emptyList()) }
    var picker by remember { mutableStateOf<String?>(null) } // "include" or "exclude"

    LaunchedEffect(Unit) {
        categories = AppDatabase.getDatabase(context).categoryDao().getAllCategoriesOnce()
            .sortedBy { it.name.lowercase() }
    }

    Text("Chapter Updates", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))

    val openErrors = LocalOpenUpdateErrors.current
    val failed by remember { AppDatabase.getDatabase(context).updateErrorDao().observeAll() }
        .collectAsState(initial = emptyList())
    if (openErrors != null && failed.isNotEmpty()) {
        TextButton(onClick = openErrors) { Text("Failed updates (${failed.size})") }
    }

    SwitchRow(
        "Check for new chapters", "Periodically check library novels for updates", enabled
    ) {
        enabled = it
        prefs.edit().putBoolean(W.PREF_ENABLED, it).apply()
        W.schedule(context, it, interval)
    }

    if (onOpenAudioExports != null) {
        androidx.compose.material3.ListItem(
            headlineContent = { Text(androidx.compose.ui.res.stringResource(com.abhinavxt.novelforge.R.string.settings_audiobook_pointer)) },
            supportingContent = { Text(androidx.compose.ui.res.stringResource(com.abhinavxt.novelforge.R.string.settings_audiobook_pointer_sub)) },
            colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            modifier = Modifier.clickable(onClick = onOpenAudioExports)
        )
    }

    if (!enabled) return

    Spacer(Modifier.height(8.dp))
    Text("Check every", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(4.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        UPDATE_INTERVAL_HOURS.forEach { hours ->
            FilterChip(
                selected = interval == hours,
                onClick = {
                    interval = hours
                    prefs.edit().putLong(W.PREF_INTERVAL_HOURS, hours).apply()
                    W.schedule(context, true, hours)
                },
                label = { Text(intervalLabel(hours)) }
            )
        }
    }

    Spacer(Modifier.height(8.dp))
    SwitchRow("Skip completed series", "Don't check titles the source marks Completed", skipCompleted) {
        skipCompleted = it
        prefs.edit().putBoolean(W.PREF_SKIP_COMPLETED, it).apply()
    }
    SwitchRow("Skip titles not started", "Don't check titles you have not opened yet", skipNotStarted) {
        skipNotStarted = it
        prefs.edit().putBoolean(W.PREF_SKIP_NOT_STARTED, it).apply()
    }
    SwitchRow("Skip titles with unread chapters", "Don't check titles you are behind on", skipUnread) {
        skipUnread = it
        prefs.edit().putBoolean(W.PREF_SKIP_UNREAD, it).apply()
    }
    SwitchRow("Only on Wi-Fi", "Wait for an unmetered connection (Check Now ignores this)", wifiOnly) {
        wifiOnly = it
        prefs.edit().putBoolean(W.PREF_WIFI_ONLY, it).apply()
        W.schedule(context, true, interval)
    }
    SwitchRow("Only while charging", "Wait until the device is charging (Check Now ignores this)", chargingOnly) {
        chargingOnly = it
        prefs.edit().putBoolean(W.PREF_CHARGING_ONLY, it).apply()
        W.schedule(context, true, interval)
    }
    SwitchRow(
        "Smart update", "Skips titles that are not expected to have a new chapter yet", smart
    ) {
        smart = it
        prefs.edit().putBoolean(W.PREF_SMART_UPDATE, it).apply()
    }

    Spacer(Modifier.height(8.dp))
    SwitchRow("Auto-download new chapters", "Download chapters automatically when found", autoDownload) {
        autoDownload = it
        prefs.edit().putBoolean(W.PREF_AUTO_DOWNLOAD, it).apply()
    }

    if (autoDownload) {
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { picker = "include" }) { Text(categoryLabel("Include", include, categories)) }
            OutlinedButton(onClick = { picker = "exclude" }) { Text(categoryLabel("Exclude", exclude, categories)) }
        }
        Spacer(Modifier.height(8.dp))
        ChipRow("Download at most", listOf(1, 2, 3, 5, 10, 0), maxPerTitle, { if (it == 0) "All" else "$it" }) {
            maxPerTitle = it
            prefs.edit().putInt(W.PREF_AUTO_DL_MAX, it).apply()
        }
        Spacer(Modifier.height(8.dp))
        ChipRow("Only if unread is at most", listOf(1, 3, 5, 10, 0), unreadLimit, { if (it == 0) "Off" else "$it" }) {
            unreadLimit = it
            prefs.edit().putInt(W.PREF_AUTO_DL_UNREAD_LIMIT, it).apply()
        }
    }

    Spacer(Modifier.height(8.dp))
    OutlinedButton(onClick = { W.runNow(context) }) { Text("Check Now") }

    picker?.let { which ->
        val current = if (which == "include") include else exclude
        CategoryPickerDialog(
            title = if (which == "include") "Include categories" else "Exclude categories",
            hint = if (which == "include") "Leave empty to include every title, including uncategorized ones." else "Excluded categories win over included ones.",
            categories = categories,
            selected = current,
            onDismiss = { picker = null },
            onConfirm = { chosen ->
                if (which == "include") {
                    include = chosen
                    prefs.edit().putStringSet(W.PREF_AUTO_DL_INCLUDE, chosen).apply()
                } else {
                    exclude = chosen
                    prefs.edit().putStringSet(W.PREF_AUTO_DL_EXCLUDE, chosen).apply()
                }
                picker = null
            }
        )
    }
}

private fun categoryLabel(name: String, ids: Set<String>, categories: List<CategoryEntity>): String {
    val count = categories.count { it.id.toString() in ids }
    return if (count == 0) "$name: all" else "$name: $count"
}

@Composable
private fun SwitchRow(title: String, summary: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ChipRow(label: String, options: List<Int>, selected: Int, text: (Int) -> String, onPick: (Int) -> Unit) {
    Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o ->
            FilterChip(selected = selected == o, onClick = { onPick(o) }, label = { Text(text(o)) })
        }
    }
}

@Composable
private fun CategoryPickerDialog(
    title: String,
    hint: String,
    categories: List<CategoryEntity>,
    selected: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit
) {
    var chosen by remember { mutableStateOf(selected) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (categories.isEmpty()) Text("No categories yet.", Modifier.padding(top = 8.dp))
                categories.forEach { c ->
                    val id = c.id.toString()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = id in chosen,
                            onCheckedChange = { chosen = if (it) chosen + id else chosen - id }
                        )
                        Text(c.name)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(chosen) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
