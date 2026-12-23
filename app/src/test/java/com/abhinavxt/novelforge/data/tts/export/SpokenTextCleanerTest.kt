package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.tts.export.SpokenTextCleaner.Kind
import com.abhinavxt.novelforge.data.tts.export.SpokenTextCleaner.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenTextCleanerTest {

    private fun spoken(vararg p: String, title: String? = null, number: Int? = null, novel: String? = null,
                       announce: Boolean = false) =
        SpokenTextCleaner.clean(p.toList(), title, number, novel, SpokenTextCleaner.Options(announceTitle = announce))

    private fun texts(r: SpokenTextCleaner.CleanResult) = r.spokenParagraphs.map { it.text }

    private fun assertKept(vararg p: String) {
        val r = spoken(*p)
        assertEquals(p.toList(), texts(r))
        assertTrue("unexpected removals: ${r.removed}", r.removed.isEmpty())
    }

    // ---- title repeat + announcement

    @Test fun repeatedTitleAndChapterHeadingDropped() {
        val r = spoken("Chapter 12", "The Lost Sword", "Kael woke at dawn.", title = "The Lost Sword", number = 12)
        assertEquals(listOf("Kael woke at dawn."), texts(r))
        assertEquals(listOf(Rule.TITLE_REPEAT, Rule.TITLE_REPEAT), r.removed.map { it.rule })
    }

    @Test fun combinedHeadingFuzzyOnPunctuationAndNumbering() {
        val r = spoken("Chapter 012 – The Lost Sword!", "He ran.", title = "The Lost Sword", number = 12)
        assertEquals(listOf("He ran."), texts(r))
    }

    @Test fun novelTitleAtTopDropped() {
        val r = spoken("Shadow Slave", "Chapter 3", "Text.", title = "Awakening", number = 3, novel = "Shadow Slave")
        assertEquals(listOf("Text."), texts(r))
    }

    @Test fun firstHeadingDroppedEvenWithDifferentNumber() {
        assertEquals(listOf("x"), texts(spoken("Chapter 12 – Title", "x", title = "Title", number = 11)))
        assertEquals(listOf("x"), texts(spoken("Chapter 13", "x", title = "T", number = 12)))
    }

    @Test fun laterHeadingWithDifferentNumberKept() {
        assertEquals(listOf("x", "Chapter 13"), texts(spoken("x", "Chapter 13", title = "T", number = 12)))
    }

    @Test fun numberOnlyTitleNotRepeated() {
        assertEquals("Chapter 12.", SpokenTextCleaner.announcement("12", 12))
    }

    @Test fun shortTitleDoesNotEatQuotedDialogue() {
        assertEquals(listOf("\"Run!\"", "He ran."), texts(spoken("\"Run!\"", "He ran.", title = "Run", number = 1)))
        assertEquals(listOf("Run!", "He ran."), texts(spoken("Run!", "He ran.", title = "Run", number = 1)))
        assertEquals(listOf("He ran."), texts(spoken("Run", "He ran.", title = "Run", number = 1)))
    }

    @Test fun localisedChapterWord() {
        val r = SpokenTextCleaner.clean(listOf("Body."), "Foo", 3, null, SpokenTextCleaner.Options(chapterWord = "Capítulo"))
        assertEquals("Capítulo 3. Foo.", r.spokenParagraphs[0].text)
    }

    @Test fun healthBarIsNotSeparator() {
        assertKept("■■■□□", "●●○○○")
    }

    @Test fun titleWordsInsideProseKept() {
        val r = spoken("The Lost Sword gleamed in the dark.", title = "The Lost Sword", number = 1)
        assertEquals(listOf("The Lost Sword gleamed in the dark."), texts(r))
    }

    @Test fun titleOnlyDroppedAtTopNotLater() {
        val r = spoken("Kael woke.", "The Lost Sword", title = "The Lost Sword", number = 1)
        assertEquals(listOf("Kael woke.", "The Lost Sword"), texts(r))
    }

    @Test fun announcementInserted() {
        val r = spoken("Chapter 12", "Body.", title = "The Lost Sword", number = 12, announce = true)
        assertEquals(listOf("Chapter 12. The Lost Sword.", "Body."), texts(r))
        assertEquals(Kind.ANNOUNCEMENT, r.spokenParagraphs[0].kind)
        assertEquals(-1, r.spokenParagraphs[0].sourceIndex)
        assertEquals(1, r.spokenParagraphs[1].sourceIndex)
    }

    @Test fun announcementNotDoubledWhenTitleHasChapter() {
        assertEquals("Chapter 12: Foo.", SpokenTextCleaner.announcement("Chapter 12: Foo", 12))
    }

    @Test fun noAnnouncementWithoutTitleOrNumber() {
        assertEquals(null, SpokenTextCleaner.announcement(null, null))
    }

    // ---- separators

    @Test fun separatorsBecomeOnePause() {
        val r = spoken("A.", "***", "———", "◇◇◇", "* * *", "---", "===", "~~~", "<hr>", "B.")
        assertEquals(listOf("A.", "", "B."), texts(r))
        assertEquals(Kind.PAUSE, r.spokenParagraphs[1].kind)
        assertEquals(8, r.removed.count { it.rule == Rule.SEPARATOR })
    }

    @Test fun ellipsisAndSingleDashAreSpeech() {
        assertKept("...", "—", "…", "Fine.")
    }

    // ---- notes

    @Test fun noteParagraphStyles() {
        val notes = listOf(
            "TL Note: this is a pun in Korean.", "TL note - means 'sword'.", "T/N: honorific.", "T/N honorific.",
            "TN: see glossary.", "Translator's note: edited lightly.", "Translator’s Note – thanks!",
            "A/N: thanks for reading!", "Author's note: no chapter Friday.",
            "Editor: Mike", "*A/N: italic style*",
        )
        for (n in notes) {
            val r = spoken("Before.", n, "After.")
            assertEquals("kept: $n", listOf("Before.", "After."), texts(r))
            assertEquals(Rule.NOTE, r.removed.single().rule)
        }
    }

    @Test fun inlineBracketedNotesRemovedStoryKept() {
        val r = spoken("He drew the blade [TL: a katana] and charged (T/N: he was brave) toward them [A/N thanks!].")
        assertEquals(listOf("He drew the blade and charged toward them."), texts(r))
        assertEquals(3, r.removed.size)
        val s = r.removed[0]
        assertEquals("[TL: a katana] ", s.text)
        assertEquals(0, s.paragraphIndex)
    }

    @Test fun bracketedNoteParagraphWithStoryAfterKeepsStory() {
        val r = spoken("(TL note: lit. 'fire') The fire roared.")
        assertEquals(listOf("The fire roared."), texts(r))
    }

    @Test fun bracketedNoteOnlyParagraphDropped() {
        val r = spoken("[TL: this is a pun]", "Next.")
        assertEquals(listOf("Next."), texts(r))
    }

    @Test fun nestedBracketsInNote() {
        val r = spoken("Go (T/N: he said (loudly) go) now.")
        assertEquals(listOf("Go now."), texts(r))
    }

    @Test fun unclosedNoteBracketKept() {
        assertKept("He said (T/N: unfinished and never closed")
    }

    @Test fun ordinaryNoteWordsKept() {
        assertKept(
            "\"Note: the door is locked,\" she whispered.",
            "Note: this was not the first time he had lied.",
            "Author Daniel Moore had never seen anything like it.",
            "Author's notes were scattered across the desk.",
            "Editor Jenkins slammed the door.",
            "The translator's note was folded into the book.",
            "(Ed was late again.)",
            "(Tn the wind howled.)",
            "\"ED: come in!\" the radio crackled.",
            "ED: I told you not to go.",
            "PR: checked and approved by the board, he said.",
            "TN was the initials on the crate.",
        )
    }

    // ---- urls / watermarks

    @Test fun inlineUrlsAndDomainsRemoved() {
        val r = spoken("Visit https://example.com/page?x=1 now, or www.foo-bar.net, or mysite.org.")
        assertEquals(listOf("Visit now, or, or."), texts(r))
        assertTrue(r.removed.all { it.rule == Rule.URL })
    }

    @Test fun bracketedEdAndPrNotesRemoved() {
        assertEquals(listOf("Fine."), texts(spoken("Fine. [ED: typo fixed] (PR: ok)")))
    }

    @Test fun urlStopsAtCjkAndDashes() {
        assertEquals(listOf("详见，然后他走进了房间，故事继续。"), texts(spoken("详见 www.example.com，然后他走进了房间，故事继续。")))
        assertEquals(listOf("—he said"), texts(spoken("https://x.com/page—he said")))
    }

    @Test fun storyDomainMentionsKept() {
        assertKept("I know.Net was slow.", "She ordered it from Amazon.com yesterday.", "He opened Example.com and sighed.")
    }

    @Test fun promoLookalikesKept() {
        assertKept(
            "Join the Discord call, Kai muttered, and waited for the invite.",
            "Follow the money trail to PayPal, Mia thought.",
            "Discord: hey guys, anyone online?",
        )
    }

    @Test fun hugeInputsAreFast() {
        for (input in listOf("a.".repeat(10_000), "a-".repeat(10_000), "http://" + "a".repeat(20_000), "visit " + "a.b.".repeat(5_000))) {
            val t0 = System.nanoTime()
            spoken(input)
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("took $ms ms", ms < 200)
        }
    }

    @Test fun spansRebuildOriginal() {
        val p = "Go to www.example.com , read  (T/N: lit.) now . Visit foo.com."
        val r = spoken(p)
        // Rebuild by walking spans in order against the original.
        val sb = StringBuilder(); var pos = 0; var spoken = r.spokenParagraphs.single().text; var si = 0
        for (s in r.removed.sortedBy { it.start }) {
            val keep = s.start - pos
            sb.append(spoken, si, si + keep); si += keep
            sb.append(s.text); pos = s.end
        }
        sb.append(spoken.substring(si))
        assertEquals(p, sb.toString())
    }

    @Test fun urlOnlyParagraphDropped() {
        val r = spoken("https://novel-site.com/chapter-5", "Text.")
        assertEquals(listOf("Text."), texts(r))
    }

    @Test fun urlSpanOffsetsMapToOriginal() {
        val p = "Go to www.example.com today."
        val r = spoken(p)
        val s = r.removed.single()
        assertEquals("www.example.com ", p.substring(s.start, s.end))
        assertEquals("Go to today.", texts(r).single())
    }

    @Test fun bareWwwInDialogueKept() {
        assertKept(
            "\"Why do they say www before everything?\" Mia asked.",
            "\"Double-u double-u double-u,\" he mumbled, \"the www of the world.\"",
            "She typed www and stared at the empty screen.",
        )
    }

    @Test fun ordinaryDotsKept() {
        assertKept(
            "He said stop.Now go.",
            "It was 3.5 meters long, i.e. very long, e.g. huge.",
            "Mr.Smith arrived.",
            "She loved the net. The org chart was dull.",
        )
    }

    @Test fun watermarkLinesRemoved() {
        val lines = listOf(
            "Read latest chapters at NovelBin.com",
            "Please read the latest chapters at www.freewebnovel.com",
            "Find this and other great novels on novelfull.net",
            "Visit lightnovelworld.com for the best novel reading experience",
            "If you find any errors ( Ads popup, ads redirect, broken links, non-standard content, etc.. ), Please let us know < report chapter > so we can fix it asap.",
            "Support me on Patreon to read 10 chapters ahead!",
            "Join the Discord: https://discord.gg/abc123",
            "Patreon: patreon.com/someauthor",
            "Follow me on Ko-fi for bonus chapters.",
        )
        for (l in lines) {
            val r = spoken("Real text.", l)
            assertEquals("kept: $l", listOf("Real text."), texts(r))
            assertEquals(Rule.WATERMARK, r.removed.single { it.paragraphIndex == 1 }.rule.let { if (it == Rule.URL) Rule.WATERMARK else it })
        }
    }

    @Test fun ordinaryProseNearWatermarkWordingKept() {
        assertKept(
            "Read the latest chapters at the library, she told him, then closed the book.",
            "He opened Discord and posted a message about the guild raid.",
            "Kael wanted to join the Discord server his friends used.",
            "\"Support me on Patreon,\" the street musician joked.",
            "She wanted to visit the village for the best view of the sunrise.",
            "Find this and other lost things in the attic.",
            "The Patreon of the old court gave generously.",
        )
    }

    @Test fun blankParagraphsDroppedSilently() {
        val r = spoken("", "  ", "Text.")
        assertEquals(listOf("Text."), texts(r))
        assertTrue(r.removed.isEmpty())
    }

    @Test fun togglesDisableRules() {
        val off = SpokenTextCleaner.Options(false, false, false, false, false, false)
        val input = listOf("Chapter 1", "***", "TL Note: x", "Read latest chapters at a.com", "go www.a.com")
        val r = SpokenTextCleaner.clean(input, "T", 1, null, off)
        assertEquals(input, texts(r))
    }

    @Test fun realisticChapter() {
        val r = SpokenTextCleaner.clean(
            listOf(
                "Chapter 45: The Siege", "The Siege", "",
                "The walls shook (T/N: lit. 'trembled like leaves') as the first stone landed.",
                "\"Hold the line!\" Garrick roared.",
                "◇◇◇",
                "Morning came slowly.",
                "A/N: Thanks for 1k followers! Join my Discord at discord.gg/xyz",
                "Read latest chapters at NovelHub.net",
                "Support the author on Patreon!",
            ),
            "The Siege", 45, "War Eternal", SpokenTextCleaner.Options(),
        )
        assertEquals(
            listOf("Chapter 45. The Siege.", "The walls shook as the first stone landed.", "\"Hold the line!\" Garrick roared.", "", "Morning came slowly."),
            texts(r),
        )
        assertFalse(r.removed.isEmpty())
    }

    @Test fun zeroPaddedChapterHeadingMatchesANumberedTitle() {
        val r = SpokenTextCleaner.clean(
            listOf("Chapter 001 Good Morning Brother", "He woke up."), "1. Good Morning Brother", 1, "Novel",
            SpokenTextCleaner.Options(announceTitle = false),
        )
        assertEquals(listOf("He woke up."), r.spokenParagraphs.map { it.text })
    }

    @Test fun announcementDoesNotDoubleANumberTheTitleAlreadyHas() {
        assertEquals("1. Good Morning Brother.", SpokenTextCleaner.announcement("1. Good Morning Brother", 1))
    }
}
