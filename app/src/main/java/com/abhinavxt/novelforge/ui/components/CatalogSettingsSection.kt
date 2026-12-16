package com.abhinavxt.novelforge.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.catalog.Catalogs

/** Settings -> Public catalogs. Off by default; with it off the app never contacts AniList or MangaUpdates. */
@Composable
fun CatalogSettingsSection() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(Catalogs.prefs(context).enabled) }
    var cleared by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Public catalogs (AniList, MangaUpdates)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                Text(
                    "Charts and alternative titles. Only the chart you pick or the one title you ask about is sent, " +
                        "with no account and nothing about your library. Off by default.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = enabled, onCheckedChange = {
                enabled = it
                cleared = false
                Catalogs.setEnabled(context, it)
            })
        }
        TextButton(onClick = { Catalogs.clearCache(context); cleared = true }) {
            Text(if (cleared) "Catalog cache cleared" else "Clear catalog cache")
        }
    }
}
