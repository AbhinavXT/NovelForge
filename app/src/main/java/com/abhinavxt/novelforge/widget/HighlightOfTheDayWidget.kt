package com.abhinavxt.novelforge.widget

import com.abhinavxt.novelforge.R
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontStyle
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.ui.screens.highlightOfTheDay
import kotlinx.coroutines.flow.first
import java.time.LocalDate

/**
 * Shows today's highlight (the same pick as the Home card). Tapping opens the
 * chapter it came from; with nothing to show, or the app lock on, it just opens the app.
 */
class HighlightOfTheDayWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext as NovelReaderApplication
        val locked = app.themePreferences.appLock.value
        val today = if (locked) null else runCatching {
            highlightOfTheDay(app.repository.getAllHighlightsWithBook().first(), LocalDate.now().toEpochDay())
        }.getOrNull()

        val intent = today?.chapterUrl?.let { url ->
            val novelId = today.highlight.novelId
            val novelUrl = SourceManager.constructNovelUrl(novelId)
            // Same extras as the continue widget, so MainActivity's deep link handles them.
            Intent(Intent.ACTION_VIEW).apply {
                component = ComponentName(context.packageName, "com.abhinavxt.novelforge.MainActivity")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(ContinueReadingWidget.EXTRA_NOVEL_ID, novelId)
                putExtra(ContinueReadingWidget.EXTRA_NOVEL_URL, novelUrl)
                putExtra(ContinueReadingWidget.EXTRA_CHAPTER_ID, today.highlight.chapterId)
                putExtra(ContinueReadingWidget.EXTRA_CHAPTER_URL, url)
            }
        }
        val quote = today?.highlight?.selectedText?.trim()?.replace(Regex("\\s+"), " ")
        val book = today?.novelTitle

        provideContent {
            GlanceTheme {
                Column(
                    modifier = GlanceModifier
                        .fillMaxSize()
                        .background(GlanceTheme.colors.widgetBackground)
                        .cornerRadius(16.dp)
                        .padding(14.dp)
                        .clickable(actionStartActivity(intent ?: ContinueReadingWidget.launchAppIntent(LocalContext.current)))
                ) {
                    Text(
                        text = context.getString(R.string.widget_highlight_caps),
                        style = TextStyle(color = GlanceTheme.colors.primary, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                    )
                    Spacer(GlanceModifier.height(4.dp))
                    Text(
                        text = if (quote != null) "“$quote”" else context.getString(R.string.widget_highlight_empty),
                        style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 13.sp, fontStyle = FontStyle.Italic),
                        maxLines = 5
                    )
                    if (book != null) {
                        Spacer(GlanceModifier.height(4.dp))
                        Text(
                            text = book,
                            style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 11.sp),
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

class HighlightOfTheDayWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = HighlightOfTheDayWidget()
}
