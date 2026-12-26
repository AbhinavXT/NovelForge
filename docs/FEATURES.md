# Features

This is the long-form documentation for everything NovelForge does. It's organized by surface - reader, library, codex, audio, stats, settings - rather than by version, so it stays useful as a reference even after several releases.

If you just want a quick summary, see the [README](../README.md).

---

## Table of contents

- [Features](#features)
  - [Table of contents](#table-of-contents)
  - [First launch and the guide](#first-launch-and-the-guide)
  - [The reader](#the-reader)
    - [Saving your position](#saving-your-position)
    - [Previously in…](#previously-in)
    - [Tap zones](#tap-zones)
    - [Volume key navigation](#volume-key-navigation)
    - [Contents](#contents)
    - [Text replacement](#text-replacement)
    - [Offline dictionaries](#offline-dictionaries)
    - [Vocabulary](#vocabulary)
    - [Keep screen on](#keep-screen-on)
  - [Reading modes](#reading-modes)
    - [Scroll mode](#scroll-mode)
    - [Paged mode](#paged-mode)
  - [Themes and typography](#themes-and-typography)
    - [Themes](#themes)
    - [E-ink mode](#e-ink-mode)
    - [Reader fonts](#reader-fonts)
    - [Sizing](#sizing)
  - [Bookmarks and highlights](#bookmarks-and-highlights)
    - [Bookmarks](#bookmarks)
    - [Highlights](#highlights)
  - [The story so far](#the-story-so-far)
  - [Ask the book](#ask-the-book)
  - [Search](#search)
    - [Full-text library search](#full-text-library-search)
    - [In-book find](#in-book-find)
    - [Search all sources](#search-all-sources)
    - [Filters and grouping](#filters-and-grouping)
    - [Latest feed](#latest-feed)
    - [Charts and other titles](#charts-and-other-titles)
    - [Saved searches and watched tags](#saved-searches-and-watched-tags)
    - [Surprise me](#surprise-me)
  - [Recommended](#recommended)
  - [The codex](#the-codex)
    - [Character codex](#character-codex)
    - [The spoiler guard](#the-spoiler-guard)
    - [Relationship graph](#relationship-graph)
    - [Scanning](#scanning)
    - [Honest limitations](#honest-limitations)
  - [Library](#library)
  - [Loading screens](#loading-screens)
  - [Sources and downloads](#sources-and-downloads)
    - [Currently supported sources](#currently-supported-sources)
    - [Extensions](#extensions)
    - [Downloading chapters for offline](#downloading-chapters-for-offline)
    - [Merging sources](#merging-sources)
    - [Update checking](#update-checking)
    - [Search within a source](#search-within-a-source)
    - [In-app WebView](#in-app-webview)
    - [Komga and Kavita servers](#komga-and-kavita-servers)
    - [Import from another app](#import-from-another-app)
    - [Chapter list](#chapter-list)
    - [Search within a source](#search-within-a-source)
    - [In-app WebView](#in-app-webview)
    - [Komga and Kavita servers](#komga-and-kavita-servers)
    - [Import from another app](#import-from-another-app)
  - [Importing and exporting books](#epub-import-and-export)
    - [Import](#import)
    - [Library folder](#library-folder)
    - [Archiving imported books](#archiving-imported-books)
    - [Export](#export)
  - [Translation](#translation)
  - [Text-to-speech](#text-to-speech)
    - [System TTS](#system-tts)
    - [Piper](#piper)
    - [Kokoro](#kokoro)
    - [Character voices](#character-voices)
    - [Controls](#controls)
    - [Foreground service](#foreground-service)
  - [Pronunciation dictionary](#pronunciation-dictionary)
  - [Audiobook generation](#audiobook-generation)
  - [Audiobook playback](#audiobook-playback)
  - [Reading stats](#reading-stats)
    - [What's tracked](#whats-tracked)
    - [Display](#display)
    - [Share card](#share-card)
    - [Finish forecast](#finish-forecast)
    - [Privacy](#privacy)
  - [Continue-reading widget](#continue-reading-widget)
  - [Highlight of the day widget](#highlight-of-the-day-widget)
  - [Backup and restore](#backup-and-restore)
  - [Sync](#sync)
  - [Privacy](#privacy-1)
    - [App lock](#app-lock)
    - [Incognito mode](#incognito-mode)
  - [Settings reference](#settings-reference)
    - [Reader](#reader)
    - [Downloads](#downloads)
    - [Updates](#updates)
    - [TTS](#tts)
    - [Stats](#stats)
    - [Backup](#backup)
    - [About](#about)
  - [Things that aren't features](#things-that-arent-features)

---

## First launch and the guide

A fresh install opens with a welcome screen. It lists the sources in the official plugin repository with checkboxes; the ones that used to come built in are ticked. **Install and start** installs the ticked ones and opens the app. **Import a book** and **Restore backup** take you to the Library or Settings with the file picker already open. **Skip** (or Back) goes straight in. Updating from an older version never shows it.

**How it works** on the welcome screen (and **Settings → Reading → Guide** later) opens a one-page guide to where each feature lives. Back from it returns to the welcome screen.

---

## The reader

The reader is where you'll spend most of your time. The screen has three layers:

**The text** - paragraphs flow vertically (scroll mode) or horizontally as pages (paged mode). Long-press any paragraph to bookmark it or pull a highlight from it. Select text the normal way to copy or look it up in the inline dictionary, online or [offline](#offline-dictionaries).

**The chrome** - top bar (back, chapter title, contents, find, fullscreen toggle, auto-scroll, TTS) and bottom bar (previous chapter, settings, brightness, scroll-to-top, next chapter). Both can be hidden via the dedicated fullscreen button in the top bar.

**Edge gestures** - in both scroll and paged mode, drag vertically along the left edge (the outer 28 dp) to change the screen brightness; drag up for brighter. A small pill shows the level while you drag. Horizontal swipes still turn pages. Optionally (off by default, Quick Settings -> More) the right edge changes the font size, one step per 24 dp, 12 to 32, saved when you let go.

**Warm light** - Quick Settings -> More: an amber filter over the text, Off, On or Scheduled (default 21:00 to 07:00, across midnight), strength 10 to 80 %. It does not tint the bars or dialogs and is off in e-ink mode. Comics keep their own Warm filter.

**Ambient sound** - Quick Settings -> More: **Off, Rain, Brown or Pink** noise under your reading, with an **Ambient volume** slider. The sound is generated on the phone, so nothing is downloaded. It plays alongside [read-aloud](#text-to-speech) without pausing it, keeps playing with the screen off while read-aloud is playing, and stops when you leave the reader. It's one choice for the whole app, not per book.

**Progress line** - Quick Settings -> More: a thin line in the accent colour at the bottom of the text showing your place in the chapter or in the book, with ticks at the chapter's contents entries (or at each chapter when the book has 60 or fewer). **Status footer** adds "45 % - 6 min left" while the bars are hidden, and **Show time and battery** appends the clock (your 12/24 h format) and battery level to it. **Reading ruler** adds a translucent band about two lines tall over the text (scroll and paged); the band never blocks taps, swipes or selection; drag the grip at its right edge (or use TalkBack's Move up / Move down actions) and its position is remembered. These comfort options are app-wide and are not included in backups.

**Quick Settings** - a bottom sheet reachable from the palette icon in the bottom bar. This is where you change reading mode, font, theme, font size, line spacing, margins, page-turn animation, tap zones, and a few toggles. See [Settings reference](#settings-reference) for the full list.

### Saving your position

Reading position saves continuously as you scroll. Close the app mid-chapter, come back a week later, you'll be on the same paragraph. Position is per-novel, not per-chapter, so if you re-open a novel from the Library it goes to where you stopped.

The reader also tracks WPM (words per minute) over time and uses it to estimate "minutes left in this chapter" in the top bar. Estimates get more accurate the more you read.

### Previously in…

Open a book you haven't read for a week or more and a sheet catches you up before you carry on:

- **Where you stopped**: the paragraph you were on.
- **Who's been around**: the [codex](#the-codex) names mentioned most in your last three chapters.
- **Your highlights** from those chapters.

It only looks back, never ahead: a name that first appears after where you are is never shown. It's built from text already on your phone (downloaded chapters, imported books), and a section with nothing to show is left out. With none of the three to show, there's no sheet. It doesn't appear when you open the book at a particular spot from search, the codex or a highlight. **Continue reading** closes it.

### Tap zones

What a tap on the text does is configurable. Quick Settings → Tap Zones, four layouts:

- **Sides** (default, the classic behavior) - left 30% goes back, right 30% goes forward, the middle toggles the chrome.
- **Forward** - tap anywhere to advance; a center box toggles the chrome. Made for one-handed reading with either thumb.
- **L-shaped** - the top strip goes back, everything else goes forward, with a chrome toggle punched through the center. Familiar if you've used manga readers.
- **Off** - taps only show or hide the chrome, for swipe-and-volume-key readers.

The same zone geometry applies in both scroll and paged mode, so switching modes doesn't reshuffle your muscle memory. Every layout keeps some path to the chrome - you can't strand yourself in fullscreen. Buttons inside the text (and long-press selection) are separate gesture paths and always work regardless of layout.

### Volume key navigation

Off by default. Turn it on in Quick Settings → More → Volume Key Navigation. With it on:

- **Volume up** → scroll up (scroll mode) / previous page (paged mode)
- **Volume down** → scroll down / next page

Audio focus is handled correctly so phone calls, podcasts, and music keep working normally when you're not actively in the reader.

### Contents

The list icon in the top bar opens the book's table of contents, or its chapter list when it has none (web novels, plain text, and EPUBs imported by earlier versions of the app). The entry you're reading is marked, and the list opens scrolled to it. Tap an entry to go there: within the chapter on screen it just scrolls or turns the page; other chapters open at the entry's place.

### Text replacement

Change what the reader shows without touching the book: fix a name a translation keeps spelling three ways, swap a term you'd rather read differently, or remove a site watermark pasted into every chapter.

**Add one:** select the text → **Replace**, then type what to show instead, or leave it empty to remove the text. Choose **This book** (the default) or **All books**. To see, edit, or delete your rules: Quick Settings → **Text Replacements**.

Matching works like the [pronunciation dictionary](#pronunciation-dictionary): whole words only ("Li" doesn't match inside "Lisa"), any case, longest rule first, and one pass, so a replacement is never replaced again. Symbols are matched anywhere. The replacement follows the case of what it replaces: a rule "he" → "she" shows "She" at the start of a sentence and "SHE" in capitals. When a book's own rule and an all-books rule match the same text, the book's rule wins. Removing text also removes the space beside it, and a paragraph that ends up empty takes no space on the page.

**What it affects:** the text in both reading modes, in-book find (it searches what you see), and TTS, which reads the replaced text and then applies the pronunciation dictionary. Highlights you make on replaced text save the text you saw, and still land in the right place if you later change or delete the rule.

**Changing a replacement:** rules work on the book's own text, so selecting a word you already replaced and tapping Replace edits that rule instead of adding a second one.

**What it doesn't:** the stored text, so [library search](#full-text-library-search), the codex, chapter titles, and [EPUB export](#export) still see the original. Rules are included in [backups](#backup-and-restore).

### Offline dictionaries

Select a word and tap **Define**. Your offline dictionaries are checked first, and if none has the word it's looked up online in your [dictionary language](#settings-reference). With a dictionary that covers your book, lookups need no connection and send nothing anywhere.

**Add one:** Settings → Offline Dictionaries → **Add dictionary**. NovelForge reads the StarDict format: pick a single `.zip`, `.tar.gz`, or `.tar`, or select the `.ifo`, `.idx`, and `.dict` files together (`.idx.gz` and `.dict.dz` are fine, and `.syn` too if there is one). `.tar.xz` and `.tar.bz2` archives have to be extracted first. No dictionaries come with the app; [FreeDict](https://freedict.org/downloads/) has free ones for many language pairs.

When several dictionaries have the word, the sheet shows up to five entries from each, under the dictionary's name. Matching ignores case and surrounding punctuation, but not word endings: "houses" is only found if the dictionary lists it or maps it to "house" in its `.syn` file. Images and sounds in entries are skipped.

Dictionaries stay on this device. They aren't in [backups](#backup-and-restore), so keep the original file if you'll want it again.

**Names from the codex.** When the word you Define is a character, place or faction [the codex](#the-codex) knows, the sheet shows that first: what kind of name it is and the chapter it first appears in, with **Open in codex** to go straight to its entry (mentions and your highlights of it). The same [spoiler guard](#the-spoiler-guard) applies, so a name you haven't reached yet never shows. Selecting part of a name works too: "Wei" finds "Li Wei". The codex has to have been scanned for this to work.


### Vocabulary

Keep the words you look up. In the Define sheet, tap **Save word**: the word is saved with its definition, the book and chapter, and a sentence from that chapter that uses it. Tap again (**Saved to vocabulary**) to remove it. Saving a word you already have keeps the original card.

Library → the translate icon opens **Vocabulary**: every saved word, newest first. Remove one with the bin icon (there's an Undo).

**Review** (top right, with how many are due) runs through the due words as flashcards: the word and its sentence, **Show meaning**, then **Again** or **Got it**. Got it moves the word further out each time: 1 day, 3, 7, 14, then every 30 days. Again sends it back to the start and shows it once more before the session ends. New words are due straight away.

The sentence is the first one in the chapter that uses the word as a whole word, which may not be the exact spot you selected. Vocabulary is in [backups](#backup-and-restore).

### Keep screen on

Quick Settings → More → Keep Screen On. The screen won't dim or sleep while the reader is open. Auto-disabled when you leave the reader.

---

## Reading modes

Two modes. Switch between them in Quick Settings → Reading Mode.

### Scroll mode

Continuous vertical scroll, the default. The whole chapter is one long page; you scroll. Reaching the end of a chapter carries straight on into the next, up to 50 chapters in a row; after that, or if the next chapter can't load (offline, say), the chapter ends with Next and Previous buttons. Best for long reading sessions where you don't want to be interrupted by page-turns.

**Auto-scroll.** Tap the play icon in the top bar (next to the headphones icon) to start a continuous, teleprompter-style drift. The text scrolls down on its own at a configurable speed.

- **Tap anywhere on the text area** to pause. Tap again to resume.
- **Tap the play icon again** to stop entirely.
- **Speed** is configurable in Quick Settings → Auto-Scroll Speed (20–200 px/sec). Last-used speed is remembered across sessions.
- **Chapter end behavior:** auto-advances to the next chapter, then pauses for 2 seconds at the top of the new chapter before resuming. If there is no next chapter, auto-scroll stops.
- **Mutually exclusive with TTS** - starting TTS stops auto-scroll, and the auto-scroll button is disabled while TTS is playing.
- **Backgrounding the app** pauses auto-scroll. It does not resume automatically when you return - tap the screen to resume.

### Paged mode

Horizontal page-turn, like a real book. The chapter is split into discrete pages.

- **Swipe left/right** to turn pages, or tap according to your [tap-zone layout](#tap-zones).
- **Page-turn animation** is configurable in Quick Settings → Page Turn Animation: slide, fade, page curl, or none. None turns pages instantly from taps and volume keys too.

Auto-scroll is not available in paged mode (the button is hidden when paged is active).

---

## Themes and typography

12 themes, 8 fonts plus your own, all switchable from Quick Settings. Changes apply immediately and are saved per-app, not per-novel.

**Looks.** The row at the top of Quick Settings sets several things in one tap: **Paper** (the Paper theme, Literata at 18, justified and hyphenated, with a drop cap), **Night** (the dark theme, looser lines, left-aligned), **Focus** (wide margins, larger type, generous spacing) and **Compact** (narrow margins, small type, tight spacing, for more text per screen). A look only changes how the page looks, never the reading mode, tap zones or TTS, and every setting it touched can still be changed after. The chip stays lit while your settings match it.

**Drop cap.** A toggle in Quick Settings draws the first letter of each chapter's opening paragraph large, in scroll and paged modes. An opening quote mark stays its normal size, a chapter's own title line at the top of the text is passed over, and a paragraph that doesn't start with a letter gets none.

**Bionic reading.** A toggle in Quick Settings, under Drop cap, draws the first part of every word bold to guide the eye, in scroll and paged modes. It only styles the text, so search, highlights, bookmarks and read-aloud are unaffected, and it combines with drop cap and book formatting. Chinese, Japanese, Korean and Thai text is left as is.

**Cover colours.** A book's page in the app takes its accent colour from the cover: the Read button, tabs, links and download ticks. The colour is adjusted until it reads clearly on the current theme, and a grey or blank cover keeps the theme's own colour. Off in e-ink mode, and switchable in Settings → Appearance → **Colour book pages from their cover**.

### Themes

Four light:

- **Paper** - warm off-white, the default
- **Sepia** - beige with brown text, classic e-reader feel
- **Solari** - bright yellow paper
- **E-ink** - pure black on white, no greys for an e-ink screen to dither

Eight dark:

- **Dark** - dark grey background, white text
- **AMOLED** - pure black, true-black for OLED screens
- **Nord** - cool blue-grey, popular dev color scheme
- **Dracula** - dark purple-tinged
- **Gruvbox** - muted retro
- **Catppuccin** - soft pastel-on-dark
- **Navy** - deep navy blue
- **Grey** - neutral mid-grey

Each theme defines its own background, ink, and accent colors. The reading-stats share card uses its own pinned color scheme that doesn't follow the reader theme - by design, so shared cards look consistent across users.

### E-ink mode

For e-ink phones and tablets (Boox, Hisense, Bigme and similar). Settings → Appearance → **E-ink mode**:

- No screen transitions, no touch ripples
- Scroll-mode taps, volume keys, find and TTS follow jump straight to the spot instead of scrolling there
- Paged-mode page turns are instant

Turning it on also switches the app and the reader to the **E-ink** theme and the reader to paged mode with no page animation. You can change any of these afterwards. Turning e-ink mode off puts back the app theme, reader theme, reading mode and page animation you had before, except any you changed while it was on. Auto-scroll still scrolls smoothly, so it will smear on e-ink.

### Reader fonts

Eight fonts in three categories:

**Serif**

- Literata (default) - designed by Google for long-form reading
- Lora - calligraphic feel
- Merriweather - high-contrast, designed for screens
- Crimson Text - book-typography style

**Sans-serif**

- Source Sans 3 - Adobe's open-source sans
- Noto Sans - Google's universal sans

**Accessibility**

- OpenDyslexic - heavier bottoms on letters, designed for readers with dyslexia

**Monospace**

- JetBrains Mono - for the hell of it; some users like reading code-shaped text

**Your own fonts**

Quick Settings → Font → **Add font** imports a TTF or OTF file, which is picked at once and listed above the built-in fonts. Remove one with its delete icon; the reader goes back to the built-in font you had. Imported fonts stay on this device: they aren't in backups, so after a restore the reader uses the built-in font until you add yours again. Only the font's regular style is used, and bold and italics are drawn from it, as with the built-in fonts.

### Sizing

Quick Settings → Typography section:

- **Font size:** 12–32 pt, ±1 step
- **Line spacing:** 1.2× to 2.4×, slider
- **Paragraph spacing:** 0–32 dp, slider
- **Horizontal margins:** 8–40 dp, slider
- **Justify text**, **Hyphenate words**, **Paragraph indent:** toggles

All of these are saved per-app and apply in both scroll and paged mode. New novels open with your last-used settings.

Hyphenation is off by default. Words break by the rules of the book's language: an imported EPUB that names its language uses it, and anything else follows your device language. To change it, turn on hyphenation and tap **Book language** under the switch (library books only). The language is stored with the book, carried by backups and by moving to another source. Some languages have no hyphenation rules on Android. Headings are never hyphenated.

**This book only.** Quick Settings → **Font, size and theme for this book only** gives the book its own look: font, size, theme and colours, line and paragraph spacing, margins, justify, hyphenation and indent. Changes you make while it's on stay with this book; turn it off and the book goes back to the app's look. Reading mode, tap zones, volume keys and auto-scroll speed stay app-wide. The switch only appears for books in your library, and the book's look is included in [backups](#backup-and-restore).


---

## Bookmarks and highlights

### Bookmarks

Long-press any paragraph in the reader → "Bookmark" in the menu. A bookmark records:

- The novel and chapter
- The paragraph index
- A snippet of the paragraph text (for previews)
- An optional note you can edit later

Open the bookmark list from the novel detail screen. Tap a bookmark to jump to that paragraph in the reader.

**Chapter bookmarks.** In the chapter list, select chapters (see [Chapter list](#chapter-list)) and tap **Bookmark** to bookmark whole chapters. They show in the Bookmarks tab as **Ch. N (whole chapter)** and open the chapter at its start. Tap Bookmark again on bookmarked chapters to remove them.

Bookmarks are stored in the local database and included in [backup/restore](#backup-and-restore).

### Highlights

Select text the normal way (long-press → drag handles), then tap "Highlight" in the toolbar. Choose from 6 colors. The highlight persists across reads and is searchable from the novel detail screen.

Highlights are tied to the paragraph + offset within it. If a source updates a chapter and the text changes, highlights on changed paragraphs are preserved but may shift visually - the underlying offsets don't auto-correct because we can't tell whether the change is meaningful or cosmetic.

Highlights are included in backup/restore. To take them elsewhere, Library → long-press a novel → ⋮ → **Options** → **Export highlights & notes** shares a Markdown file with your highlights, their notes and your bookmark notes, in reading order under each chapter. They're also cross-referenced by [the codex](#the-codex) - open a character and see every line you've marked about them.

**Export to Obsidian / Markdown.** On the Highlights screen, ⋮ → **Export … to Markdown**. With a book chosen in the filter chips it saves one `.md` file where you pick; with **All books** it asks for a folder and writes one file per book. Each note has front matter (title, author, source, exported date), a heading per chapter, every highlight as a `>` quote, your note under it, and a tag such as `#highlight/yellow`.

**Send to Readwise.** Paste your own access token in Settings → **Readwise** (stored encrypted on the device, left out of backups; **Check token** verifies it). On the Highlights screen, ⋮ → **Send … to Readwise** uploads the chosen book's highlights, or all of them, to your Readwise account in batches. Nothing is sent unless you tap it, and only to readwise.io.

**All highlights.** The quote icon at the top of the Library opens every highlight in your library, newest first, with chips to narrow it to one book. Tap one to open the reader at it. On the home screen, **From Your Highlights** shows one past highlight a day, a different one each day. Its share icon makes a quote card of it (see below), and the [Highlight of the day widget](#highlight-of-the-day-widget) shows the same highlight on your home screen.

**Quote cards.** The share icon on a highlight in that list turns it into a picture: the line, the book and its author, in one of three looks (Paper, Night, or Accent, which takes the highlight's own colour). **Share** hands a 1080-pixel-wide PNG to any app. Long highlights get smaller type, and past about 600 characters the line is cut at a word with an ellipsis.


---

## The story so far

An optional written summary of the book up to your place, for when you come back to it. It needs an AI engine with your own key (Settings → Translation); the on-device translator doesn't count, and without one the button isn't shown.

Open it from the notes icon at the top of a library book's page, or from the recap sheet that greets you after a week away. Nothing is sent until you tap **The story so far**. The app then sends your provider the text of the chapters you've read, most recent first up to about 24,000 characters and never anything past your reading position, and shows a few bullet points and a "Where you left off" line. It reads from chapters stored on the phone, so a book with nothing downloaded has nothing to summarise.

## Search

Two ranges inside your books: your whole library, or the chapter in front of you. To find a book online, [search all sources](#search-all-sources).

### Full-text library search

**Open it:** Library → the search-in-books icon in the header (distinct from the title filter field below it).

Every downloaded chapter is indexed on-device the moment it's downloaded - imports, deletions, and re-downloads keep the index current automatically, with no background service. Type a name, a phrase, half a memory:

- Results are grouped by book, with the matching text bolded in a snippet of context.
- The last word you type matches as a prefix, so results appear while you're still typing ("cultiv" matches "cultivation").
- Tap a result and the reader opens **at that paragraph**, not just that chapter.

Only downloaded chapters are searchable - the index is built from what's on your device, which is also why it works on a plane. [Archived](#archiving-imported-books) books are left out until they're opened again. Results are capped at 200 hits per query; if a common word maxes that out, add a second word.

### In-book find

**Open it:** the find icon in the reader's top bar. The top bar swaps for a find bar: a text field, a match counter, next/previous arrows, and close.

- Every occurrence on the page gets a subtle mark; the active match is emphasized so it's visible on any theme, light or AMOLED.
- Next/previous wrap around, and the IME's search key also advances.
- Works in both reading modes. In scroll mode it searches everything currently loaded - including next chapters that infinite scroll has stitched in. In paged mode it searches the current chapter and turns pages to each match.
- Minimum two characters; closing the bar clears all marks.

One quirk to know: while TTS is playing, the paragraph currently being read aloud shows the spoken-sentence highlight instead of find marks. Everywhere else on screen, find wins.

For the whole book at once, use library search - in-book find is deliberately close-range.

---

### Search all sources

**Open it:** Search tab → **All sources**, then type and search.

Every installed source is searched at once, and each source's results appear as soon as that source answers, so the quick ones show within a second or two while the rest are still working. A line at the top counts how many sources have answered. Pinned sources are searched first and their results sit at the top; the others appear in the order they arrive, so a group doesn't jump once it's on screen.

The source picker has a language filter, and a long-press on a source excludes it from Search all sources. A toggle at the top of Search all sources switches between **All** and **Pinned only**.

A second row of chips, **Novels & comics**, **Novels** and **Manga & comics**, chooses which kind of source is searched: the others are skipped, not hidden, so a narrower search is also faster. Your Komga and Kavita servers count as manga and comics. A source whose type can't be read (a plugin that failed to load) is only searched under **Novels & comics**. The choice is remembered and changing it re-runs the current search.

A source gets 10 seconds. One that is slow, down or broken never holds up the rest: it's listed under **Couldn't search** at the bottom with the reason and a **Retry**. A site that asks for a Cloudflare browser check is listed with **Open** instead, which switches to that source and runs the same search there, where the check can run. Sources with nothing for the query are counted in one line rather than listed. Typing a new search cancels the old one.

### Filters and grouping

**Grouping.** Copies of the same book from several sources show as one card with an **N sources** chip. Tap it for a picker listing each source, its chapter count when the source gave one, and whether it is in your library. Books match on content type and title; if the authors clash they stay apart. Groups never move while sources are still answering. A **By title / By source** toggle switches to the old per-source lists and is remembered.

**Filters.** **Completed only**, a **minimum number of chapters**, and genres to **include** or **exclude**. Only what a source actually returned is filtered: MangaDex, Wattpad, AO3 and your Komga servers send status, chapter counts and genres (plugin API 7); other sources may not. Results without that detail are listed in a separate **unknown** section, or hidden with a toggle that shows how many. **Check details** fetches the book pages of up to 20 shown results to fill the gaps, only when you tap it. Your filters are remembered, and while any are active a **Filters on, N hidden** row with a **Clear** button stays visible.

### Latest feed

**Open it:** Search tab → **Latest**.

One horizontal row of covers per source: your pinned sources, or with none pinned the 8 you used most recently (sources you excluded from search are never shown). A source with a "latest" or "recently updated" sort shows that list; one without shows its Popular list, and the row says which. Rows fill in as sources answer, with the same 10-second limit and a few sources at a time as in [Search all sources](#search-all-sources); a slow, broken or Cloudflare-blocked source gets a **Retry** or **Open in WebView** on its own row and never holds up the others. Nothing is requested until you open the screen; the result is kept in memory for the session, and the refresh button fetches again.

**Popular mode.** A toggle on the Latest feed merges the installed sources' popular lists into one ranking. A book listed by several sources is one entry, ordered by how many sources list it, then its best position. The ranking updates as sources answer, and the mode is remembered.

### Charts and other titles

Both are **off by default**. Turn them on in Settings → Discovery → **Public catalogs (AniList, MangaUpdates)**. With the switch off, nothing is ever sent to either service and the buttons say so.

- **Charts.** Open Charts from Search. Pick manga, manhwa, manhua or light novels, and trending, top, or new this season (AniList) or this week and month (MangaUpdates). **Find on my sources** on an entry searches your installed sources for it. Charts are cached for 6 hours.
- **Try other titles.** In Search all sources, this looks up other names of the book you searched and searches your sources for up to three of them; the results fold into the same book groups. On the book page, **Find elsewhere** opens a search for the book straight away; with public catalogs on it waits up to four seconds for other titles first, and ignores repeat taps meanwhile. Lookups happen only on that tap and are cached for 30 days.

Requests are anonymous: no account, and only the chart type or the one title being looked up is sent. Nothing about your library, likes or reading history. Your recommendations still come only from your own sources.

### Saved searches and watched tags

In Search all sources, **Save this search** keeps the query, the content type and the current filters; on a tag page, **Watch this tag** does the same for the tag. **Saved searches** lists them (up to 10). Once a day, on Wi-Fi by default and with the battery not low, using the same download-rule schedule, they are re-run against your sources and one notification reports new matches, after your saved filters are applied. The first run of a new search only records what already exists. Saved searches are included in [backups](#backup-and-restore).

### Surprise me

A **Surprise me** chip on Search and on tag pages picks one random book from your installed sources (the selected source's popular list, or a random source of the current type in all-sources mode; on a tag page, from that tag's results). Books already in your library, merge members, liked books and Not interested ones are skipped. It never uses the public catalogs.

## Recommended

Home has a **Recommended** section with one row for novels and one for manga and comics. Each card says why it is there: "Because you read ...", "Because you liked ..." (when the book behind it is one you liked), "By ...", "Popular in ..." or "New on ...". Tap a card to open its page, as you would from Browse. Long-press a card (or use its **Not interested** accessibility action) to hide that title; a snackbar offers **Undo**. Titles already in your library, merged into a book, or marked Not interested never show, and books in hidden categories are never used or shown. Refresh favours picks you have not seen recently (a card counts as seen once half of it has been on screen): cards that were on screen but ignored drop down the list for about three weeks and then come back, while opening a card keeps it in play.

Suggestions are worked out on this phone from your installed sources only: nothing is sent to an outside service. Until you tap **Find recommendations** nothing runs; after that a daily refresh runs in the background, and the refresh button in the section header runs one now (it shows a spinner while it works). If a refresh finds nothing, Home says so and shows when it last ran.

**Likes:** tap the heart on a book's page (novels and manga) to like it; liking a book that isn't in your library does not add it. Long-press a Recommended card on Home for **Like** or **Not interested**; either removes the card. A like stays when you remove a book from your library, and goes with it when you add it again. Liked books count strongly toward Recommended, are used to find similar titles and are never suggested back. Likes are included in backups; likes on books in your library also sync, while likes on books outside it stay on this phone. They take effect on the next recommendations refresh.

**Collapse:** the arrow next to the Recommended title hides both rows; the choice is remembered.

**Ratings:** books in your library show five stars under the Read button. Tap a star to rate 1 to 5; tap the current star again to clear it. 4 and 5 stars count toward Recommended (5 as strongly as a like), 1 and 2 stars count like a dropped book unless you liked it, and 3 stars changes nothing. Library sort **Rating** puts the highest rated first and unrated books last. Ratings are kept in backups and sync; when two devices rate the same book differently, the one that syncs last wins.

**More like this:** on a book's page, above the chapter list, **More like this** looks for similar titles from your installed sources, using the same rules as Recommended (no library books, no blocked genres or languages). It runs only when you tap it, since it goes online. Results are remembered for a week (and filtered by your current library, likes, blocked genres and languages), so the row shows straight away next time; the refresh icon looks again, and if that fails the old results stay. Tap a cover to open that book.

**What next:** after the last chapter of a book that is over (an imported book, or one its source calls completed), a **What next** card shows **More like this**, loaded from cache or on tap. It appears at the end of scroll mode, as a last page in paged mode and after the last page of the comic reader. Ongoing books get no card.

**Tags:** a book's page shows its tags under the synopsis: genres from the source, or an EPUB's subjects and a comic's ComicInfo genres and tags when you import it (up to 12 shown, tap +N for the rest). Tap a tag to open its page: the books in your library with that tag (same type), and **Search sources** to find more on your installed sources, using each source's genre filter where it has one and a search otherwise. In the Library, the **Tags** button filters by tag and shows how many of your books have each.

In **Settings > Recommendations**: show on Home (off removes the section and clears the suggestions), refresh only on Wi-Fi (on by default; applies to the automatic daily refresh, while **Refresh now** and the Home refresh button use any connection), include adult sources (off by default), **Refresh now**, **Languages** (pick the languages of your sources to show; none picked shows all, a source with no language always shows, and cards in other languages leave Home at once), **Blocked genres** (pick genres from your library and past suggestions, or type another; books with a blocked genre never show, and cached cards disappear from Home at once), **Clear "Not interested" list**, and the last-run line.

Your own Komga and Kavita servers are not used for suggestions. Suggestions also use the genres stored for each book where the source provides them (plugin API 5 adds optional genres and related titles; older plugins keep working). [Backups](#backup-and-restore) include genres and the Not interested list.

---

## The codex

The feature for the question every long-series reader asks: _"wait - who is this again?"_

**Ask about a character** (optional). If you've set up an AI engine with your own key under Settings → Translation, a character's entry gets an **Ask about <name>** box with three ready questions. The answer is written by your AI provider from the passages that mention the name in chapters you've already read, and nothing past your place in the book is sent. Without an AI engine set up, the box isn't there and nothing leaves the phone.

**Open it:** novel detail screen → the codex icon in the top bar.

### Character codex

NovelForge scans your downloaded chapters and builds an index of every recurring name - characters, but also places and factions ("Azure Cloud Sect" is codex-worthy too). The list is ordered by how often each name appears, with a filter field on top.

Each entry shows:

- **First appearance** - "since Ch. 4", so you know how long they've been around
- **Mention counts** - total occurrences and how many distinct chapters they appear in
- **A presence sparkline** - the shape of their presence across the whole book at a glance: introduced early, vanished for 400 chapters, back for the finale arc
- **Every mention** - chapter by chapter, each with a snippet. Tap one and the reader opens at that exact paragraph.
- **Your highlights** - any highlight whose text mentions the name is surfaced on their entry

Detection is heuristic and runs entirely on your phone: capitalization patterns, multi-word name merging ("Elder Chen", "Old Man Zhao"), stop-word and generic-title filtering. No cloud, no model download, no network.

### The spoiler guard

The codex cannot spoil you, and that's structural rather than a filter you have to trust:

- The list hides any entry whose first appearance is past your current reading position - a character you haven't met **doesn't exist yet**.
- Mention lookups are capped at your position in the query itself - a character you have met can't leak future scenes.
- The guard is on by default whenever you have reading progress, and toggleable when you _want_ to peek. The chip shows exactly where the cutoff sits ("up to Ch. 312").

### Relationship graph

**Open it:** the graph icon in the codex top bar.

Who appears with whom, drawn as a live map. Characters are nodes sized by how often they appear; two characters are connected when they share chapters, with the line's weight showing how many. The layout is force-drawn, so factions cluster together and loners drift to the edges - the protagonist's web is usually unmistakable at a glance.

- **Tap a character** to select them: their bonds light up, everything else dims.
- **Tap a second character** for the pair view: every chapter the two share, each one tap from reading the scene (the reader opens at a paragraph mentioning both, when one exists).
- **Pinch to zoom, drag to pan.** Node and label sizes stay constant while zoom spreads the layout, which keeps dense books readable.

The graph is built only from chapters behind your bookmark - the same spoiler guard as the codex - so it literally grows as you read. Finishing an arc redraws the map.

To stay a map rather than a hairball, the graph shows the top 25 characters and the 60 strongest bonds, and ignores pairs that share fewer than 2 chapters.

### Scanning

The first visit to a novel's codex offers a scan. Scans are:

- **On-device and streaming** - chapters are processed one at a time, so even a 2,000-chapter novel never strains memory. A progress bar shows chapter N of M.
- **Incremental** - the app remembers the highest chapter scanned per novel. Hitting refresh after downloading new chapters processes only the new ones.
- **Rebuildable** - a full rebuild is offered from the empty state, useful after re-downloading chapters with fixed text.

Mentions, snippets, and the graph's bonds aren't stored - they're served live by the same full-text index that powers library search, so there's nothing to go stale.

### Honest limitations

- Name detection is English-oriented. Romanized translations (the typical web novel case) are the sweet spot; untranslated CJK text won't tokenize.
- Name variants are separate entries: if a translator writes "Xiulan" in some chapters and "Xiu Lan" in others, the codex sees two people. Merging variants is on the roadmap.
- Detection is heuristic, so the occasional non-name sneaks in (chapter-title words, frequently capitalized phrases). The mention list makes these easy to identify - and they tend to rank low.

---

## Library

The library is your collection of novels you've added. Find it in the bottom navigation bar.

**How it looks:** the icon at the top right cycles through List, Grid and Shelf. **Shelf** lays your books out as spines on shelves. In the grid, **Covers: Small / Medium / Large** sets how many fit across (4, 3 or 2 on a typical phone). **Style: Comfortable / Compact / Cover only** picks where the title goes: under the cover, over a shadow at the bottom of it, or nowhere (the title is still read aloud by screen readers). **Group by: Categories / Source / Reading status / Type** changes the chip row: Categories shows yours, the others show groups worked out from your books (an imported book is under Imported, a book whose source is no longer installed under Unknown source), each with a count. Every book you've opened shows how far you are: a bar along the bottom of its cover in the grid, a bar with "12 / 340" in the list, and a check once you've finished it.

**Adding a novel:** browse a source (Search tab → pick a source → search/browse), tap a novel, tap "Add to Library". Or import an EPUB (see below).

**Sorting:** sort by last read, recently added, title, chapters, unread count (most unread first) or latest chapter (the book most recently updated first: new chapters found, or imported). The sort chips sit under the filters.

**Filters:** besides the reading-status chips, **Unread** keeps books with chapters past your reading position (a book marked Completed counts as fully read) and **Downloaded** keeps books with chapters you downloaded on purpose. Chapters kept only as a temporary reader cache do not count.

**Selecting several books.** Long-press a book to start selecting; tap more to add or remove. The selection bar offers select all, invert, **Categories** (a checkbox per category, with a mixed state when only some of the selected books are in it), **Status**, **Mark read** and **Mark unread** (both ask first), **Download unread** (skips imported and archived books) and **Remove from library** (asks first). The single-book actions (Set status, Move to another source, Export, Archive and the rest of the old long-press menu) are under **Options** in the bar's menu when exactly one book is selected. Back or the X ends selection.

**Count badges:** a small pill on the top-left of each cover shows how many chapters you have left to read. A second pill, off by default, shows how many chapters are downloaded. Turn either on or off under **Badges** in the library display options; both settings are remembered.

**Group by:** the Group by chips (Categories, Source, Reading status, Type) remember your choice between launches.

**Update one category:** Library, Categories **Edit**, then the refresh icon on a category row checks only that category's titles for new chapters.

**Hidden categories:** in the same Categories dialog, the eye icon hides a category. Titles in at least one hidden category, and the hidden category's chip, are left out of the library until you reveal them with the top-right menu, **Show hidden**. Revealing asks for your fingerprint, face or screen lock; with no screen lock set it reveals without asking, and the dialog says "Hidden, not locked". They stay revealed until the app goes to the background, or until **Hide again**. A title also in a visible category is still hidden; deleting a hidden category unhides its titles. While the library is not revealed, Manage categories lists only visible categories, so hidden names cannot be seen, unhidden or deleted without the lock; when that list is empty it says hidden categories are listed there while the hidden library is shown. Hidden titles are also left out of Home and Continue reading, the home widget, the Continue reading Quick Settings tile and app shortcuts (always, even while revealed), History, Updates, Failed updates, Downloads and library text search, and their names stay out of update and download notifications. The app's recent-apps thumbnail is hidden while they are revealed. Global source search can still show a title you have in a hidden category. Reading stats still count them and they still sync and back up.

**Reading lists:** share a category (its menu) or the library selection (selection bar) as a reading list: a JSON file and a plain-text list through the share sheet. Local files and books from your own Komga or Kavita server share only title, author and type. **Import reading list** (Library menu) reads such a file, finds each book by its source link when that source is installed, otherwise by title search, and shows a preview. Nothing is added until you confirm, and books already in your library are marked and not added again.

**Searching inside books:** the search-in-books icon in the header opens [full-text search](#full-text-library-search) across everything you've downloaded. The filter field below it matches titles only.

**Update badges:** when a source has new chapters since you last opened a novel, the library card shows an "N new" badge. Tap into the novel and the new chapters are at the bottom of the chapter list.

**Continue reading card:** the home screen shows the most-recently-read novel at the top with a single tap to resume. Below it, a 3-cover strip of your library. Audiobooks you are partway through appear in Continue reading too, marked **Audiobook**, and open the player.

**Read it again:** a Home row, below From Your Library, of books marked Completed that you last read more than 60 days ago: liked ones first, then the longest-unread, up to 10. It is hidden when there are none.

**Liked filter:** the **Liked** chip (after the status chips) shows only books you liked with the heart. Reading stats show how many liked books are in your library.

**Status:** every book can have a status: Reading, Plan to read, On hold, Completed or Dropped. The filter chips under the search field show one status at a time. Long-press a novel to select it, then use **Status** in the selection bar to change it (or **Options** → **Set status** with one book selected). The app also sets a few for you: opening a book that has no status, or is Plan to read, makes it Reading; reaching the end of the last chapter makes it Completed, but only for an imported book or one its source calls complete, never an ongoing web novel. A status you chose yourself (On hold, Dropped) is never changed. Books you read before statuses existed show under Reading.

**Moving to another source:** when a source dies or falls behind, select the novel (long-press) → ⋮ → **Options** → **Move to another source**. NovelForge searches your other sources for the title (you can edit the search), you pick the match, and it shows what will happen before anything changes: how many of your chapters exist there, matched by chapter number, and where you'll continue. Your place, bookmarks, highlights, categories, stats, status, the book's own look and its text replacements move with it. Downloaded chapters don't: the new source's text is different, so download them again. The codex is cleared and rebuilds on the next scan. A bookmark in a chapter the new source doesn't have moves to the nearest chapter, the same way your place does, and opens at its top. Bookmarks left behind by a move in 2.3.0 are fixed the same way when you update. A highlight in such a chapter keeps its old chapter, since it marks words in that chapter's text: it still shows in lists, but can't open the reader. Only shown for books from an installed source.


---

## Loading screens

Lists and book pages that are still loading show grey blocks shaped like what's coming instead of a spinner, with a moving sheen. In e-ink mode the blocks are still and outlined.

## Sources and downloads

NovelForge connects to publicly-accessible web novel sites. The app fetches the page, parses out the chapter content, and renders it in your chosen reader settings.

### Currently supported sources

Every source is a plugin: a small JavaScript file that NovelForge runs in a sandbox. A fresh install has no sources: nothing is installed until you choose it, and the Browse and Search screens show **Get extensions** until then. Importing and reading your own books needs none.

Four are included in the app, so they install from **Settings → Extensions → Available** without a download, and installed ones stay updated from [NovelForge-plugins](https://github.com/AbhinavXT/NovelForge-plugins):

- Royal Road
- Primordial Translation
- WTR-Lab
- WuxiaClick

If you restore a backup (or sync a library) with novels from one of these four, it is installed automatically, unless you removed it yourself.

The rest install from the same repository in **Settings → Extensions → Available**: ReadNovelFull, FreeWebNovel, LibRead, NovelFull (novelfull.net and novelfull.com), PawRead, FanMTL, HiraethTranslation, Light Novel Translations, Inori (lnori.com), MtlNovel, NoBadNovel, Novel Light, Ranobes, ReadFrom.Net, ReadHive, SonicMTL, Wattpad and WuxiaBox. Manga and manhwa sources: MangaDex, Weeb Central, Mangapill, Manganato, Asura Scans, Flame Comics, Hive Toons, Vortex Scans, Rizz Fables, MangaRead and WEBTOON, plus 15 Madara and MangaThemesia sites: ManhuaPlus, Mangasushi, S2Manga, LH Translation, ManhwaReads, KS Group Scans, MangaEclipse, Tritinia, Lagoon Scans, Aster Scans, Rackus Reads, Scythe Scans, Akaza Scans, Rokari Comics and Thunder Scans. Each of these manga sources has a **Site address** setting for when the site moves (adult ones stay hidden until **Show NSFW** is on). Novels already in your library from one of them open again once it's installed.

Writing a plugin is documented in [PLUGINS.md](PLUGINS.md).

### Extensions

**Settings → Extensions** manages your sources. A badge on the entry shows how many updates are waiting. It has three tabs:

- **Installed** lists your sources. Each row has **Update** when there is one, a gear for the source's own settings (only when it has any), and an uninstall button. Uninstalled sources leave their novels in your library; they just can't be refreshed or read online until you install the source again.
- **Available** lists what the repositories offer, with **Install**. **Filter by name or language** narrows the list, a language menu defaults to **All languages**, and **Show NSFW** (off by default) reveals adult sources.
- **Updates** lists newer versions. **Update all** installs them in one go; **Refresh repositories** checks now.

Add other repositories with the repository button (paste an `index.json` address; plain http works, but such a repository is never verified, and a repository whose https index redirects to http is rejected), or install a single plugin with **Install from file** and a `.js` file. The official NovelForge-plugins repository and the four bundled sources are trusted. Anything else asks first: a dialog says the plugin runs code from that source on your device, and nothing from it runs until you tap **Install and trust** (or **Trust and run**). Until then it sits under **Needs your approval**. If a plugin's file changes after you approved it, it stops running and shows **File changed since install**; **Reinstall** to trust the new copy, or uninstall it.

Third-party plugins are labelled **Third-party** with the host they came from (or **From file**). A repository that fails to load shows its error with **Retry**, and same-named plugins are told apart by host. A plugin that needs a newer app than yours is listed in Available with a disabled **Needs a newer NovelForge** button.

Updates from a repository other than the one a plugin came from ask for confirmation before switching, and **Update all** lists those and lets you include or skip them. Updates to third-party plugins are never automatic. **Check in background** (on the Updates tab) looks for plugin updates about twice a day and sends a notification; it never installs anything by itself.

A source's gear opens its settings page (mirror domain, adult content, and so on, as the plugin defines them), with **Reset to defaults** in the menu.

### Downloading chapters for offline

From a novel's detail screen: **Download All** (or **Download Remaining**) takes everything, the arrow beside it offers **Next 5 / 10 / 25 unread** counted from where you are in the book, and **Range** above the chapter list takes any span of list positions (1 is the first chapter in the list). A single chapter has its own download icon. Downloading from a book that isn't in your library adds it, because that is where the text is kept.

Downloads go into a queue that runs in the background: you can leave the screen or the app, and a notification shows "9 of 10" with **Pause** and **Cancel**. The queue is saved, so it carries on after the app is closed or the phone restarts. A chapter that fails is tried three times, then marked failed and skipped. **Settings → Downloads** shows the queue (pause, resume, cancel all, remove one chapter, retry one failed chapter or all of them) above the space each book uses. A series' ⋮ menu has **Move to top** and **Cancel this series**, and the queue's ⋮ menu sets **Sources at once** (1, 2 or 3; different sources download in parallel, never two chapters of the same source). The storage list sorts by size or title, long-press selects several books to delete their downloads together (imported books are never touched), and a line shows the temporary reader cache with **Clear**. **Settings → Download over Wi-Fi only** makes the queue wait for an unmetered connection.

**Sites that ask for a browser check.** When a source that loads through the browser (or any source behind Cloudflare) answers a chapter with a browser check, that chapter isn't counted as a failed try and the rest of that source's chapters wait while other sources keep downloading. On the Downloads screen the queue names the source and offers **Open site** (pass the check yourself, then come back and the chapters go back in line), **Load through browser and retry** (for a plugin with that setting off) and **Retry**. Held chapters don't show as queued and aren't restarted on app launch or by update checks; tapping Download on the book again also releases them. The finished-downloads notification says how many chapters need a browser check, and tapping it opens Downloads. Nothing is solved or bypassed in the background. Comic sources that load through the browser also fetch page images that way when the app's own request is refused or isn't an image: it tries the normal request first, then asks the browser (from the image site's own page, so a site that insists on being the Referer may still refuse, and an image host that redirects to a different host can't be read this way; images through the browser are limited to 10 MB), and a check that can't be passed holds the chapter like a text one. The online comic reader gets the same fallback.

**Delete chapters after reading** (Settings, off by default) frees space as you go: when you move on to the next chapter, the downloaded text of the chapter before the one you just finished is cleared, so going back one chapter still works offline. Chapters you highlighted, bookmarked or translated are kept, imported books are never touched, and jumping around from the chapter list deletes nothing.

**Deleting one chapter's download** (manga from a source: tap the green downloaded tick). The chapter counts as deleted at once (the counts drop) but its row stays where it is, dimmed, with an inline **Undo** button in place of the tick (even under the Offline filter), and a snackbar offers **Undo** too, for about 5 seconds; the pages are only deleted when it runs out, and then the row leaves the Offline list. Deleting several in a row shows one Undo that restores all of them. Leaving the screen does not cancel the delete.

**Read chapters are dimmed** in the chapter list: every chapter before the one you are in shows its title in a fainter colour, so the unread ones stand out. This applies to books and comics.

**Chapter order** (arrow button on the filter row above the chapter list): flips the list between oldest first and newest first. The choice is remembered per book. It changes only how the list is shown; Continue, downloads and the reader still follow chapter numbers.

**Comic resume button.** On a comic, the button under the cover says where it will open: **Continue Ch. 12 · p. 7** from your saved position, or **Start Ch. 1** before you have read anything. Books keep Read and Continue.

### Chapter list

**Selecting chapters.** Long-press a chapter to start selecting; long-press another to select the range between. The bar offers **Download**, **Delete download** (with Undo), **Bookmark**, **Mark read up to here**, **Mark unread from here** and **Start reading here**.

**Filters.** Unread, Downloaded and Bookmarked narrow the list. They are remembered per series.

**Chapter titles.** The Display chip in the chapter list chooses Title and number (the default), Number only (rows read "Chapter N") or Title only. It applies to every book and comic; a chapter with no title always shows its number. **Group by volume** (same dialog) adds a header before each volume named at the start of chapter titles ("Volume 2", "Vol. 2", "Book II"); it needs at least two volumes and follows the list order.

**Sorting.** The sort options in the chapter list switch between source order (the default), chapter number and, when the source gives upload dates, upload date (chapters without a date first), with a newest-first or oldest-first toggle. It is remembered per book and changes only how the list is shown: reading order, Next chapter, downloads and your position are not affected.

**Decimal chapter numbers and upload dates.** When a source declares them, a chapter row's badge shows the real number (a chapter 1.5 shows "1.5"; whole numbers show no ".0") and a small line under the title shows the upload date in your phone's short date format. The chapter search finds decimals ("12.5"). Books whose source gives neither look as before. Decimals appear only in the chapter list for now; Continue, the Updates feed and the reader header still use the plain chapter count.

**Mark read and unread.** Long-press a chapter for **Mark read up to here** or **Mark unread from here**. This moves only your reading position, not downloads. Marking the last chapter read sets the book to Completed. A series you only marked, and never opened, does not appear in History or Continue reading.

**Download next unread** (the ⋮ menu and the download button on a book's or comic's detail screen): download the next 5, 10 or all unread chapters, counting the chapter you are in.

**Duplicate warning.** Adding a title whose name matches one already in your library asks first: **Open it**, **Move it here** (migrates the existing book to this source) or **Add anyway**. Only the title is compared.

**Change cover.** ⋮ → **Change cover** picks your own image (JPEG, PNG, WebP or GIF, up to 15 MB); **Reset cover** returns to the source's. A custom cover is included in backups. In a manga reader, long-press a page → **Set as cover** uses that page (only for pages stored on the phone).

**Open in WebView.** ⋮ → **Open in WebView** opens the title's page on its site in the [in-app WebView](#in-app-webview). Not offered for Komga and Kavita servers.

**Delete read chapters** (the ⋮ menu on a book's or comic's detail screen). Removes the downloads and the temporary reader cache of every chapter before the one you are in, after a confirmation that shows how many. Chapters with highlights, bookmarks or a saved translation are kept. Your reading progress stays, and the chapters can be downloaded again. Imported books and comics are never touched, because their stored text or pages are the only copy.

Downloading also feeds the rest of the app: downloaded chapters are what full-text search indexes and what the codex scans. More downloads, smarter app.

### Merging sources

One book, several sources: when a source is missing chapters or goes down, add another source to the same book instead of moving to it. Open a novel from a source (in your library), then ⋮ → **Merge with another source...**. NovelForge searches all your sources for the title (you can edit the search; results already in your library are marked), you pick the match, and a preview shows the chapter counts before and after (for example "Royal Road 200 ch + NovelBin 350 ch → 352 chapters (198 shared, NovelBin adds 152)"), how many chapters without a number won't be shown, and a warning when the other source's chapters can't be lined up by number (then there is no Merge button).

- **How chapters line up.** Chapters are matched by their chapter number (the source's own, else the number in the title). Each chapter is read from the first source in priority order that has it. Chapters of a lower source that have no number are hidden, unless you have downloaded, bookmarked or read in them. Title, cover, description and status come from the first source.
- **If the other book is in your library.** It is folded into this one like a source move: your furthest progress, bookmarks, highlights, stats, categories, text replacements and downloaded chapters join this book, and it is removed from your library here and on synced devices. If this book already has some of those chapters downloaded, the preview of the merge asks "N downloaded chapters will be discarded. Merge anyway?" before anything changes.
- **The Sources sheet.** A merged book shows its sources on its detail screen (for example "Royal Road + NovelBin"; also ⋮ → **Sources...**). It lists them in priority order with up and down buttons, when each was last refreshed (or why it failed), **Split off** (the source becomes its own library book again with the chapters it supplies), **Remove** (asks first when it supplies downloaded chapters, which are then deleted; bookmarks and highlights on them move to the same chapter from another source), **Refresh sources** and **Add source**. The first source can't be split off or removed; move another source to the top first. A switch decides whether a new order also applies to chapters already listed (downloaded and pinned chapters always stay as they are).
- **Chapter list.** A chapter read from a source other than the first shows that source's name under its title. Long-press a chapter, then **Read from...** to choose which source supplies it when more than one has it. Switching away from a downloaded copy asks first and deletes that copy.
- **Elsewhere.** Browse and search results that are one of a merged book's sources say "In library (merged)". **Move to another source** isn't offered for a merged book. Updates check every source and announce only chapters that are new to the merged list.
- **Not available for** imported, archived and Komga/Kavita books, or comics.
- **Known limitation.** Merges are stored on this device only. Your reading progress, bookmarks and highlights sync by chapter number, so a second device that doesn't have the merge can open a different chapter than this one when chapters from a lower source were inserted before the first source's chapters.

### Update checking

Quietly checks for new chapters in the background. Off by default. Turn it on in Settings → Updates, where you can pick the interval (6 h, 12 h, 24 h, 48 h or weekly) and limit checks to **Only on Wi-Fi** and/or **Only while charging** (both off by default; **Check Now** ignores them). **Skip titles not started** and **Skip titles with unread chapters** leave out titles you have not opened or are behind on. A title whose check fails is recorded with the reason, and **Failed updates (N)** at the top of Settings → Updates lists those titles grouped by error: open the title, **Retry** one, a group or all, open the source in the WebView, move it to another source, dismiss one, or **Clear** the list. A title leaves the list when a later check succeeds. The Updates screen groups entries under Today, Yesterday and dates, merging a title's entries from the same day. Updates show up as badges in the library and as a banner on the novel detail screen. **Skip completed series** (on by default) leaves out titles their source marks Completed.

**Smart update** (Settings → Updates, off by default) checks a title less often when it releases slowly, based on how often it has gained chapters recently, so quiet series cost fewer requests.

**Update notifications:** a single updated title shows its cover (when already cached) with "N new chapters" and opens that title; several titles show a list with each title and its count (up to 5, then "+N more") and open the Updates tab. Titles in hidden categories are only counted, never named.

**Auto-download new chapters** (Settings → Updates): when a check finds new chapters, they are downloaded through the normal download queue, oldest first. Choose which categories are included or excluded, how many new chapters to take per title, and a limit on unread chapters so a series you have stopped reading does not fill your storage. Imported books are not affected.

**Updates feed.** Each new chapter found is recorded in the Updates feed, newest first, and kept for 90 days. Chapters found before 2.20.0 are not listed.

**Saved filter presets.** In Browse, **Save filters as preset** stores the current category, sort and genre for that source. Tap a preset to apply it, long-press to delete it. If the source has since dropped a value, it is ignored and the chip shows (changed).

### Search within a source

On Browse, the search icon searches the selected source for a title. It sends the query as typed: no filters and no paging, so you get that source's first page of results. Filters are hidden while you search, your place in the browse list is kept, and Back closes the search. For all sources at once use [Search all sources](#search-all-sources).

### In-app WebView

Some sources sit behind a browser check or a login. Where a source fails with a check (Browse's ⋮ menu, the error button on a Cloudflare error, a Cloudflare error in Search, or ⋮ → **Open in WebView** in a source's settings) the in-app WebView opens the site so you can pass the check or sign in; the cookies are then used by the source. **Settings → Privacy → Clear all cookies** removes every saved site cookie, and a source's settings menu has **Clear cookies** for that site alone. WebView cookies and data are excluded from backups.

When a source hits a Cloudflare check, the app first tries to clear it in the background with a hidden browser (up to 20 seconds, once per site at a time). If that fails, the site is not tried again for 5 minutes, and Browse, a source's search, a book's page and the reader show the browser-check message with a button to open the site: pass the check in the WebView and go back. A book's page and the reader retry by themselves; in Browse tap **Retry**. In Search all sources, **Retry** on a blocked source runs the check for that source. Checks that need a click or a CAPTCHA are always left to you.

**Load through browser.** A source's settings have a **Load through browser** switch (off by default) that fetches that site's pages with the built-in browser instead of the app's own HTTP client: slower, but it works for sites that block the app yet open in a browser. A browser-check error in Browse, a source's search, a book's page or the reader also offers **Load through browser**, which turns it on for that source and retries. A plugin can ask for it to start on. Cover images are loaded directly first; when the site blocks that, they load through the browser.

### Komga and Kavita servers

Read from your own Komga or Kavita server. In **Settings → Extensions**, the storage icon in the top bar opens **Servers**: add, edit or remove a server, with a name, address, and an API key or username and password, then **Test connection**. Addresses must be https. Komga takes an API key (leave the username empty) or a username and password; Kavita takes an API key, which Kavita's own API requires be sent as a query parameter when signing in. Credentials stay on the device and are not included in backups, and they are never sent to any other host, including after a redirect. Editing a server asks for the secret again. A server's titles appear as a source and read like other comics. Open in WebView is not offered for them.

### Import from another app

**Settings → Import from another app** (below the Restore card) brings your library over from a Mihon, Tachiyomi, Kotatsu or LNReader backup. Pick the file (LNReader: the zip). Only library titles are imported, matched through the sources you have installed. It carries over reading position, bookmarked chapters and categories. A preview shows how each source is mapped before anything is added, and a summary lists titles that were not found or failed. Kotatsu backups carry progress as a percentage only, with no chapter list. Requests to the same source are spaced 2 seconds apart, so a big library takes time; if the app is closed, the summary arrives as a notification. There is no retry for titles that were not found; install the missing source and run the import again.

---

## EPUB import and export

<!-- anchor kept as #epub-import-and-export so existing links still resolve -->

### Import

Use the system file picker (Library → top bar → "Import a book"). Five kinds are supported: `.epub`, `.fb2` (also zipped, `.fb2.zip`), Kindle books (`.mobi`, `.azw3`, `.azw`, `.prc`), `.txt`, and `.md`.

**FB2.** FictionBook files give the title, author, description and cover; each section becomes a chapter, and footnotes are gathered into a final Notes chapter. Only the cover image is kept from the file. Library folder scans pick up FB2 files too.

**MOBI and AZW3.** DRM-free Kindle books import like EPUBs: cover, description, chapters from the book's own contents list, italics, pictures and footnotes. Files with DRM, KFX and Topaz files, and picture-only Kindle comics are refused with a message saying why. Library folder scans pick up `.mobi`, `.azw3`, `.azw` and `.prc` files; `.kfx` is skipped.

**From Anna's Archive.** Library → + → "Search Anna's Archive", or the "Anna's Archive" chip on the Search tab (it carries over what you typed). Results are EPUBs, and can be narrowed by language and type (fiction, non-fiction, comics) or sorted by newest, oldest, largest or smallest. Tapping a result shows its details and any other editions of the same book in the results; "Add to library" downloads it in the background, so you can keep searching or leave the screen. Each result shows its download's progress, a notification follows it, and the finished notification (or the result) opens the book. The first search may show the site's "I'm not a robot" check, which you complete once; it isn't asked again until its cookies expire. Members can enter their secret key (⚙ on that screen) to skip the check and use fast downloads. Without a key, files come from LibGen by the same MD5. Every download is checked against that MD5 before import. The site changes domains often: if search stops working, set a working mirror there too. The mirror must be https; a saved http mirror falls back to the default.

**From book catalogs (OPDS).** Library → + → "Browse book catalogs", or the "Catalogs" chip on the Search tab. Project Gutenberg is there from the start; "Add catalog" takes any OPDS address, with one-tap suggestions for Standard Ebooks (Patrons Circle members sign in with their email and a blank password) and self-hosted servers such as Calibre-Web, Kavita and Komga. Browse a catalog's sections, or search it when it supports search, and tap a book to see its details and the EPUB versions on offer (with images first, then smaller ones without). Adding downloads in the background exactly like Anna's Archive: progress on the result and in a notification, and the finished book opens on tap. Catalogs that sign in send the username and password only to the catalog's own address; passwords stay on the device and are left out of backups. Credentials are only ever sent over https: a catalog on plain http can be browsed but never receives a sign-in.

**EPUB.** The app extracts:

- Cover image
- Chapters, one per spine entry
- Chapter titles, taken from the book's own table of contents, then the chapter's first heading, then its `<title>`
- Author and title metadata
- Description (if present in the EPUB metadata)
- Formatting: italic, bold, underline, strikethrough, superscript and subscript, including styles set through the book's stylesheets (Calibre's class-based italics, for example); headings, centred lines and block quotes
- Pictures inside chapters. The cover isn't repeated, and pages that are only a picture are shown at the start of the next chapter. SVG images aren't shown
- Footnotes: tapping a note marker opens the note in a popup, without turning the page or opening the menu
- The book's table of contents, for the [contents sheet](#contents)

Books that set their whole body in block quotes, as some converted EPUBs do, are shown as normal text rather than indented, and each block is its own paragraph. A book imported before 2.2.0 keeps its old paragraphs until it's removed and imported again, so its bookmarks and highlights stay put. Books that keep each chapter heading in a file of its own, so the contents list points at a page with nothing but "CHAPTER 3", get those chapters' titles and contents lines from the following text. If a book's own contents list still misses most of its chapters, the contents sheet adds them.

Formatting is kept beside the text rather than inside it, so search, highlights, bookmarks, the codex and TTS work on exactly the same text as before. If a chapter's formatting can't be matched to its text, that chapter shows plain text instead. EPUBs imported by earlier versions of the app show plain text until they're [archived and restored](#archiving-imported-books), which keeps your progress. Export and backups don't carry the formatting, pictures or footnotes: a restored book gets them back when its text is restored from the file.

**Plain text and Markdown.** There's no conversion step to EPUB — text files are parsed straight into the same internal shape an EPUB produces, so they behave identically once imported. Chapters are detected by trying five strategies in descending confidence, and the first one that yields at least two chapters wins:

1. **Markdown headings** (`##`) — splits on the shallowest heading level that appears more than once, so a file with one `#` title and many `##` chapters splits on the chapters and uses the `#` as the book title
2. **Setext headings** — a line underlined with `===` or `---`
3. **Chapter lines** — `Chapter 12`, `CHAPTER XIV`, `Part Two`, `Prologue`, `Epilogue`, matched only when they occupy a whole line
4. **Thematic breaks** — `***` or `* * *`, producing numbered parts
5. **Size split** — a file with no structure at all stays one chapter unless it's very long, in which case it breaks at blank lines so no paragraph is ever cut in half

YAML front matter is read for `title`, `author`, and `description`. Markdown formatting (emphasis, links, code spans, list markers) is stripped. Hard-wrapped lines are joined back into paragraphs — without that, a 70-column `.txt` would import as hundreds of one-line paragraphs.

Text before the first heading — a dedication or epigraph — is kept and prepended to chapter one rather than discarded.

**PDF is not supported.** Android has no built-in PDF text extraction, and the standard third-party library has been unmaintained since 2023 with known CVEs. PDF also stores page layout rather than text, so extraction produces markedly worse results than `.txt` or `.md`. Converting to EPUB first (Calibre does this well) gives a much better import.

EPUBs and online novels live side-by-side in the same library. There's no separate "local books" section. The app distinguishes them internally for chapter-update logic (EPUBs don't get update checks).

### Library folder

If you already keep books on the device — for another reader app, or synced from a computer — point NovelForge at that folder instead of importing files one by one: Settings → Library Folder → **Choose folder**, then Library → **+** → **Scan library folder**.

- Subfolders are followed (up to six levels deep), since author and series folders are the norm. A single scan handles up to 5,000 files.
- Each scan imports only files it hasn't seen. Files are recognized by their location, and by their bytes, so the same book sitting in two folders is imported once.
- The folder is read-only to NovelForge. Nothing is moved, renamed, or deleted, so sharing it with another reader app is safe.
- Removing a scanned book from the library remembers it as unwanted, so the next scan doesn't bring it back. Settings → Library Folder → **Re-import N removed files** undoes that.
- **Scan automatically** (Settings → Library Folder, off by default) runs the scan once a day while the battery is not low, imports new books and comics the same way, and sends a notification when any were added. Removed and already-seen files are skipped, a file that failed to import is not retried every day, and the files are never changed.
- Leaving the Library screen stops a manual scan. Nothing is lost: the next scan starts where this one stopped.

**Import new books archived** (switch, off by default). New books from the folder are stored [archived](#archiving-imported-books): their chapter list, cover, and details go into the library, but their text stays in the file until you open the book. Turn this on for folders of hundreds or thousands of books, where importing everything in full would put a second copy of the library on the device. The switch applies to scans, not to files you import by hand.

### Archiving imported books

An imported book is stored in full: its text, plus a search index over it, comes to roughly one and a half times the size of the file. When you already keep that file on the device, that's a second copy. Archiving drops the stored text and reads it from the file again when you open the book.

**What stays:** everything that's yours. Reading progress, bookmarks, highlights and notes, categories, codex entries, reading stats, the cover, the chapter list.

**What changes:** the first time you open an archived book, it takes a moment longer while the text is read back from the file. Until then, [full-text search](#full-text-library-search) doesn't find words in it. Books from online sources can't be archived; deleting their downloads does the same job.

**Archive one book:** Library → long-press the book → ⋮ → **Options** → **Archive (free up space)**. Archived books show a small badge on their cover. **Restore from file** in the same menu brings the text back without opening the book, and opening it, exporting it, or listening to it with TTS restores it automatically.

**Archive all imported books:** Settings → Storage → **Archive all imported books**. Works through every imported book still holding its text, one at a time, then [compacts the database](#giving-the-space-back). You can leave the screen while it runs; **Stop** ends it after the current book. Each book is archived completely or not at all, so stopping — or the app being closed — leaves nothing half-done, and running it again carries on with what's left. At the end, a summary says how many books were archived and why any were left alone.

#### Why a book might not be archived

Bookmarks, highlights, and your reading position point at chapter numbers and paragraphs. A restore that came back with different chapters would quietly move every one of them, so archiving checks first that the file still reads back as exactly the text in the library. Books that fail the check keep their text:

- **No file on record** — books imported by hand before NovelForge remembered where files came from. Import the same file again: it's recognized as a duplicate, linked to the existing book, and the book becomes archivable. Your progress isn't touched.
- **File missing or unreadable** — moved, renamed, deleted, or on storage that isn't mounted.
- **File changed** — edited, replaced with another edition, or read differently by a newer version of the app.

Hand-picked files only stay readable for as long as Android lets the app keep its permission on them. Android caps that at 512 files (128 before Android 11); past that, hand-picked imports are stored in full and can't be archived. Books from the [library folder](#library-folder) aren't affected by this limit, so for a large library, use the folder.

#### When the file has gone

If an archived book's file can't be opened, opening the book explains why and offers **Locate file**: pick the file wherever it is now, and the book is restored from it and remembers the new location.

If the file you pick reads differently from the book that was archived — a different edition, or an edited copy — NovelForge says so before doing anything. **Restore anyway** uses it regardless; your bookmarks and position are kept, but may land in slightly different places.

#### Giving the space back

Deleting data from a database doesn't make its file smaller on its own: the space is kept for reuse, and the search index keeps old entries until it's reorganized. Settings → Storage shows the database's size and how much can be reclaimed, and **Compact** rewrites it so the freed space goes back to the device. Archive all compacts automatically when it finishes; after archiving books one at a time, compact by hand.

Compacting a large library takes a minute or two. It needs free storage about the size of what's left in the database afterwards, and briefly that much memory; when the library still stores more text than that comfortably allows (a few hundred MB), it reorganizes the search index and stops there, and says so. Archiving more books, or deleting downloads, makes room for a full compaction.

### Export

Any novel can leave the same way it came in. Library → long-press a novel → ⋮ → **Options** → **Export as EPUB** → share sheet. What you get:

- A standard **EPUB 3** package with an EPUB 2 table of contents included, so it opens correctly in old and new readers alike (tested against Moon+ Reader, KOReader, and Calibre's expectations).
- The cover image embedded, when the novel has a local one.
- One `<p>` per paragraph, split exactly the way the reader displays them.
- A stable book identifier derived from the novel, so re-exports are recognizably the same book to readers that track identifiers.

Only downloaded chapters are exported (the export works fully offline). Chapters stream into the file one at a time, so exporting a 2,000-chapter novel doesn't strain memory. And it round-trips: an exported EPUB re-imports into NovelForge with the same chapters, text, and cover - useful for archiving before pruning downloads, or for moving a book to a dedicated e-reader.

### Comics in the library

Comics sit in the same library as books, with a "Comic" badge on the cover and in the list. A type filter above the status chips (All, Books, Comics) narrows the shelf and combines with the status chips, search and categories. Imported comics are read from files on your phone. Manga from a source reads in the same reader, with pages arriving as they download; see [Manga from sources](#manga-from-sources).

#### Importing

Library -> + -> "Import books or comics" takes these files along with EPUBs:

- **CBZ and ZIP.**
- **CBR** (RAR and RAR5), **CB7** and **CBT** (tar).
- **Image-only EPUBs**, and fixed-layout EPUBs. A fixed-layout EPUB becomes a comic only when at least half its pages are just an image. An illustrated light novel stays a text book.

Library -> + -> "Import comic folder" turns a folder of page images into one comic. Pages are put in natural order (page 2 before page 10), and subfolders become chapters. Page images can be JPEG, PNG, WebP, GIF or BMP. Other files, including AVIF images, are skipped. Password-protected archives aren't supported.

If the file has a ComicInfo.xml, NovelForge uses it for the book's title (the series name, else the title), the author (writer), the description (summary), the cover (the page marked as front cover), and a right-to-left setting (manga) to open the comic in right-to-left paging.

Pages are copied into the app's storage, so the original file can be kept or deleted afterwards. Storage settings list the space comic pages use.

#### Reading

The reader has five layouts. Open the reading-mode or settings button in the bottom bar to switch; each book remembers its own.

- **Webtoon scroll.** One long vertical strip. This is the default.
- **Paged, right to left** (manga).
- **Paged, left to right.**
- **Paged, top to bottom.** One page at a time, turned by swiping or tapping up and down.
- **Two-page spread.** Shows two pages side by side, with its own direction (right to left or left to right). Options: show the cover alone, and shift the pairing by one page when pairs come out misaligned. A double-page image always stands alone, and pairs never cross a chapter. Spreads are used in landscape or on a screen at least 600 dp wide; otherwise pages show one at a time in the same direction.

"Set as default for new comics" in the same sheet makes the current layout the default for comics you import later. A ComicInfo.xml right-to-left setting overrides it for that comic.

**Bars.** The reader has a top and a bottom bar like the novel reader's. They are visible when a chapter opens and hide on their own once you start reading; tap the middle of the page to bring them back. The top bar has back, the chapter title, auto-scroll and the chapter list. The bottom bar has a page slider (reversed in right-to-left modes) with Previous and Next chapter buttons, the reading mode, the fullscreen button and settings. The chapter list opens the contents sheet to jump to another chapter. The fullscreen button hides the bars at once and shows a short hint; a small page-number pill stays on screen while they are hidden (switch it off with Show page number).

**Settings.** The reader's settings sheet has three tabs. **Reading**: reading mode (and the spread options), rotation for this series (free, portrait, landscape, or locked portrait or locked landscape), and Set as default for new comics. **Navigation**: tap zones, invert tap zones, invert volume keys, double-tap to zoom, **Load ahead only on Wi-Fi** (used by manga from sources) and **Load next chapter when this many pages from the end** (3, 5, 10 or 20 pages; default 5). **Display**: **Paged scale** (**Fit screen**, or **Fit width**, where a page taller than the screen scrolls inside its page; moved here from the Reading tab in 2.19.0), **Crop borders** (trims blank white or black margins from the pages in every mode; in webtoon scroll only the sides), **Split double pages** (see below), background (black, gray, white or the app theme, which follows e-ink mode), **Webtoon page gap** (none, 4, 8, 16 or 32 dp under each page) and **Webtoon side padding** (none, 5, 10, 15 or 20 % of the width on each side; webtoon scroll only), show page number, fullscreen (hide the system bars while the controls are hidden) draw under the camera cutout, **Brightness** (use the system level, or a slider from -75 to 100: above 0 sets the screen brightness while the reader is open, below 0 dims further with a black layer), **Grayscale**, **Invert colours** and **Warm filter** (a sepia-like tint with a strength slider, applied after the other two; these change the page images only, not the chapter cards or bars). The Display options (background, paged scale, webtoon gap and padding, the colour filters, crop borders and split double pages) can be set **for this series** or **for all comics**; choose which at the top of the Display tab.

**Split double pages.** In the single-page paged modes a wide page is shown as two halves in reading order (right half first in right-to-left modes). The progress and the page slider still count whole pages, and a saved place on the second half reopens on the second half. Webtoon scroll is not affected.

Pinch to zoom, up to 4x, and drag to pan. In webtoon scroll you can also pinch out to 0.5x; the strip stays centred. Double-tap the centre to zoom in, and double-tap again to zoom out. In the settings sheet, **Double-tap zoom level** (2x or 3x) and **Zoom start position (paged)** (Automatic by reading direction, Left, Right or Centre) choose how far and where a double-tap zooms in the paged modes.

**Panel by panel.** An opt-in setting for single-page paged modes: tap, or the volume keys, step through the detected panels of a page in reading order, then on to the next page. It needs clean gutters between panels; a page without them turns normally. The system status and navigation bars are hidden while you read (if Fullscreen is on) and come back with the controls.

**Tap zones.** In the reader's settings (Navigation tab) pick a layout: **Thirds** (left and right thirds turn the page, the middle shows the controls), **L-shaped** (top and left go back, bottom and right go forward), **Kindle** (a thin band on top for the controls, the left third goes back, everything else forward), **Edge** (narrow strips at each side turn the page, the rest is the controls) or **Off** (every tap toggles the controls). Right-to-left modes mirror the layout, and in webtoon scroll and vertical paging the layout runs top to bottom. **Invert tap zones** swaps the zones horizontally, vertically or both. The first time you open the reader, and again whenever you change the layout or inversion, the zones are shown over the page for a few seconds; tap to dismiss.

**Volume keys.** If volume-key navigation is on in the app's reader settings, volume up goes back and volume down goes forward, but only while the bars are hidden. **Invert volume keys** swaps them.

**Auto-scroll.** Turn it on with **Enabled** at the top of the Reading tab in the reader's settings, then tap the play icon in the top bar (it reads Start, Resume or Stop). Enabled is remembered: once on, the play button shows every time you open the reader, and tapping it starts the scroll. The bars hide and the page drifts on its own: smoothly in webtoon mode, or one page every few seconds in the paged layouts (a tall fit-width page scrolls through first). The speed (1 to 10, with a caption) is in the same settings section and is remembered; closing the settings resumes auto-scroll at the new speed. It pauses while you touch the screen, while a sheet is open or while the next page is still loading, and shows an **Auto-scroll paused** chip with **Stop** while it waits. Paged mode keeps its page timer through a pause. Rotating the phone does not stop it. It stops when you leave the reader, switch away or open the page actions. At the end of a chapter it carries on into the next one if **Continue into next chapter** is on, otherwise it stops at the chapter divider or card.

**Page thumbnails.** The grid button in the bottom bar opens a grid of the pages of the chapter on screen, with the current page outlined; tap one to jump there. Pages already on your device show a small preview; pages not downloaded yet show just their number, so opening the grid never starts a download.

**TalkBack.** Page images are read as "Page 3 of 20, Chapter 5", and TalkBack announces the new chapter when the chapter on screen changes.

**Infinite scroll.** In webtoon scroll the next chapter is added below the current one with a divider card, without a loading screen, and the title and progress follow the chapter on screen. If the next chapter fails to load, a **Retry** card shows; at the last chapter the card says "No next chapter". In the paged layouts the next chapter is loaded ahead, so turning or swiping past the end card is instant; swiping back past the start card (or using the previous-chapter action) opens the previous chapter at its last page; picking a chapter from the list still opens it at your saved page or the first page. **Load ahead only on Wi-Fi** applies to both.

**Page actions.** Press and hold a page for **Share**, **Save to device** (you choose where; no storage permission is needed) or **Copy image**, and **Bookmark page** (or **Remove bookmark** on a page you already bookmarked). Page bookmarks sync and back up like a book's bookmarks, and show on the comic's detail page in the **Bookmarks** tab as "Ch. N · Page M"; tap one to open the reader on that page.

**Automatic webtoon mode.** For a series whose reading mode you never chose, the reader checks the first pages once; if they are mostly tall strips (taller than 1.8 times their width) it switches that series to webtoon scroll and says so. Choosing a mode yourself always wins, and comics with their own reading direction in ComicInfo.xml are left alone.

**Comics history.** Reading History (also the History icon in the Library top bar) has a **Comics** tab: one row per series with its chapter and page. Tap a row to resume, or X to remove it; it returns after you read the series again.

**Chapter transitions.** Between chapters the reader shows a card with the chapter you finished and the one that follows, a button to go on, and a warning such as "1 chapter missing in between" when the source has no chapters in the gap. At the very start or end it says there is no previous or next chapter.

Your place is saved by chapter and page, with the scroll position in webtoon mode. The book's page shows Continue Reading and opens there, on the same page and offset, without jumping while other pages load.

#### What is hidden for comics

Features that work on text are hidden: translation, the story so far, the codex, audio export and voices, highlights export, EPUB export, and archiving. **Export as CBZ** (the ⋮ menu on a comic's detail screen, shown when the comic can be exported, imported comics included) writes the chapters to a folder you pick, either **All chapters** or a **Range**, with a ComicInfo.xml in each file.

#### Backup, sync and stats

- **Backup.** The backup keeps each comic's entry, progress and reader settings, but not its pages. Restoring on the same phone keeps pages that are still there. A comic whose pages are gone shows **Re-import file** on its page. Pick the original file, or for a comic made from a folder, the same folder, and it is rebuilt with your progress intact.
- **Sync.** Progress and reading position sync like a book's, between devices that have each imported the same file. Pages don't sync, and a comic is never added to another device by sync.
- **Stats.** Time spent reading a comic counts in your reading time and chapters. It is left out of the words-per-minute figure, which comes from text books only.

---

### Manga from sources

A source plugin can serve manga (the official repository has MangaDex and many more; see [PLUGINS.md](PLUGINS.md#manga-sources) for writing one). Install it under Settings → Extensions → Available and it shows up in Search and Browse like any other source, with covers, filters and its own settings (for MangaDex: chapter language, data saver, and whether to show adult ratings, all off by default).

- **Add to library.** Open a title and tap Add to Library. It sits on the shelf with the Comic badge. Reading a title also adds it to the library.
- **Read online.** Tap a chapter and the reader opens at once on the full page list. Pages appear as they arrive: the page you are on loads first, then the ones ahead of it, and every page not yet here shows its own progress placeholder. Jump to another page and it takes priority. Your saved page reopens where you left it, without jumps as other pages load. Leaving the chapter stops pages that were still downloading.
- **Failed pages.** A page that can't be fetched shows a card with **Retry** for that page, and **Retry failed pages** when more than one failed. The other pages carry on loading.
- **Load ahead.** As you near the end of a chapter, the next chapter's pages start downloading so it opens ready (in webtoon scroll it is appended below the current chapter). **Load ahead only on Wi-Fi** (reader settings, Navigation tab) holds this back on mobile data.
- **Temporary storage.** Chapters you read without downloading are kept only temporarily and do not show as downloaded. They are deleted once you are two chapters past them, when you leave the reader (the current and next chapter stay), and leftovers are cleaned when the app starts. Downloading a chapter you already read keeps its pages instead of fetching them again. Chapters read before 2.17.0 stay as downloads. Adding a book to the library or migrating it to another source keeps the download state of its chapters.
- **Flaky connections.** Pages in the reader load ahead of queued downloads, a dropped or stalled connection is retried page by page, and connection errors are shown in plain words.
- **Download chapters.** The download button and the download queue work for manga chapters too, including automatic downloads of new chapters. Downloaded chapters read offline. The Downloads screen counts the space comic pages use.
- **Updates.** The update check looks for new chapters of manga in your library and shows the usual "N new" badge. With **Skip completed series** on (Settings → Updates, default on), titles the source marks Completed are not checked.
- **Scanlation groups.** When chapter titles name at least two bracketed groups, a **Groups** chip appears on the chapter list. It can hide groups, star preferred ones, and hide duplicate chapter numbers. It is per series and not included in backups. The reader's next and previous chapter and infinite scroll follow your choices, skipping hidden groups and hidden duplicates; the library's unread count still counts hidden duplicates.
- **Delete after reading.** The Delete chapters after reading setting frees a manga chapter's pages the same way it does for books. Reading it again downloads it again.
- **Removal.** Removing a title from the library, or deleting a chapter's download, deletes its page files from the phone.
- **No readable chapters.** Some licensed titles have no chapters MangaDex can serve. The title's page explains this instead of showing an empty list. MangaDex chapters link to the scanlation groups that made them.

If a page can't be fetched (the link expired, the site is down, or the file isn't an image), that page shows the retry card described above. Pages are checked on the way in and nothing half-downloaded is kept.

When a source can't load its list (wrong site address, site down), Browse and Search show the error with a Retry instead of an endless loader, and a failed later page keeps what you already loaded with a Retry at the bottom. Saving a source's settings reloads its lists. An empty text setting shows the plugin's default.

## Translation

Read raw Chinese, Japanese, Korean, French, Spanish or other novels in English (or any of ~60 languages), or clean up machine-translated English, with names that stay the same from chapter to chapter.

### Turning it on

A book from a source in another language shows a **Raw · Japanese** chip on its page (and a language code in the source picker). Adding it to the library turns translation on for you when an engine is ready, with a "Translating into English" message and a **Change** button; before that the chip reads **Add & translate**, or **Set up translation** if no engine is ready yet.

On a library book, tap the translate icon on its page, or Quick Settings → Translation in the reader, and switch on **Translate this book**. From then on each chapter is translated the first time you open it and kept, so it's only translated (and paid for) once. A chapter you were reading online is saved as downloaded once translated. **Translate N downloaded chapters** does the rest of what's downloaded in one go, while the app stays open.

Translated text replaces the chapter's text, and the chapter's title is translated with it, so search, TTS, audiobooks, highlights, EPUB export and the codex all work on the translation. Paragraphs stay paragraph for paragraph, so bookmarks and your place stay put. An EPUB's italics and footnotes aren't shown on translated chapters. **Restore original text** puts every translated chapter and title back and switches translation off.

### Engines

Settings → Translation:

- **AI, with your key.** Claude, OpenAI, Gemini, DeepSeek, OpenRouter, or any other OpenAI-compatible address (the address must start with https://; Settings shows an error otherwise). Best quality, and it handles both raw text and bad MTL. Chapter text goes to the provider you picked, who bills you. Claude defaults to `claude-opus-5-5`; for the others, type the model name your provider gives you. The key stays on the phone and is left out of backups.
- **On-device.** Google's offline translator, about 30 MB per language pair, downloaded the first time. Free and private but rougher, and it can't improve English that's already English: on an English book it only applies the glossary. The source language comes from the book's language setting, else it's detected from the text, offline. Some phones need Google Play services for the model download.

### Glossary

Each book keeps a glossary: a name or term as it appears in the original, how to translate it, and a note such as "female, she/her". The AI fills it in as it meets recurring names, and every later chapter is translated with it, which is what stops "Lin Feng" turning into "Lin Fung" fifty chapters later. Edit or add terms from the Translation sheet; one you set is never overwritten. Changes apply to chapters translated afterwards; restore and translate again to redo earlier ones.

### Limits

- A failed chapter (no key, no connection, a refusal) is shown untranslated with a message saying why.
- Re-downloading a chapter or restoring an archived book brings back the original text; with translation on it's translated again when opened.
- Restore the original text before archiving a translated imported book: archiving checks the stored text against the file.
- After translating a book, rebuild its codex so it finds the translated names.

## Text-to-speech

Three engine options. Pick from the headphones icon in the reader → settings cog → Voice.

### System TTS

Uses your device's built-in text-to-speech engine. Comes with whatever voices Android shipped on your phone - usually 1–2 per language. Quality varies wildly by manufacturer.

Pros: zero download, works offline, supports any language Android does.
Cons: sounds robotic on most devices.

### Piper

Neural TTS engine. Voices are downloaded individually in-app (Settings → Voice models). Each voice is 20–60 MB.

Pros: natural-sounding, works offline once downloaded, low latency.
Cons: download size, English-heavy voice library.

### Kokoro

Higher-quality neural engine (also via Sherpa-ONNX). Larger model (~80–250 MB depending on voice), better prosody.

Pros: closest to human-quality.
Cons: bigger download, slower on older phones.

### Character voices

Each character can be read in their own voice, with any engine that has at least two voices to give. That is a multi-speaker model (the Kokoro models: 11, 53 or 103 speakers; Piper LibriTTS-R, whose first 100 speakers are offered), a single-speaker Piper voice (characters get your other downloaded Piper voices of the same language, up to two of which are kept loaded at a time besides the narrator's), or the system (Google) voice (characters get the installed voices of the narrator's language, offline ones first). In the TTS panel, tap **Character voices**:

- **Narrator** picks the voice for everything outside quotes. This works even with character voices off.
- **Give characters their own voices** turns on the casting. Characters come from the book's [codex](#the-codex), so scan it first.
- **Cast everyone automatically** gives each character a different voice in the narrator's accent, matching gender where it's known. Translated books know it from the [glossary](#glossary) notes ("female, she/her"). Change any of them by hand.
- **Anyone else** reads quotes whose speaker can't be told.

A quote's speaker is the character next to a speech verb ("said Lin", "Chen asked"), else the only character the paragraph names, else, in a back-and-forth of bare lines, whoever spoke two lines before. "He said" and crowds of three or more aren't worked out; those lines go to Anyone else. A quote and its tag are read as two parts of one sentence, so the reader still highlights the whole sentence.

Casts are kept per book and per voice model (speaker numbers mean different voices in each model) and aren't in backups. Changes apply from the next time you press play. [Audiobook generation](#audiobook-generation) uses the same cast. Piper and system casts are kept under their own keys, so they never mix with a multi-speaker model's. With Piper or system voices the narrator simply keeps the voice you chose, a character whose voice is later deleted or uninstalled is read by the narrator, and the option only shows when there are at least two voices to choose from. A Piper voice recorded at a different sample rate plays at its own rate while reading, and is converted to the narrator's rate in audiobooks.

### Controls

In the TTS panel:

- **Play / pause / skip paragraph** - standard transport controls
- **Speed** - 0.5× to 2.0×
- **Pitch** - engine-dependent; system TTS often ignores this
- **Volume** - independent of system media volume
- **Sentence pause** - extra silence between sentences (0–500 ms)
- **Paragraph pause** - extra silence between paragraphs (0–2000 ms)
- **Highlight words** - on by default; marks the word being spoken on top of the sentence highlight, in scroll and paged modes. Needs word timings, so it works with the system voice on Android 8+ (and follows text replacements and the pronunciation dictionary). Piper and Kokoro voices give no word timings and keep the whole-sentence highlight; the switch is greyed out for them
- **Sleep timer** - end of chapter, 15/30/45/60 minutes

The reader auto-scrolls to keep the currently-spoken paragraph in view, and highlights the current sentence in the accent color.

### Foreground service

TTS runs as a foreground service so it keeps playing when the screen is off or you switch apps — including when you leave the reader screen entirely. Playback stops only when you stop it: the reader's stop button, the notification's stop action, or backing out of the reader.

The notification is a full media player: novel cover as artwork, chapter as the title, novel as the byline, and previous / play-pause / next / stop controls. It's bound to a `MediaSession`, so on Android 13 and later the system renders its own player UI from it — the one with the output switcher — and hardware media keys, headset buttons, Bluetooth controls, and Android Auto all work.

Audio focus is requested properly, so phone calls pause TTS and TTS pauses when other media starts. A partial wake lock is held while playing: a foreground service keeps the process alive but not the CPU, and `AudioTrack` has no equivalent of `MediaPlayer.setWakeMode()`, so without one the device could suspend between sentences while the next was being generated.

There's no seek bar. Sentence count isn't time, and presenting it as a clock would be inaccurate; progress is shown as text instead.

---

## Pronunciation dictionary

Neural TTS engines sometimes mangle proper nouns - character names, place names, fictional terms. The pronunciation dictionary lets you fix them.

**Open it:** Quick Settings → More → Pronunciation Dictionary.

**Add an entry:**

- _Word_ - what's in the text
- _Speak as_ - how the engine should say it (try phonetic spellings, e.g. "AY-lin-druh" for "Aelindra")

The dictionary applies before text reaches the TTS engine. Replacements are case-insensitive but preserve word boundaries (so "Lin" doesn't get replaced inside "Linda"). All rules are applied in a single pass, so a replacement can never be re-matched by another rule, and longer entries win over shorter ones — "Li Wei" beats "Li".

**Skipping instead of substituting.** Leave _Speak as_ empty and the word is removed from the spoken text rather than replaced. This is how you silence things the engine reads aloud by name — scraped chapters are full of `*emphasis*` markers, scene-break rules, and mojibake that come out as "asterisk" or worse.

Rules whose entry contains no letters or digits are treated as symbols and matched anywhere, not just at word boundaries — necessary because a symbol usually sits flush against a letter, as in `*emphasis*`.

**Skip common symbols** adds a preset covering `*`, `_`, `~`, `^`, `|`, backtick, `#`, bullets, arrows, and the Unicode replacement character. It deliberately excludes `.` `,` `!` `?` `;` `:` and quotes: engines don't verbalise those, they use them for intonation and pauses. Removing `?` doesn't silence anything — it flattens the rising pitch of a question. You can still add them by hand if you want.

**Per-engine override:** some entries work better for system TTS than for Piper, or vice versa. The dictionary is currently shared across engines - entries you add affect all of them. If this becomes a problem in practice, per-engine dictionaries are on the roadmap.

**Export/Import:** the whole dictionary serializes to a single JSON file. Useful for sharing across devices, or sharing pronunciations for a specific novel with other readers (the JSON is portable).

---

## Audiobook generation

Turn any novel in your library into an audiobook: one chaptered `.m4b` file, or one audio file per chapter. Everything is made on the phone with the voices you have installed, in the background, through a queue that survives closing the app.

**Start:** there are several ways in, all opening the same **Make audiobook** screen:
- the full-width **Make audiobook** button on the book's detail screen (above the description), **Make audiobook** in the ⋮ menu, or **Audiobook** beside the chapter counts;
- long-press chapters to select them, then **Make audiobook**: the screen opens already set to the first-to-last selected chapter;
- the Audio tab's **+** → **Make from a book in your library**, or **Make audiobook** / **Export settings** in the ⋮ menu of a generated or imported book that matches a library title;
- Settings → Chapter Updates has a pointer to the per-book **Add new chapters automatically** switch, and the empty Audiobook exports screen says where to start.

The screen's top shows the total for the chosen range ("About 52 min of audio · ready in ~20 min"). On chapter rows the icons are explained on long-press: Downloaded, Audio exported, and Export this chapter as audio (one tap starts it and shows "Exporting chapter N" with **Cancel**).

 The quick buttons next to it work through the same queue: **Export** makes the whole book, **Range** makes the chapters you pick, and the audio button on a chapter row makes that one chapter. Every tap answers at once ("Queued 12 chapters") and the row shows progress ("Exporting 12/300") with **Cancel**. When the job ends, a message says so: "Audiobook ready" or "Saved N chapters", "Export cancelled" (with how many chapters were saved), or the plain reason it failed or is stuck.

**Export on a book that already has an audiobook.** If a finished audiobook with the same audio (voice, character voices, speed, cleanup, polish, quality and folder) covers every chapter, **Export** says "This book already has an audiobook in this voice" and offers **Export anyway**. If chapters were added after it, **Export** queues only the new chapters and adds them to the last volume without re-encoding. If the new chapters aren't at the end of the book, or the audio settings differ, it builds a new audiobook. A chapter counts as having audio only for the same voice and the same character-voice setting.

### Make audiobook screen

- **Voice and preview.** Pick any installed voice (Piper, Kokoro or a system voice). **Preview** speaks a short sample with that voice and the speed you set, using the same speech engine the export uses, so what you hear is what you get. If the reader is speaking and a preview would not fit in memory, it asks you to pause read-aloud. **Use this book's character voices** applies the book's [cast](#character-voices) when you choose the voice the reader uses.
- **Speed, and presets.** Speed, pitch and pauses start from the reader's speech settings. **Standard**, **Bedtime** (slower, longer pauses, even volume) and **Commute** (faster, silence trimmed, even volume) set them in one tap.
- **Chapters.** All, from where you are reading, or a range by position in the chapter list (the first and last chapter's title are shown as you type).
- **Format.** One audiobook file (M4B), or one file per chapter as M4A, WAV or MP3. **Quality** is 64 kbps by default, which is plenty for speech; 128 kbps doubles the size.
- **Listening cleanup**, all on by default: announce the chapter title ("Chapter 12."), skip a title line repeated in the text, skip translator and author notes, skip links and site watermarks, and turn separators (`***`, `---`) into a pause. **Preview cleaned text** shows the first downloaded chapter as it will be read, with the skipped parts struck through. The stored chapter text is never changed.
- **Audio polish.** **Even out volume between chapters** (levels each chapter and limits peaks) and **Trim long silences** (shortens pauses inside chapters, keeping a short natural gap). Both are off unless you turn them on or pick a preset.
- **Book details.** Title, author, narrator, year and genre are written into the files as tags, together with the book's cover (as album art in M4B, M4A and MP3 files; WAV files carry the text tags only) and a track number per chapter file. Title and author start from the book.
- **Save to.** `Music/NovelForge/<book>/` by default, or any folder you choose (Android's folder picker; the access is kept). If the chosen folder becomes unreachable, the screen says so and you choose again. On Android 7 to 9, saving to Music asks for storage permission first.
- **File names.** Patterns for the book file and the chapter files, with the tokens `{book} {author} {n} {n:000} {chapter} {voice} {part} {date}`. The defaults reproduce the names earlier versions used.
- **Estimate.** Before you start it shows about how long the audio will be, how big, roughly how long it takes on this phone, and whether it fits in the free space. It is marked rough when only some chapters are downloaded.
- **Remember for this book** keeps these settings for the book; the quick buttons on the book screen then use them too (the voice is always the one currently chosen on the book screen). **Create audiobook** puts the job on the queue and you can leave the screen.

Chapters that are not downloaded are fetched just before they are made; a chapter with no text yet makes the job wait ("A chapter has no text yet"). Nothing is made while the text is missing and nothing is skipped silently.

### Queue, progress and resume

**Audiobook exports** (Settings → **Audiobook exports**, also opened by tapping an export notification) shows the running export with chapter x of y and time left, then the queue in order (reorder with the arrows), paused and waiting jobs with a plain reason (no network, low memory, missing voice, not enough space, Android's time limit, the charging rule…), failed jobs with the error, and finished ones with **Open in Audio tab**. Each job can be paused, resumed or removed (removing a running export asks first); **Clear finished** empties the history. **Only while charging** and **Only when battery isn't low** apply to all exports. An export waiting for a connection continues by itself when a network returns (only an unmetered one if Wi-Fi-only is on).

Every finished chapter is saved as it goes, so an export that is stopped, paused, killed or interrupted by a restart carries on from the next unfinished chapter instead of starting again. Android limits how long one export can run at a stretch; when it pauses for that reason it continues the next time you open the app. Reading aloud while an export runs is fine; on a low-memory phone with a large voice, the export pauses while you listen and continues afterwards. Cancelling stops at the next chapter boundary and leaves earlier output untouched.

### What you get

- **M4B book:** MP4 container, AAC mono at the voice's sample rate, with chapter markers (Nero `chpl`) so players such as Smart Audiobook Player show real chapter titles. Big books are written as several volumes (`<book>_audiobook - Part 1.m4b`, `Part 2`…) of up to 255 chapters each, every one with its own chapter list and under 4 GB.
- **Chapter files:** M4A (AAC), WAV or MP3 (encoded with the bundled jump3r encoder), one file per chapter.
- Before starting, NovelForge checks free space and, if the job will not fit, says how much is needed and how much is free. A cancelled or failed job removes its unfinished files.
- Chapters are always taken in reading order (1, 2, … 10, 10.5, 11, …).
- **Audio tab:** a finished export is added to **Generated by NovelForge**, one entry per book. Another range or an appended chapter updates that entry instead of adding a second one; a different voice or format replaces its tracks.
- **Exported marks:** chapters that have audio show a music note on the book screen and are counted next to the downloaded count; **Export** and **Range** skip them for the current voice. Chapters exported by earlier versions are recognised by their file names, so they keep showing as exported.
- **Chapter export format setting:** in the reader's speech settings, **Audio export format** chooses WAV or AAC (`.m4a`) for the quick **Range** and chapter-button exports when the book has no saved format of its own. It is part of backup and restore.
- **Merge as Audiobook** (Audio tab) still joins WAV chapter files into one WAV (several `... - Part N.wav` files of under 4 GB each when needed).

### Auto-export new chapters

On the Make audiobook screen, the **New chapters** card with **Add new chapters automatically** saves the current settings for the book and, whenever an update check finds new chapters, downloads them (honouring Wi-Fi-only) and adds one export job for them to the queue; further checks add to that job while it waits. With the same voice and folder, an audiobook (M4B) gets the new chapters appended to its last volume without re-encoding (a new volume starts past 255 chapters); with a different voice or folder a new file is made. While it is on, changes you make to the settings are saved for the book. A paused download queue stays paused (the export waits for the text). Switching it off keeps the saved settings and cancels this book's waiting auto-export job (a running one is stopped).

### Backup

The per-book audiobook settings (voice, format, cleanup, polish, naming, details and the auto-export switch) and the queue's charging and battery switches are included in [backups](#backup-and-restore). The output folder is not (re-pick it after a restore), nor are the queue itself or the audio files.

### Under the hood

The speech comes from the export's own synthesiser, never the reader's active engine, so a voice change in the reader does not affect a running export. AAC encoding uses Android's `MediaCodec`, the MP4 container uses `MediaMuxer`; the only added code is the pure-Java jump3r MP3 encoder (LGPL). Piper and Kokoro exports use more CPU cores on phones that have several fast ones, and very long sentences are split to fit a system voice's input limit.

---

## Audiobook playback

The **Audio** tab plays audiobook files you already have, as well as audio NovelForge generated. It works offline and makes no network requests.

**Add a book:** on the Audio tab, tap **+**, then **Make from a book in your library** (opens Make audiobook), or **Import audio files** / **Import an audio folder** to add files you already have. Books appear under **Audiobooks**, most recently played first. Audio NovelForge generated stays in its own **Generated by NovelForge** list.

**Formats:** M4B, M4A, MP4, MP3, AAC, OGG, Opus, WAV and FLAC.

**Chapters:**

- An M4B or MP4 file uses its own chapter markers. Both kinds are read: Nero `chpl` atoms and QuickTime chapter tracks.
- A folder gives one chapter per file, in natural order (`2` comes before `10`).
- Any other single file is one chapter.
- Generated NovelForge audio gets chapters and a saved position too.

**Controls:** skip back 10 seconds, skip forward 30 seconds, previous and next chapter, and speed up to 3x. The chapter list opens as a sheet; tap a chapter to jump to it. Skipping crosses file boundaries in a folder.

**Sleep timer:** stops playback after a set number of minutes, or at the end of the current chapter. The countdown pauses when playback is paused.

**Resume:** your position is saved every 15 seconds and whenever you pause, seek or change chapter. Reopen the book and it continues where you stopped. Speed is remembered per book.

**Background playback:** audio keeps playing with the screen off or the app closed, with a notification and lock-screen controls. Audiobooks and the reader's text-to-speech never play at once: starting one pauses the other. While paused, swipe the media card away to dismiss it; a paused audiobook's service also stops by itself after 10 minutes.

**Your files:** books are read where they are and never copied. **Remove from Audio** only removes the entry and never deletes the file.

**Limits:**

- MP3 files with ID3 chapter frames play as one chapter.
- Positions and the audiobook list are not in backups or sync. Add the file again on a new device.
- Headset buttons cannot restart playback once Android has closed the app. Open the app and press play.
- Android limits how many files and folders an app can keep access to. If you reach it, add the folder that holds the files instead of single files.

---

## Ask the book

Ask a question about a book you're partway through and get an answer that uses only what you've read. It needs the same AI provider as [The story so far](#the-story-so-far); without one the icon isn't shown.

Tap the question icon at the top of a library book's page, type your question and tap **Ask**. Nothing is sent until you tap Ask, and the question and answer are not stored; close the sheet and they are gone. The app sends your provider your question and passages from your recent chapters (about the last 60) plus up to 40 earlier chapters that contain the question's words, never anything past your reading position, and within the same size budget as the summary. Only chapters saved on the phone count, so a book with nothing downloaded gets a "nothing to answer from" message. If the passages don't contain the answer, it says so rather than guessing, and a question about something far back that shares no words with the text may miss it.

## Reading stats

Find the stats screen via Settings → Reading Stats, or tap the streak indicator on the home screen.

### What's tracked

- **Words read** - counted as you scroll past each paragraph (not as you load the chapter, so just-opened-and-closed doesn't count)
- **Chapters finished** - a chapter counts as finished when you scroll to the bottom or advance to the next chapter
- **Time spent** - measured as foreground time with the reader screen visible
- **Daily streak** - consecutive days where you read at least one chapter or paragraph

### Display

The stats screen shows:

- **This week** - words, time, chapters, with week-over-week percentage deltas
- **Today** - words, time, chapters
- **12-week heatmap** - one cell per day, intensity scales with that day's word count
- **Personal records** - longest session, best day, longest streak

**Daily goal.** Under Today, **Set a daily goal** picks a target from 10 to 90 minutes a day. The stats screen and the home screen then show how far you are into it. Time counts when a chapter session ends, so the chapter you're reading now is added when you leave it.


### Share card

Tap the share icon in the top right of the stats screen. Generates a 1080×1920 PNG (story-shaped) showing total words read, WPM, current streak, total chapters, and a 14-day activity grid. Pinned to a calm slate-blue accent regardless of which reader theme you have active.

**Year in review.** A card on the stats screen sums up a calendar year: time read, words and chapters, with arrows to step through the years you have reading in. **View** opens the full page: a bar for each month, your three most-read books, days read, longest streak inside that year, and your busiest month and day. The share icon there makes a 1080×1920 picture of it. Books finished in the year aren't counted, because the app doesn't record when a book was finished.

The card is rendered with a fixed density so it looks identical on every device. No watermarks beyond a small "NOVELFORGE" wordmark at the bottom. Save to gallery or share via the system share sheet.

### Finish forecast

On a library book's page, under the time-to-finish estimate, **At your pace, done around 3 Jan** projects a finish date, written in your phone's date format. The pace is the minutes you read per calendar day over the last 30 days, and it needs at least 3 different reading days. It uses your reading of that book, and falls back to your overall pace across all books if the book alone has too little. The line is hidden when there is no usable pace, when nothing is left to read, or when the date would be over two years away. It is an estimate: a few big days followed by none will push the date out.

### Privacy

Everything's computed locally in your phone's Room database. There's no analytics service, no NovelForge server and no remote storage of ours. (Only if you turn on [sync](#sync) do reading data go to a WebDAV folder you chose.) If you delete the app, the stats are gone (back them up first if you care).

---

## Continue-reading widget

A 2×1 home-screen widget that shows the most-recently-read novel and a "tap to continue" surface. Long-press your home screen → Widgets → NovelForge → Continue Reading.

The widget shows:

- The novel's cover (downsampled to fit the RemoteViews bundle limit)
- The novel title
- Current chapter title
- Reading progress
- Your [daily goal](#reading-stats), if you set one: "12 / 30 min today" (not at the smallest size)

Tap the widget to jump straight back into the reader at the saved paragraph.

The widget refreshes itself when you save reading position, finish a reading session, or change the goal, so it's always current. It does _not_ poll periodically - battery cost is essentially zero.

---

## Highlight of the day widget

A home-screen widget that shows the same highlight as **From Your Highlights** on the home screen: one of your highlights a day, a different one each day. Long-press your home screen → Widgets → NovelForge → Highlight of the day. Tap it to open the reader at that chapter. With no highlights yet it says to highlight passages while you read.

With [App lock](#app-lock) on, the quote is hidden and tapping just opens the app. The widget refreshes when you turn the lock on or off.

**Share as a quote card.** On the home screen's From Your Highlights card, the share icon makes a quote card of the highlight, as described under [Highlights](#highlights).

---

### App shortcuts and Quick Settings tile

Long-press the app icon for **Search**, **Library**, **Updates** and **Continue: <title>**, which opens the book you read last. Add the **Continue reading** tile from the Quick Settings edit screen to open that book from the notification shade. With App lock on, both still ask you to unlock, and the shortcut and tile hide the title. Books in hidden categories are never offered.

## Backup and restore

**Backup:** Settings → Backup → Export. Produces a single JSON file containing:

- Reader settings (theme, font, sizes, modes, tap zones, toggles)
- TTS settings (per-engine: speed, pitch, voice, pauses)
- Library (novels, chapter metadata - but not chapter _content_; downloads are not in the backup)
- Reading progress (per-novel paragraph positions)
- Bookmarks and highlights with notes
- Pronunciation dictionary
- Text replacement rules
- Translation glossaries and which books translate (API keys are not included)
- Vocabulary, with each word's review progress
- Saved searches and watched tags
- Reading stats history
- Categories and custom covers (backup format v3)

The file can be saved to Drive, Dropbox, anywhere.

**Choosing what to include.** Tapping **Backup** first asks what to include: categories, bookmarks and highlights, reading stats, reader and TTS settings, pronunciation and text replacements, translation glossaries, and vocabulary. The library and reading progress are always included. Automatic backups always include everything.

**Automatic backups:** Settings → Backup → Automatic backups. Pick a folder, how often (12 hours, daily, 3 days, weekly) and how many copies to keep (3, 5, 10, 20), or tap **Back up now**. Automatic files are named `novel_forge_auto_*.json` and only those are pruned; manual backups in the same folder are never deleted. If the folder permission is lost, the card says to choose the folder again. Files from before 2.20 named `novel_forge_backup_*` are left alone. Backups made before 2.20 do not contain categories.

**Restore:** Settings → Backup → Import. Pick the JSON file. The confirmation lists what the file contains, with counts. A section the file does not contain (an older backup, or one made with it switched off) is left as it is on this phone; nothing is deleted. Backed-up items are added to or overwrite matching ones.

**What's not in the backup:**

- Downloaded chapter content (re-download after restore - the metadata knows what to fetch)
- The text of imported books. A restore without chapter text brings them back [archived](#archiving-imported-books): opening one reads its text from the file, if the file is still on the device. Books that were archived when the backup was made stay archived.
- The full-text search index and the codex (both are derived from downloaded content, so they rebuild after you re-download - the search index automatically, the codex with one tap of the scan button)
- Voice models (re-download from Settings → Voice models)
- Generated audiobook files (regenerate if needed). The per-book audiobook settings are included; the queue and output folders are not

These are excluded because they're large and re-derivable. Including voice models would push backups to 500 MB+.

**Cross-device:** backup files are platform-portable across Android versions. The internal schema is versioned, so restoring a v1.6 backup on v1.8 works (forward-compatible). Backwards compatibility (v1.8 backup on v1.6) is not guaranteed; downgrades are not a supported flow.

---

## Sync

Settings → Sync keeps your library, reading positions, bookmarks and highlights the same on several devices, without an account. You give NovelForge a WebDAV folder you already have (Nextcloud, a NAS, any WebDAV server) and every device writes its own small file there. There is no NovelForge server.

**Setting up.** Enter the server address (for Nextcloud, `https://cloud.example.com/remote.php/dav/files/NAME/`), username, password and a name for this device. **Test connection** checks the address and login and says what is wrong in plain words. **Save and sync** stores them and syncs at once. The address must be https, and redirects from https to http are refused; a server with its own certificate (typical on a home network) shows its SHA-256 fingerprint and you can choose **Trust this certificate** after checking it. The password is kept encrypted with a key in the Android Keystore and is left out of backups.

**What is synced:** the library (adding and removing books), reading positions, bookmarks, highlights and their notes, categories, per-book looks, reading stats.

**What is not:** chapter text, covers, book files, global reader settings and API keys. An imported book syncs only between devices that have the same file. Moving a book to another source gives it a new identity: the old book is removed from your other devices together with its downloads, and the new one appears there. Reading position is last write wins, so re-reading an earlier chapter on one device moves the others there.

**When it runs.** When the app opens, when you come back to it (at most once every 10 minutes), a couple of minutes after you stop reading, every 12 hours, and on **Sync now**. Runs do not pile up while the phone is offline. The **Sync automatically** switch turns this off without forgetting the login. Settings shows when it last ran and how it went.

**Safeguards.** If a sync would remove more than half your books from this device, or another device removed more than half of the books you have, sync pauses and Settings shows a notice that stays until you answer it, also when the pause happened in the background. For books another device removed you choose **Remove here** or **Keep them** (the books stay and appear again on the other devices); for books this device lost you choose **Remove everywhere**. Restoring an app backup never moves the other devices back to older positions, and a device file that is too large, damaged or from a clock more than a day ahead is skipped and listed with the reason. If a device's clock is more than 2 minutes off the server's, Settings warns you. A device running a newer NovelForge than this one is listed as needing a newer NovelForge until you update. **Disconnect** removes the login from this device only; nothing is deleted on the server or on other devices.

**Privacy.** Sync is off until you set it up. Chapter text and files never leave the phone. Without encryption, the owner of the server can read the titles, authors, highlights, notes and reading times stored there.

**End-to-end encryption (optional).** **End-to-end encryption → Turn on encryption** asks for a passphrase of at least 12 characters (4 or more random words work well) and encrypts your sync data on the phone before upload. The server, and anyone who can see it, then only stores unreadable files; it can still see how many devices sync, the file sizes and when they changed. **If you forget the passphrase, the synced data cannot be recovered by anyone**; the copy on the server becomes unreadable, though the books on each device are not affected and you can start a new sync folder from any device. Devices running an older NovelForge stop syncing until they are updated.

**Joining on another device.** Connect it to the same folder. Settings shows that the folder is encrypted; enter the passphrase once (**Unlock**) and it syncs again. **Change passphrase** keeps the other devices working. **Reset key** makes a new key and removes the other devices' old files; each of them must enter the passphrase again. **Turn off encryption** uploads your data unencrypted again and deletes the encrypted files; other devices are told that encryption was turned off and choose **Sync without encryption** or **Keep paused**. If turning encryption on or off is interrupted, Settings offers to finish it or cancel.

---

## Privacy

Settings → Privacy.

### App lock

Asks for your fingerprint, face, PIN, pattern or password, whichever your phone's screen lock uses, before showing the app. It asks when the app starts and when you come back after more than a minute away. A quick trip to a file picker or the share sheet doesn't count. Unlocking puts you back exactly where you were. While the lock is on, Android 13 and later show a blank card for the app in Recents instead of your page.

It needs a screen lock set in Android's settings. If you remove the screen lock later, the app opens without asking, so you can never be locked out. NovelForge stores no PIN of its own; the check is entirely Android's.

### Incognito mode

While it's on, nothing you read is recorded: no [history](#reading-stats), no stats, no streak, no minutes toward your daily goal. Your place in each book still saves, so you don't lose it. The home screen shows a reminder while it's on. Turn it off and recording picks up from the next chapter you open.

---

## Settings reference

The full settings screen is reachable from the bottom navigation bar.

### Reader

Most reader settings live in the in-reader Quick Settings sheet (palette icon). The system Settings → Reader section is for things that need to persist before you've opened a novel:

- Default reading mode (scroll/paged)
- Default font
- Default theme
- Default font size, line spacing, margins

Whatever's set here is the starting point for new novels; per-novel changes are saved separately. Tap-zone layout is set from Quick Settings and applies app-wide.

### Library folder

- **Choose folder / Change folder / Forget** - see [Library folder](#library-folder)
- **Scan automatically** - toggle (off by default)
- **Import new books archived** - toggle (off by default)
- **Re-import N removed files** - shown when scanned books were removed from the library

### Storage

- **Library database** - current size, and how much compacting would reclaim
- **Archive all imported books** - see [Archiving imported books](#archiving-imported-books)
- **Compact** - see [Giving the space back](#giving-the-space-back)

### Downloads

- **Download on wifi only** - toggle
- **Sources at once** - 1 (default), 2 or 3, in the Downloads screen's queue menu (⋮). Chapters of different sources download side by side; one source never has two chapters at once
- **Pages at once per site** - 1 to 8 (default 4), on the Downloads screen. How many comic pages are fetched from one site at a time, for reading and downloads; pages on screen go first. Higher values can make some sites slow you down or block you
- **Comic pages stored on** - internal storage (default) or an SD card (Settings > Storage, shown only when a removable card is mounted). Switching copies the pages, checks every file, then removes the old copy; it resumes if interrupted. The card keeps pages in the app's own folder (removed on uninstall) and downloads fail with a clear message while it is out. Imported comics stay internal
- **Shrink downloaded pages** - Off (default), 1080 px or 1440 px wide: new source-comic downloads wider than that are re-encoded as smaller WebP (kept only when smaller; GIFs and very tall strips are left alone)

### Updates

- **Check for new chapters** - toggle (off by default)
- **Update check interval** - 6 h / 12 h / 24 h / 48 h / weekly
- **Only on Wi-Fi**, **Only while charging** - toggles (off by default); the periodic check waits for them
- **Skip titles not started**, **Skip titles with unread chapters** - toggles (off by default)
- **Update notifications** - toggle (default on if check is on)
- **Skip completed series** - toggle (default on); titles the source marks Completed are not checked
- **Smart update** - toggle (off by default); checks slow-releasing titles less often
- **Auto-download new chapters** - categories to include or exclude, chapters per title, unread limit

### TTS

- **Default engine** - system / Piper / Kokoro
- **Voice models** - opens the model downloader screen
- **Default voice per engine** - picker for each
- **Default speed, pitch, volume** - sliders
- **Sentence and paragraph pauses** - sliders

### Stats

- **Reset stats** - destructive, asks for confirmation. Wipes the stats database but doesn't touch reading progress or library.

### Backup

- **Export backup** - generate a JSON file, see [Backup and restore](#backup-and-restore)
- **Import backup** - pick a JSON file
- **Automatic backups** - folder, interval, copies to keep, Back up now
- **Import from another app** - see [Import from another app](#import-from-another-app)

### Discovery

- **Public catalogs (AniList, MangaUpdates)** - off by default; allows Charts and Try other titles, see [Charts and other titles](#charts-and-other-titles)

### About

- **Version** - current version number, tap for changelog
- **Source code** - opens the GitHub repo
- **Report a bug** - opens GitHub Issues
- **Pronunciation Dictionary** - separate screen for managing entries (also reachable from Quick Settings)
- **License** - MIT, with a link to the full text and to the source repository

---

## Things that aren't features

Some explicit non-features so expectations match reality:

- **No NovelForge cloud.** The app is offline-first. [Sync](#sync) is optional and goes only to a WebDAV folder you provide yourself; backup/restore stays the manual alternative.
- **No cloud AI unless you add it.** The codex, the relationship graph, and search are local heuristics plus a local index. The only thing that ever sends text out is [translation](#translation) with an AI provider, and only for books you switch it on for, with your own key.
- **No account system.** Never. There is no NovelForge server.
- **No iOS version.** App Store rules conflict with the way this app is built.
- **No Play Store distribution.** Sideload only, see the [README](../README.md) for install steps.
- **No analytics, no telemetry, no crash reporting.** If the app crashes, it crashes. You can file a bug with the steps to reproduce; that's the feedback channel.
- **No premium tier, no donations.** Open-source, free, no paid features. If you want to support the project, support a web novelist.

---

For changes between versions, see the in-app Changelog (Settings → About → Changelog) or the [GitHub Releases page](https://github.com/abhinavxt/novelforge/releases).

## Wide screens

On tablets and unfolded foldables (600 dp wide or more) the bottom navigation bar becomes a navigation rail on the left, and the reader keeps its text in a centred column about 680 dp wide in both scroll and paged mode, with your margin setting added on top. Phone layouts are unchanged.
