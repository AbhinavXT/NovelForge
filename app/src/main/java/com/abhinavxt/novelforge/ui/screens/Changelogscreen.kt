package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Changelog screen - shows version history in reverse chronological order.
 * Navigated to from Settings > About > "Changelog" row.
 *
 * Each version entry has a version number, a date, and a list of changes.
 * The most recent version gets a "Latest" badge.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChangelogScreen(
    onBackClick: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Changelog") },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(
                items = changelogEntries,
                key = { it.version }
            ) { entry ->
                ChangelogEntry(
                    entry = entry,
                    isLatest = entry == changelogEntries.first()
                )
            }

            item { Spacer(modifier = Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun ChangelogEntry(
    entry: VersionEntry,
    isLatest: Boolean
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
    ) {
        // Version header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = entry.version,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = if (isLatest) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface
            )

            if (isLatest) {
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.NewReleases,
                            contentDescription = null,
                            modifier = Modifier.size(12.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Latest",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            Text(
                text = entry.date,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Changes list
        entry.changes.forEach { change ->
            Row(
                modifier = Modifier.padding(start = 4.dp, bottom = 4.dp)
            ) {
                Text(
                    text = "·",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.width(16.dp)
                )
                Text(
                    text = change,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
    }
}

// ═══════════════════════════════════════════════════════════════
// Changelog data - add new entries at the top
// ═══════════════════════════════════════════════════════════════

private data class VersionEntry(
    val version: String,
    val date: String,
    val changes: List<String>
)

private val changelogEntries = listOf(
    VersionEntry(
        version = "v2.44.0",
        date = "Dec 2026",
        changes = listOf(
            "Faster comics and manhwa: Pages you are looking at load before pages being downloaded, and a chapter downloads more pages at once",
            "Pages at once per site: A new setting in Downloads (1 to 8, default 4). Higher is faster, but some sites may slow you down or block you",
            "Dropped connections no longer fail a whole chapter: each page retries on its own, stalled pages give up sooner, and Wi-Fi stays awake while downloading with the screen off",
            "Clearer errors: \"Connection dropped\" instead of \"Software caused connection abort\"",
            "App lock: The fingerprint prompt opens by itself when you return to the app, so you no longer have to tap Unlock after unlocking your phone"
        )
    ),
    VersionEntry(
        version = "v2.43.0",
        date = "Dec 2026",
        changes = listOf(
            "No extensions out of the box: A new install starts with no sources. Pick the ones you want on the welcome screen (nothing is pre-selected) or later from Settings → Extensions. Royal Road, Primordial Translation, WTR-Lab and WuxiaClick still ship in the app and install offline in one tap",
            "Updating keeps every extension you already have",
            "Restored backups and synced books bring back the built-in source they came from, unless you removed it",
            "Browse, Search and Migrate say \"No extensions installed\" with a way to get some, instead of showing an empty list",
            "You can now remove your last extension"
        )
    ),
    VersionEntry(
        version = "v2.42.0",
        date = "Dec 2026",
        changes = listOf(
            "Make audiobook: A new screen (from the book page button, chapter selection, or the Audio tab's +) to pick a voice and hear a preview, choose chapters, see the length and time to make, preview the cleaned-up text, and edit the title, author and narrator. Settings are remembered per book",
            "Formats: One M4B audiobook with chapter markers, cover and tags (64 kbps by default, long books split into parts), or one file per chapter as M4A, WAV or MP3",
            "Cleaner listening: Skips translator and author notes, links and repeated chapter headers, reads the chapter title, evens out the volume and trims long silences",
            "Background exports: Progress and time left, Pause, Resume and Cancel, continue where they stopped after a restart, and optionally wait for Wi-Fi or charging",
            "Audiobook exports: A new screen (Settings → Read aloud) to manage the queue",
            "Output: Choose the output folder and the file names",
            "Audio tab: Finished audiobooks appear in the Audio tab and play in the app",
            "Auto-export: New chapters of a book can be added to its audiobook automatically after an update check",
            "Export on a book that already has an audiobook in that voice offers to add only the new chapters",
            "Backups: Include each book's audiobook settings"
        )
    ),
    VersionEntry(
        version = "v2.41.2",
        date = "Dec 2026",
        changes = listOf(
            "Audiobook export: Export and Range now start right away and show \"Exporting…\" with Cancel, and chapters are downloaded one at a time as the export goes (tapping Export no longer seems to do nothing)",
            "Audiobook export: A clear summary at the end (\"Saved N chapters\"), plus \"Export cancelled.\" and a no-connection message; the export stops after repeated download failures instead of running on",
            "Voices: Your chosen voice (such as Piper Ryan) stays chosen across restarts and after a failed load",
            "Voices: Read-aloud waits for your voice to load instead of starting in another voice, and the latest voice you pick is the one used",
            "Voices: A voice that never finishes loading is reported instead of freezing read-aloud or export",
            "Audiobook export: Keeps the same voice throughout, and stops if you change the voice",
            "Range (audiobook export, Download and CBZ): Each field now shows the chapter it points to, so you can see exactly which chapters will run. Numbers count positions in the chapter list, oldest first",
            "Audiobook export: Range opens at the chapter you are reading, and its count shows how many chapters will actually be exported (\"3 chapters to export (2 already exported)\")",
            "Audiobook export: Tapping Export or Range always answers, with \"Exporting…\" straight away or a message saying why nothing ran",
        )
    ),
    VersionEntry(
        version = "v2.41.1",
        date = "Dec 2026",
        changes = listOf(
            "Covers: Covers from sources that load through the browser now load through the browser when the site blocks the normal request, such as Cloudflare-protected manhwa sites",
            "Widgets: The Continue reading widget no longer shows \"Can't show content\" (cover images were too large)",
            "Widgets: Widgets refresh at midnight, so Highlight of the day changes on time",
            "Ask the book: Finds words in any case in non-English text, and finished books use all chapters",
            "Finish forecast: The date follows your phone's date format",
            "Library: A book marked Completed by hand counts as finished only once you've reached its last chapter",
            "Ambient sound: Stops cleanly if audio output fails",
            "Sources: Royal Road lists no longer show \"Unknown\" as the author",
            "Stability fixes for Android 7, including read-aloud audio focus"
        )
    ),
    VersionEntry(
        version = "v2.41.0",
        date = "Dec 2026",
        changes = listOf(
            "Downloads: A chapter that hits a Cloudflare or browser check is held with its tries kept instead of failing, and the rest of that source waits while other sources keep downloading. Held chapters aren't restarted automatically",
            "Downloads: The Downloads screen names the source and offers Open site, Load through browser and retry, and Retry; tapping Download on the book also releases held chapters",
            "Downloads: The finished-downloads notification counts chapters that need a browser check and opens Downloads",
            "Sources: Sources that load through the browser now detect a check page instead of saving it as the chapter",
            "Comics: Sources that load through the browser fetch page images through the browser when the normal request is refused, in the downloader and the online reader. The normal request is tried first, images through the browser are limited to 10 MB, and hosts that require the site as Referer or redirect to another host may still refuse",
            "Nothing is solved or bypassed in the background; you pass the check yourself"
        )
    ),
    VersionEntry(
        version = "v2.40.0",
        date = "Dec 2026",
        changes = listOf(
            "Reader: Chapter reactions are removed, along with their emoji row between chapters; saved reactions are deleted and older backups still restore",
            "Audiobooks: Merge as Audiobook writes straight to the output instead of first copying the whole book into the cache, checks free space before starting, and splits books over 3.8 GB into parts",
            "Audiobooks: M4B export of books with more than 255 chapters makes volumes of up to 255 chapters, and every chapter marker now shows (long books showed only some)",
            "Audio: Chapters are listed and played in reading order (1, 2, 10, 1000 instead of 1, 1000, 2), and merged audiobooks no longer appear as chapters",
            "Book page: Find elsewhere shows a notice while it looks for other titles and waits at most 4 seconds",
            "Discovery: A damaged saved chart is fetched again instead of failing, and chart covers leave the image cache when Public catalogs is turned off"
        )
    ),
    VersionEntry(
        version = "v2.39.0",
        date = "Dec 2026",
        changes = listOf(
            "Search: Search all sources groups the same book from several sources into one card with a source picker, and filters (completed only, minimum chapters, genres) hide what doesn't fit; results with unknown details are listed separately and Check details fills them in when you tap",
            "Search: Saved searches and watched tags are checked once a day and notify you about new matches, and Surprise me picks a random book from your own sources",
            "Discovery: Charts from AniList and MangaUpdates, and Try other titles for alternative names, are off by default (Settings > Discovery > Public catalogs). Only the chart you pick or the one title you ask about is sent, with no account and nothing about your library",
            "Book page: Find elsewhere searches your sources for this book, and a What next card with More like this appears after the last chapter of a finished book",
            "Latest: A Popular mode ranks books by how many of your sources list them",
            "Library: Share a category or a selection as a reading list, and import one with a preview before anything is added",
            "Sources: MangaDex, Wattpad and AO3 now send status, chapter counts and genres (plugin API 7)"
        )
    ),
    VersionEntry(
        version = "v2.38.0",
        date = "Dec 2026",
        changes = listOf(
            "Book page: Ask the book answers a question using only the chapters you've read, through your AI provider, and a finish forecast says when you'll be done at your current pace",
            "Home: A Highlight of the day widget shows one of your highlights, and the Home card can share it as a quote card",
            "Reader: Chapter reactions let you end a chapter with an emoji and a note, and optional ambient rain, brown or pink noise plays while you read",
            "Library: A Shelf view joins List and Grid"
        )
    ),
    VersionEntry(
        version = "v2.37.2",
        date = "Dec 2026",
        changes = listOf(
            "Reader: On a drop-cap paragraph, find-in-chapter matches, read-aloud and your highlights now sit on the words, including with justified text",
            "Manga: Online chapters ask each image server for at most 4 pages at once, across reading, prefetch and downloads, so long chapters stall less"
        )
    ),
    VersionEntry(
        version = "v2.37.1",
        date = "Dec 2026",
        changes = listOf(
            "Search: Your Komga and Kavita servers are now searched under Manga & comics, not Novels"
        )
    ),
    VersionEntry(
        version = "v2.37.0",
        date = "Dec 2026",
        changes = listOf(
            "Search: Choose what to search in Search all sources: Novels & comics, Novels only, or Manga & comics only (manga, manhwa, manhua and webtoons). Sources of the other kind are skipped, so a narrower search is faster, and your choice is remembered"
        )
    ),
    VersionEntry(
        version = "v2.36.2",
        date = "Dec 2026",
        changes = listOf(
            "Fix: Read-aloud highlighting lines up with the words on a paragraph that starts with a large first letter (drop cap), including with bionic reading"
        )
    ),
    VersionEntry(
        version = "v2.36.1",
        date = "Dec 2026",
        changes = listOf(
            "Reader: One progress line instead of two. The big green bar in the bottom bar is gone; the thin progress line (Quick Settings, More) now uses the accent colour",
            "Fix: The reading footer (progress, time left, clock and battery) no longer covers the last line of text; it has its own strip at the bottom",
            "Recommendations: The More like this refresh button turns into a spinner while it loads",
            "Tags: Books from merged sources now refresh their tags on update checks. Update your plugins to get tags from 26 more sources, including Asura Scans, Flame Comics, Wattpad and Wuxiaworld"
        )
    ),
    VersionEntry(
        version = "v2.36.0",
        date = "Dec 2026",
        changes = listOf(
            "Recommendations: More like this shows the first matches within a few seconds and fills in the rest as sources answer, instead of waiting for every source; a slow source can no longer hold it up",
            "Recommendations: The first Recommended rows on Home appear while the rest are still being collected",
            "Fix: Downloads started right after installing an update no longer stall, and a stopped download resumes within seconds",
            "Fix: Changing the encryption passphrase on a device that has not synced yet asks for the current passphrase instead of saying the key changed",
            "Fix: Two devices turning encryption off at the same time no longer leaves one of them interrupted",
            "Fix: A chapter download blocked by a site's browser check now says so, instead of reporting that the source returned no text"
        )
    ),
    VersionEntry(
        version = "v2.35.0",
        date = "Dec 2026",
        changes = listOf(
            "Sync: Optional end-to-end encryption for WebDAV sync. Turn it on in Settings, Sync with a passphrase of at least 12 characters; your server then only stores encrypted files, and other devices join with the same passphrase",
            "Sync: Change the passphrase, reset the key, or turn encryption off again at any time. Old unencrypted copies are removed from the server when encryption is turned on",
            "Sync: A forgotten passphrase cannot be recovered. The data on your devices is kept; reset the key or turn encryption off to start again"
        )
    ),
    VersionEntry(
        version = "v2.34.0",
        date = "Dec 2026",
        changes = listOf(
            "Highlights: Export to Markdown from the Highlights screen menu: one book to a file, or all books to a folder with one file per book. The files are ready for Obsidian (front matter, chapter headings, quoted highlights, notes and colour tags), and exporting again replaces the old file",
            "Highlights: Send highlights to Readwise. Paste your own Readwise access token in Settings, Readwise; it is stored encrypted on this device and left out of backups"
        )
    ),
    VersionEntry(
        version = "v2.33.0",
        date = "Dec 2026",
        changes = listOf(
            "Sources: A new Load through browser setting per source (in source settings, and as a button next to Open site when a site refuses) loads that source through Android's built-in browser engine, for sites that refuse the app's normal connection but open fine in a browser, such as Scribble Hub",
            "Sources: If a page is refused by the background request, it is loaded as a normal page instead",
            "Plugins: Plugin API 6 lets a plugin export browserFetch to use Load through browser by default (developers: docs/PLUGINS.md)",
            "Fix: The app no longer crashes when a site's hidden browser check crashes",
            "Fix: The in-app browser and the Anna's Archive check recover from a browser crash",
            "Fix: Opening a library book whose source plugin was removed no longer crashes",
            "Known issue: A download started right after installing an update can stall; Pause then Resume in Downloads restarts it"
        )
    ),
    VersionEntry(
        version = "v2.32.0",
        date = "Dec 2026",
        changes = listOf(
            "Chapter list: A Display button chooses title and number, number only, or title only",
            "Chapter list: Group by volume adds a header before each volume, for sources whose chapter titles start with Volume, Vol. or Book",
            "Reader: Show time and battery adds the clock and battery level to the status footer",
            "Reader: An optional reading ruler, a see-through band you move with the grip on its right edge (TalkBack: Move up and Move down); taps, swipes and selection pass through it"
        )
    ),
    VersionEntry(
        version = "v2.31.0",
        date = "Dec 2026",
        changes = listOf(
            "Sources: A Cloudflare check that can't be cleared in the background no longer stacks long waits; the site rests for 5 minutes, or until you pass the check yourself",
            "Sources: Browse, a source's search, a book's page and the reader offer to open the site when a Cloudflare check blocks them; a book's page and the reader retry by themselves when you come back",
            "Search all sources: Retry on a source that needs a browser check now runs the check"
        )
    ),
    VersionEntry(
        version = "v2.30.0",
        date = "Dec 2026",
        changes = listOf(
            "Raw novels: Japanese, Chinese and Korean sources show their language in the source list, and a raw book's page says so",
            "Raw novels: Adding a raw book turns on translation for it, so chapters open in your language. Tap Change on the notice, or the chip, to turn it off. Outside your library the chip offers Add & translate; with no translator set up it offers Set up translation",
            "Read aloud: With volume-key page turning on, the volume buttons now change the read-aloud volume while it plays, and turn pages again once it is paused",
            "Audiobooks: A finished audiobook (stopped in the last 30 seconds) leaves Continue and starts from the top next time"
        )
    ),
    VersionEntry(
        version = "v2.29.0",
        date = "Dec 2026",
        changes = listOf(
            "Tags: A book's page shows its tags (from the source, or from an EPUB's subjects and a comic's ComicInfo genres when you import them). Tap a tag to see your books with it and search your sources for more",
            "Library: Filter by tag with the Tags button; each tag shows how many of your books have it",
            "More like this: Results are remembered for a week, so they show straight away next time. Tap Refresh to look again; if that fails, the old results stay"
        )
    ),
    VersionEntry(
        version = "v2.28.0",
        date = "Dec 2026",
        changes = listOf(
            "Ratings: Rate a book in your library from 1 to 5 stars on its page. Tap the current star again to clear it. Library can sort by Rating",
            "Recommended: 4 and 5 star books count toward Recommended like a like does; 1 and 2 stars count like a dropped book unless you liked it",
            "Likes: Liking a book no longer adds it to your library. A Home card's long-press menu now says Like. A like stays if you remove the book and comes back with it if you add it",
            "Library: A Liked filter shows only the books you liked, and Reading stats counts them",
            "Home: Collapse Recommended with the arrow next to its title; it stays collapsed until you open it again",
            "Home: Audiobooks you are partway through show in Continue reading, and a Read it again row suggests finished books you last read over two months ago",
            "Home: The greeting counts titles in your library, since it holds comics as well as novels",
            "Recommended: More like this on a book's page finds similar titles from your sources when you tap it",
            "Recommended: Choose which languages to see in Settings > Recommendations > Languages",
            "Comics: Import CBT (tar) archives. The resume button fits on one line: a play icon and Ch. 95 · p. 64",
            "Audio: The Chapters and Sleep timer buttons in the player now have text labels",
            "Ratings and likes are kept in backups and sync (likes on books outside your library stay on this phone). Restoring an older backup no longer clears your likes or ratings"
        )
    ),
    VersionEntry(
        version = "v2.26.0",
        date = "Dec 2026",
        changes = listOf(
            "Recommended: Picks that come from a book you liked now say \"Because you liked\" and its title",
            "Recommended: Like a book that isn't in your library yet. The heart on its page, or Like and add to library in a Home card's long-press menu, adds it and likes it",
            "Recommended: Block genres you never want recommended in Settings > Recommendations > Blocked genres. Matching cards leave Home right away"
        )
    ),
    VersionEntry(
        version = "v2.25.0",
        date = "Dec 2026",
        changes = listOf(
            "Recommended: Like a novel or manga with the heart next to Read on its page. Liked books count strongly toward Recommended and are used first to find similar titles, even ones you dropped",
            "Recommended: Refresh now brings fresh picks. Cards you saw but didn't open move down for about three weeks, then can come back; opening a card keeps it in play",
            "Likes are kept in backups and sync, and when you move a book to another source or merge entries"
        )
    ),
    VersionEntry(
        version = "v2.24.0",
        date = "Dec 2026",
        changes = listOf(
            "Audio: Play audiobooks you already have. On the Audio tab tap +, then Add audiobook file or Add audiobook folder. Formats: M4B, M4A, MP4, MP3, AAC, OGG, Opus, WAV and FLAC",
            "Audio: Chapters come from an M4B's own chapter markers, or one per file in a folder. Skip back 10 s, forward 30 s, previous and next chapter, and speed up to 3x",
            "Audio: Sleep timer in minutes or at the end of the chapter. Your place is saved and you resume where you stopped. Playback continues in the background with a notification and lock-screen controls",
            "Audio: Files are read where they are and never copied or deleted; Remove from Audio only removes the entry. Audio NovelForge generates now gets chapters and resume too. Text-to-speech and audiobooks pause each other",
            "Fixes: The notification permission is now asked once per install, and the audio permission is asked in the Audio library",
            "Fixes: Filter chips on Novel Detail now grow with the font size and all scroll together, so none are cut off; long chapter titles use the full row width",
            "Fixes: The text-to-speech notification now shows paused when TTS is paused from the reader"
        )
    ),
    VersionEntry(
        version = "v2.23.0",
        date = "Dec 2026",
        changes = listOf(
            "Home: Recommended section with rows for novels and for manga & comics, each card with a reason (Because you read X, By an author, Popular on a source). Long-press a card for Not interested, with Undo",
            "Recommended: Worked out on this phone from your library, what you read, finish and drop, and authors and genres. Only your installed sources are used: no outside service, no account, nothing synced. Your own Komga and Kavita servers are not used",
            "Recommended: Nothing runs until you tap Find recommendations; after that it refreshes daily, on Wi-Fi only by default (a refresh you start by hand uses any connection). Adult sources are left out unless you turn them on",
            "Settings: New Recommendations section: show on Home, Wi-Fi only, include adult sources, Refresh now, clear the Not interested list, and the last-run time. Turning the feature off clears the stored suggestions",
            "Genres: Genres are now stored for books where the source provides them. Plugin API 5 adds optional genres and related titles; official plugins are being updated to send them, so suggestions improve as plugins update. Older plugins keep working",
            "Backup: Backups now include genres and your Not interested list; the format is unchanged, so backups move freely between 2.22 and 2.23",
            "Fixes: Cancelling a manga chapter download now stops its network request at once instead of waiting up to 10 seconds"
        )
    ),
    VersionEntry(
        version = "v2.22.0",
        date = "Dec 2026",
        changes = listOf(
            "Library: Merge sources: combine the same novel from two or more sources into one library entry with one continuous chapter list (book menu, Merge with another source). Sources sheet to reorder, refresh, split off or remove; Read from... picks a chapter's source. Merges stay on this device",
            "Chapters: Decimal chapter numbers (1.5) and upload dates in the chapter list when the source gives them, with a By date sort; Komga and Kavita send both",
            "Import: DRM-free Kindle books (.mobi, .azw3, .azw, .prc) with cover, contents, pictures and footnotes; DRM, KFX and Topaz files are refused with a message",
            "Updates: Notifications show the cover for one updated title, or a list of titles with their counts",
            "Updates: New chapters are found by chapter id, so a chapter added in the middle of a list is no longer missed, and a source changing some chapter addresses no longer adds duplicates",
            "Other: Restoring a backup never removes a merge made on this device; restore summaries count anything skipped"
        )
    ),
    VersionEntry(
        version = "v2.21.1",
        date = "Dec 2026",
        changes = listOf(
            "Library: Manage categories explains that hidden categories are listed there while the hidden library is shown, instead of only saying No categories yet",
            "Manga/comics: A remote chapter finishing on two download threads at once is now stored once",
            "Other: More reliable release builds"
        )
    ),
    VersionEntry(
        version = "v2.21.0",
        date = "Dec 2026",
        changes = listOf(
            "Reader: Edge gestures: drag the left edge for brightness; optionally the right edge for font size (Quick Settings, More)",
            "Reader: Warm light (Off, On or Scheduled, 10 to 80 %), a progress line for the chapter or the book with a status footer, and a slider to jump within the chapter",
            "Reader: System voice TTS highlights the word being spoken; paged mode now highlights the sentence too",
            "Reader: Tablets and foldables (600 dp and wider) get a navigation rail and a centred reader column",
            "Manga/comics: Double-tap zoom level (2x or 3x) and zoom start position for paged pages; webtoon can be pinched out to 0.5x",
            "Manga/comics: Panel by panel (opt-in, paged): tap or volume keys step through detected panels",
            "Library: Grid style: Comfortable, Compact or Cover only. Group by Categories, Source, Reading status or Type, remembered between launches",
            "Library: Hide categories (eye in Manage categories); Show hidden needs your screen lock. Hidden titles stay out of Home, widget, shortcuts, History, Updates and notifications. Update this category from Manage categories",
            "Library: Library folder: Scan automatically (off by default) imports new books and comics once a day",
            "Library: Chapter list: sort by source order or by number, newest or oldest first, per book",
            "Browse and search: Saved filter presets per source in Browse",
            "Browse and search: Source picker language filter, exclude a source from Search all from its ⋮ menu, and an All or Pinned only toggle",
            "Browse and search: Latest chip in Search: one row of recent titles per source, with Retry or Open in WebView per source",
            "Updates: Intervals from 6 hours to weekly, Only on Wi-Fi, Only while charging, and skip titles not started or with unread chapters",
            "Updates: Failed updates (N) in Settings, Updates: grouped by error with Retry, WebView, Move and Dismiss. The Updates feed is grouped by day",
            "Downloads and storage: Download up to 3 sources at once, move a series to the top, retry single chapters, sort and bulk-delete downloads, clear the temporary cache",
            "Downloads and storage: Comic pages can be kept on an SD card with a safe, resumable move, and new downloads can be shrunk to 1080 or 1440 px WebP",
            "Backup: Backup asks which sections to include; restore lists what the file contains and keeps anything it lacks",
            "Import: FB2 books (.fb2 and .fb2.zip) with cover, description and footnotes as a Notes chapter",
            "Other: Long-press the app icon for Search, Library, Updates or Continue, and add a Continue reading Quick Settings tile"
        )
    ),
    VersionEntry(
        version = "v2.20.0",
        date = "Dec 2026",
        changes = listOf(
            "Library: long-press a book to select several. Change categories (with mixed states), status, mark read or unread, download unread or remove in one go. The old long-press options are under Options in the bar's menu when one book is selected",
            "Chapter list: long-press to select chapters, long-press another for a range. Download, delete downloads with Undo, bookmark whole chapters, mark read up to here, unread from here, or start reading here. Unread, Downloaded and Bookmarked filters are remembered per series. A whole-chapter bookmark opens the chapter at its start",
            "Detail page: adding a title already in your library asks to open it, move it here or add anyway. Change cover or Reset cover (JPEG, PNG, WebP or GIF up to 15 MB) and Open in WebView are in the menu. In the manga reader, long-press a page for Set as cover",
            "Browse: the search icon searches within the selected source",
            "In-app WebView for browser checks and logins, with Clear cookies in a source's settings and Clear all cookies under Privacy",
            "Automatic backups: choose a folder, how often (12 hours to weekly) and how many to keep, or Back up now. Only automatic files are pruned. Backups now include categories and custom covers",
            "Updates: auto-download new chapters by category with a per-title count and unread limit, and Smart update (off by default) to check slow series less often. The Updates feed now lists new chapters for 90 days",
            "Komga and Kavita: add your own server under Extensions, Servers (https only, API key or password, Test connection) and read it like a source. Kavita's API takes its key as a query parameter when signing in",
            "Import from another app (Settings): bring over library titles, reading position, bookmarked chapters and categories from Mihon, Tachiyomi, Kotatsu or LNReader backups, with a preview and a summary",
            "Fixed: the Updates feed was always empty",
            "Fixed: automatic backup cleanup could delete manual backups in the same folder",
            "Fixed: backups did not include categories"
        )
    ),
    VersionEntry(
        version = "v2.19.0",
        date = "Dec 2026",
        changes = listOf(
            "Manga reader: Crop borders trims blank white or black margins in every mode (sides only in webtoon scroll), and Split double pages shows a wide page as two halves in reading order in the single-page paged modes. Progress and the slider still count whole pages",
            "Reader Display settings (background, paged scale, gap, padding, filters, crop borders, split double pages) can be set per series or for all comics. Paged scale moved to the Display tab",
            "Auto-scroll Enabled is remembered, so the play button shows when you open the reader. Tap it to start",
            "Long-press a comic page to Bookmark page or Remove bookmark. Page bookmarks sync and back up like book bookmarks, and show in the detail page's Bookmarks tab as Ch. N - Page M",
            "Export as CBZ in a comic's detail menu: all chapters or a range, to a folder you pick, with ComicInfo.xml. Works for imported comics too",
            "Comics tab in Reading History, also from the Library History icon: one row per series, tap to resume, X to remove",
            "Chapter list: long-press a chapter for Mark read up to here or Mark unread from here. Marking the last chapter read sets the book to Completed",
            "Download the next 5, 10 or all unread chapters from the detail page and its menu. The chapter you are in is included",
            "Groups chip on a manga's chapter list when titles name two or more scanlation groups: hide groups, star preferred ones, hide duplicate chapter numbers. The reader's next and previous chapter follow your choices. Per series and not backed up",
            "New setting Skip completed series (default on): update checks skip titles the source marks Completed"
        )
    ),
    VersionEntry(
        version = "v2.18.0",
        date = "Dec 2026",
        changes = listOf(
            "Manga reader: a page thumbnail grid from the bottom bar lets you jump to any page of the chapter on screen. Pages not downloaded yet show their number, and opening the grid never downloads anything",
            "Webtoon page gap (0 to 32 dp) and side padding (0 to 20%) in the reader settings, and a warm colour filter with adjustable strength next to grayscale and invert",
            "TalkBack reads pages as Page X of Y, Chapter N, and announces chapter changes",
            "Going back into the previous chapter, from the start card button or by swiping, opens it at its last page",
            "New setting to start loading the next chapter 3, 5, 10 or 20 pages before the end",
            "Chapter list: deleting a downloaded chapter can be undone for 5 seconds, from the row or the snackbar. The row stays in place so nothing moves under your finger",
            "Chapter list: chapters before the one you are reading are dimmed, and an oldest or newest first toggle is remembered per book",
            "Comics: the resume button shows Continue Ch. N - p. M",
            "Delete read chapters in a book's menu removes them but keeps chapters with highlights, bookmarks or translations. It is not shown for imported books",
            "Library: an unread-count badge on covers (on by default) and an optional downloaded-count badge, under Badges in the library options. The chapter you are on counts as unread",
            "Library: an Unread filter, sorting by Unread count and Latest chapter, and Recently Added now sorts by the date you added the book",
            "Fixed: the downloaded tick and counts update right away after a download or delete",
            "Fixed: removing a manga from the library frees the storage of its downloaded pages"
        )
    ),
    VersionEntry(
        version = "v2.17.0",
        date = "Dec 2026",
        changes = listOf(
            "Manga auto-scroll fixed: it no longer sits paused while the bars are showing, and it keeps running through rotation. A visible Auto-scroll paused chip with Stop shows when it waits, and a Start, Resume or Stop button controls it",
            "Auto-scroll controls moved into the reader settings, at the top of the Reading tab: Enabled, speed and Continue into next chapter. Closing the settings resumes at the new speed. The speed bar is gone from the reader screen",
            "Infinite scroll in webtoon mode: the next chapter is added below the current one with a divider card, with no loading screen. The title and progress follow the chapter on screen, and a Retry card shows if the next chapter fails",
            "In paged modes the next chapter loads ahead, so turning or swiping past the end card is instant. This respects Load ahead only on Wi-Fi",
            "Chapters you read but did not download are now kept only temporarily and no longer show as downloaded. They are removed once you are two chapters past them, when you leave the reader, and at app start. Downloading a chapter you already read keeps its pages",
            "Fixed: adding a book to the library or moving it to another source no longer wipes the download state of its chapters"
        )
    ),
    VersionEntry(
        version = "v2.16.1",
        date = "Dec 2026",
        changes = listOf(
            "Search all sources is much faster: each source's results show as soon as it answers, usually within a second, instead of after the slowest source",
            "Sources are searched in parallel with a 10 second limit each, and a progress line shows how many have answered",
            "Sources that fail or take too long are listed with Retry; sources behind a browser check get Open, which searches them directly",
            "Novel sources get the Site address setting in Extensions (update the plugins)"
        )
    ),
    VersionEntry(
        version = "v2.16.0",
        date = "Dec 2026",
        changes = listOf(
            "Manga reader v2: chapters open at once on the page list, and pages appear as they download, the one you are on first, each with its own progress",
            "A page that fails shows a Retry card, plus Retry failed pages. The next chapter loads ahead as you finish, with an option to do it only on Wi-Fi",
            "New reader controls: top and bottom bars, a page slider, a chapter list, a fullscreen button, and a new top-to-bottom paged mode",
            "Settings in three tabs: reading mode, rotation, fit screen or fit width, tap zone layouts, background and more",
            "Chapter cards between chapters, with a warning when chapters are missing in between",
            "Tap layouts (Thirds, L-shaped, Kindle, Edge) with invert, volume keys, long-press to share, save or copy a page, and automatic webtoon mode for tall strips",
            "Auto-scroll for manga, with a speed slider",
            "Display tab: a brightness slider that can dim below the screen's minimum, plus grayscale and invert for pages",
            "15 more manga sources in Extensions, and a Site address setting for manga sources"
        )
    ),
    VersionEntry(
        version = "v2.15.3",
        date = "Dec 2026",
        changes = listOf(
            "When a source can't load, Browse and Search show what went wrong with a Retry button, instead of loading forever or saying no novels were found",
            "Changing a source's settings, such as its site address, reloads its lists right away",
            "An empty source setting shows the default it falls back to"
        )
    ),
    VersionEntry(
        version = "v2.15.2",
        date = "Dec 2026",
        changes = listOf(
            "The app no longer freezes at startup when the offline voice is your text-to-speech engine: its voice model now loads in the background",
            "Pressing play while the offline voice is still loading waits for it, instead of starting in the Google voice and switching partway",
            "Switching to the Google voice while the offline voice loads is kept, and the Audio tab scans its folder in the background"
        )
    ),
    VersionEntry(
        version = "v2.15.1",
        date = "Dec 2026",
        changes = listOf(
            "Plugin repositories on plain http work again. They are never marked verified, and every install still needs your approval",
            "New manga and manhwa sources in Extensions: Weeb Central, Mangapill, Manganato, Asura Scans, Flame Comics, Hive Toons, Vortex Scans, Rizz Fables, MangaRead and WEBTOON. Adult sources stay hidden until you turn on Show NSFW",
            "Covers from plugin sources load in Browse and the library on sites that check where an image request comes from",
            "Safer connections: catalog sign-ins and Anna's Archive mirrors only use https, and a saved http mirror falls back to the default",
            "A custom AI or translation address must start with https://, and Settings shows an error otherwise",
            "Sync and translators refuse redirects from https to http, and a plugin repository that redirects to http is rejected",
            "Plugin authors can check their files against a live site with PluginLiveCheck (see PLUGINS.md)"
        )
    ),
    VersionEntry(
        version = "v2.15.0",
        date = "Nov 2026",
        changes = listOf(
            "Read manga and manhwa from source plugins. MangaDex is available in Extensions: browse, search and add titles to your library",
            "Chapters download as you read, with page-by-page progress, and Next / Previous chapter buttons in the reader",
            "Download chapters ahead of time to read offline. Delete after reading and removing a title free the space",
            "The Downloads screen counts comic storage",
            "Updates find new manga chapters and can download them automatically",
            "MangaDex settings: chapter language, data saver and an adult content opt-in",
            "Plugin authors can write manga sources (plugin API 3)"
        )
    ),
    VersionEntry(
        version = "v2.14.0",
        date = "Nov 2026",
        changes = listOf(
            "New Extensions screen (Settings > Extensions) with Installed, Available and Updates tabs and a badge when updates are waiting. Install from the official repository, repositories you add, or a .js file",
            "Third-party plugins are marked \"Third-party\" and need your approval before they run. A plugin whose file changes stops running until you reinstall it",
            "Update all installs every update at once, and asks first when an update would switch where a plugin comes from",
            "Optional background update checks send a notification, with an on/off switch. Nothing installs by itself",
            "Language and NSFW filters on Available, and a gear for per-source settings on plugins that offer them",
            "Plugins that need a newer NovelForge are shown but can't be installed",
            "Clearer repository errors with a Retry button, and permission prompts no longer repeat after rotating the screen"
        )
    ),
    VersionEntry(
        version = "v2.13.0",
        date = "Nov 2026",
        changes = listOf(
            "Read comics and manhwa: import CBZ, CBR, CB7 and ZIP files, folders of page images, and image-only or fixed-layout EPUBs. Everything stays on your phone",
            "Comics share your library, with a Comic badge on the cover and a Books / Comics filter",
            "A comic reader with webtoon scroll, paged right-to-left, paged left-to-right and two-page spreads, plus pinch zoom. Pick the layout per comic and set a default for new ones; a ComicInfo.xml manga flag is respected",
            "Continue Reading picks up at your exact page, or scroll position in webtoon mode",
            "Backups keep your comics' progress and settings; if the pages are gone, Re-import file rebuilds the comic with your progress intact",
            "Text-only actions like TTS and translation are hidden for comics"
        )
    ),
    VersionEntry(
        version = "v2.12.0",
        date = "Nov 2026",
        changes = listOf(
            "Export chapter audio as AAC (.m4a), about 4 times smaller than WAV. Choose it in the reader's TTS settings; WAV stays the default",
            "Faster Piper and Kokoro exports on phones with more fast cores. Exports keep running in the background, with a Cancel button in the notification",
            "Fixed: building an M4B or merging WAVs couldn't find exported chapters, and M4B chapter markers were never written",
            "Fixed: cancelling an M4B build stops at once and no longer deletes an existing audiobook of the same name on Android 9 and older",
            "Fixed: very long sentences are now split for system voices"
        )
    ),
    VersionEntry(
        version = "v2.11.0",
        date = "Nov 2026",
        changes = listOf(
            "Sync between your devices through your own WebDAV folder (Nextcloud, a NAS): library, reading positions, bookmarks, highlights, categories and stats. No account, and no NovelForge server",
            "Bionic reading: the start of every word in bold, from Quick Settings",
            "Character voices now work with the Google voices on your phone and with Piper voices, not only multi-speaker models",
            "Removing many books at once on one device asks before removing them on the others"
        )
    ),
    VersionEntry(
        version = "v2.10.0",
        date = "Nov 2026",
        changes = listOf(
            "Chapter downloads run in the background with a notification, pause and cancel, a Wi-Fi only option, and Next 5 / 10 / 25 unread or All remaining",
            "Library covers in three sizes, with reading progress on every opened book",
            "Reader looks (Paper, Night, Focus, Compact) set the whole page in one tap, and a drop cap opens each chapter",
            "A book's page takes its colour from the cover",
            "Share a highlight as a quote card in three looks",
            "A year in review on the stats screen, shareable as a picture",
            "With an AI engine set up: a summary of the story so far, and questions about a character from the codex",
            "An option to delete chapters after reading; highlighted, bookmarked and translated chapters are kept",
            "Lists and pages show placeholders shaped like the content while they load",
            "Range downloads now save for novels outside the library and for newly published chapters",
            "A library novel's page opens offline from the saved chapter list",
            "A newly added novel no longer announces every chapter as new"
        )
    ),
    VersionEntry(
        version = "v2.9.3",
        date = "Nov 2026",
        changes = listOf(
            "App lock no longer stops the app from opening",
            "Turning off e-ink mode puts your previous theme and reading mode back",
            "A chapter's translated title shows as soon as it's translated",
            "Reading stats count only what you could have read in the time, not a whole chapter for a short visit"
        )
    ),
    VersionEntry(
        version = "v2.9.2",
        date = "Nov 2026",
        changes = listOf(
            "E-ink mode no longer crashes the app when you turn it on",
            "On-device translation works for French, Spanish, German and other books, not only Chinese, Japanese and Korean",
            "Chapter titles are translated along with the text",
            "In paged mode the page number no longer covers the last line",
            "The time-to-finish estimate uses each book's real length"
        )
    ),
    VersionEntry(
        version = "v2.9.1",
        date = "Nov 2026",
        changes = listOf(
            "The reader's top and bottom bars no longer sit under the phone's status bar and navigation buttons"
        )
    ),
    VersionEntry(
        version = "v2.9.0",
        date = "Nov 2026",
        changes = listOf(
            "A welcome screen on first launch to add sources, import a book or restore a backup",
            "A guide to where every feature lives, from the welcome screen or Settings \u2192 Reading \u2192 Guide"
        )
    ),
    VersionEntry(
        version = "v2.8.0",
        date = "Nov 2026",
        changes = listOf(
            "Royal Road, Primordial Translation, WTR-Lab and WuxiaClick come built in",
            "Other sources install from the official plugin repository",
            "Sources you already have stay installed and keep updating",
            "NovelForge is now MIT licensed"
        )
    ),
    VersionEntry(
        version = "v2.7.0",
        date = "Nov 2026",
        changes = listOf(
            "Read-aloud gives each character their own voice on Kokoro and other multi-speaker voices",
            "Cast the narrator and every codex character, or let it pick by gender and accent",
            "Audiobook export uses the same cast"
        )
    ),
    VersionEntry(
        version = "v2.6.0",
        date = "Nov 2026",
        changes = listOf(
            "Translate raw or machine-translated books as you read",
            "Use your own AI key or free on-device translation",
            "A glossary per book keeps names and terms the same in every chapter",
            "Translate downloaded chapters in bulk, and restore the originals any time"
        )
    ),
    VersionEntry(
        version = "v2.5.0",
        date = "Nov 2026",
        changes = listOf(
            "E-ink mode: no animations, a black-on-white theme and paged reading",
            "In e-ink mode, scroll-mode taps, volume keys, find and read-aloud jump instead of scrolling",
            "Page turn \"None\" also snaps on taps and volume keys"
        )
    ),
    VersionEntry(
        version = "v2.4.0",
        date = "Nov 2026",
        changes = listOf(
            "Save words from Define and review them as flashcards",
            "\"Previously in...\" catches you up on a book you haven't opened for a week",
            "App lock with your fingerprint, face or screen lock",
            "Incognito mode keeps reading out of history and stats",
            "Hyphenation follows each book's language",
            "The continue-reading widget shows your daily goal",
            "\"Open in codex\" from Define opens that character",
            "No more light strips behind the system bars in dark reader themes",
            "Moved books send bookmarks the new source lacks to the nearest chapter"
        )
    ),
    VersionEntry(
        version = "v2.3.0",
        date = "Nov 2026",
        changes = listOf(
            "Daily reading goal on Home and Reading Stats",
            "Reading status per book (Reading, Plan to read, On hold, Completed, Dropped) with library filters",
            "Define on a character's name shows their codex card, without spoilers",
            "All your highlights in one place, and a highlight from your past reading on Home each day",
            "Font, size and theme for one book only",
            "Move a book to another source and keep your place, bookmarks and highlights",
            "EPUB contents keep chapters whose heading is a separate file",
            "Scroll mode carries on through up to 50 chapters instead of stopping after 4"
        )
    ),
    VersionEntry(
        version = "v2.2.0",
        date = "Nov 2026",
        changes = listOf(
            "Newly imported EPUBs keep their italics, bold, headings, pictures and footnotes",
            "Contents sheet in the reader, using the book's own table of contents",
            "Browse and search OPDS book catalogs, including Project Gutenberg and your own server",
            "Text replacement: fix names and typos while reading, without touching the stored text",
            "Offline StarDict dictionaries, with the online lookup as a fallback",
            "Import your own fonts, turn on hyphenation and set paragraph spacing",
            "Paged mode now honours Justify text and Paragraph indent",
            "Highlight export follows reading order and keeps multi-line notes intact"
        )
    ),
    VersionEntry(
        version = "v2.1.2",
        date = "Nov 2026",
        changes = listOf(
            "Anna's Archive downloads now run in the background - keep searching or leave the screen; a notification shows progress and opens the book when it's done",
            "Each result shows its download: waiting, downloading, in your library, or tap to retry",
            "Filter Anna's Archive results by language and type, and sort by newest, oldest or size",
            "Tap a result to see other editions of the same book and pick the one you want",
            "New \"Anna's Archive\" chip on the Search tab searches what you've typed"
        )
    ),
    VersionEntry(
        version = "v2.1.1",
        date = "Nov 2026",
        changes = listOf(
            "Search Anna's Archive for EPUBs and add them to your library in one tap (Library → + → Search Anna's Archive)",
            "If the site asks you to confirm you're a person, the check opens in the app; you shouldn't be asked again for a while",
            "Members can add their secret key (⚙ on that screen) to skip the check and use fast downloads; otherwise files come from LibGen",
            "Every download is checked against its fingerprint before it's imported",
            "The site changes addresses often: NovelForge tries the known ones and you can set a working mirror yourself"
        )
    ),
    VersionEntry(
        version = "v2.1.0",
        date = "Nov 2026",
        changes = listOf(
            "Archive imported books to free up space - the text is read back from the file when you open the book; progress, bookmarks and highlights are kept (Library → long-press → Archive)",
            "Settings → Storage - see the database size, archive all imported books at once, and compact to give freed space back to the device",
            "Library folder: \"Import new books archived\" switch for large folders",
            "Locate file - if an archived book's file has moved, point NovelForge at its new location",
            "Re-importing a book you already have links its file, so older imports become archivable"
        )
    ),
    VersionEntry(
        version = "v2.0.0",
        date = "Nov 2026",
        changes = listOf(
            "NovelForge is now signed with a proper release key. Updating from 1.9.0 or older needed a one-time reinstall (back up, uninstall, install, restore); later updates install normally"
        )
    ),
    VersionEntry(
        version = "v1.9.0",
        date = "Nov 2026",
        changes = listOf(
            "Sources are now plugins - each source is a small script that updates on its own, so website fixes no longer wait for an app release. Your library, progress and bookmarks are unchanged",
            "Source plugins screen (Settings → Source plugins) - remove sources you don't use, add plugin repositories, or install a plugin from a file",
            "Fixed PawRead novels not opening",
            "WuxiaClick works again after the site's redesign, with genre, tag and sort filters",
            "Fixed empty lists and search in Light Novel Translations",
            "Fixed a \"Text Mode\" entry in Primordial Translation's list",
            "WTR-Lab updated for the site's new chapter API (the site's human-verification step isn't supported yet)",
            "AllNovel, Graycity and LightNovelWorld: their sites are gone. They stay installed if you're updating, so their novels keep their place in your library, but new installs don't include them"
        )
    ),
    VersionEntry(
        version = "v1.8.1",
        date = "Sep 2026",
        changes = listOf(
            "Library folder - point NovelForge at a folder of books you already keep on this device and scan it for new files. Nothing in the folder is moved, renamed or deleted, so it's safe to share with another reader app",
            "Import several books at once instead of one file at a time",
            "Duplicate detection - the same file can no longer be imported twice, and books already in your library are recognised by title and author",
            "Removed books stay removed on rescan, with a menu entry to bring them back",
            "New Top/Bottom tap zone layout for page turning, for readers who can't comfortably reach the side edges (reader → tap centre → Tap Zones)",
            "Update prompt now offers to take you to Backup first"
        )
    ),
    VersionEntry(
        version = "v1.8.0",
        date = "Jul 2026",
        changes = listOf(
            "App-wide themes - Nord, Dracula, Gruvbox, Catppuccin, AMOLED, Sepia, Paper, Solarized, Navy and Grey, matching the reader palettes",
            "Custom app theme - pick your own background and accent color",
            "4 new accent colors (Pink, Indigo, Cyan, Amber) plus a custom accent seed",
            "App-wide font setting - apply any bundled font across the whole UI",
            "Home screen now shows a 3×3 grid of your latest novels",
            "New launcher icon - cursive Nf monogram in Dancing Script"
        )
    ),
    VersionEntry(
        version = "v1.7.0",
        date = "Apr 2026",
        changes = listOf(
            "Horizontal paged reading mode with swipe + tap navigation",
            "Auto-scroll mode - teleprompter-style continuous drift, tap to pause",
            "Quick settings bottom sheet (reading mode, fonts, themes, margins, transitions)",
            "Highlights & annotations - select text to highlight in 6 colors",
            "Page turn animations: slide, fade, page curl, none",
            "Volume key navigation for hands-free page turning",
            "New chapter update banner on novel detail screen",
            "Redesigned reading-stats share card",
            "Widget preview now renders correctly in the launcher picker",
            "Keep screen on toggle",
            "Configurable horizontal margins",
            "Configurable auto-scroll speed (20–200 px/sec)",
            "Fullscreen mode with dedicated button",
            "Minimal streak display on home screen"
        )
    ),
    VersionEntry(
        version = "v1.6.0",
        date = "Apr 2026",
        changes = listOf(
            "Pronunciation dictionary for TTS name corrections",
            "Reading stats dashboard with streaks and daily charts",
            "Chapter update checker with auto-download",
            "Offline filter and download/export range picker",
            "Library sorting (last read, title, chapters, added)",
            "Update badges on library cards",
            "Bookmarks and pronunciations included in backup",
            "6 new reader themes (Nord, Mocha, Dracula, AMOLED, Gruvbox, Catppuccin)",
            "Primordial Translation source added"
        )
    ),
    VersionEntry(
        version = "v1.5.0",
        date = "Mar 2026",
        changes = listOf(
            "M4B chaptered audiobook generation from exported audio",
            "Audio library with built-in player and speed control",
            "Per-chapter audio export with range selection",
            "Sleep timer for TTS (end of chapter, 15/30/45/60 min)",
            "Deep-link notifications for new chapter updates",
            "Bookmark system with notes and paragraph snippets"
        )
    ),
    VersionEntry(
        version = "v1.4.0",
        date = "Mar 2026",
        changes = listOf(
            "Sherpa-ONNX neural TTS engine (Piper, Kokoro, KittenTTS)",
            "Voice model downloader with per-model management",
            "Google TTS with 67+ voices across 24 languages",
            "TTS sentence highlighting and auto-scroll",
            "WPM-based reading time estimate per chapter"
        )
    ),
    VersionEntry(
        version = "v1.3.0",
        date = "Mar 2026",
        changes = listOf(
            "EPUB import for locally stored novels",
            "Chapter pre-fetching for instant navigation",
            "Inline dictionary lookup (6 languages)",
            "11 reader themes with one-tap selection",
            "8 reader fonts including OpenDyslexic"
        )
    ),
    VersionEntry(
        version = "v1.2.0",
        date = "Feb 2026",
        changes = listOf(
            "Backup and restore with full data export",
            "7 novel sources with search and browse",
            "Chapter download manager with bulk download",
            "Reading progress tracking with paragraph position"
        )
    ),
    VersionEntry(
        version = "v1.0.0",
        date = "Feb 2026",
        changes = listOf(
            "Initial release",
            "Novel browsing, search, and library management",
            "Offline reading with chapter downloads",
            "Basic reader with font size and theme controls"
        )
    )
)