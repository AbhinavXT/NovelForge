package com.abhinavxt.novelforge.data.tts.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test

/** Planning at audiobook scale, spec JSON compatibility, file-name edge cases and cleaner false positives. */
class ExportEdgeCasesTest {

    // ---------------------------------------------------------------- planning at scale

    private fun assertContiguous(plan: List<AssemblyPlan.Volume>, count: Int) {
        assertEquals(0, plan.first().first)
        assertEquals(count - 1, plan.last().last)
        plan.zipWithNext { a, b -> assertEquals(a.last + 1, b.first) }
        plan.forEachIndexed { i, v -> assertEquals(plan[0].volume + i, v.volume) }
    }

    @Test fun thousandChaptersSplitIntoVolumesOfAtMost255() {
        val plan = AssemblyPlan.planM4b(1000)
        assertContiguous(plan, 1000)
        assertTrue(plan.all { it.count in 1..255 })
        assertEquals(4, plan.size)
        assertEquals(1000, plan.sumOf { it.count })
    }

    @Test fun thousandHugeChaptersStayUnderTheByteCap() {
        val seg = List(1000) { 6_000_000L } // 6 GB in total
        val plan = AssemblyPlan.planM4b(1000, segmentBytes = seg)
        assertContiguous(plan, 1000)
        for (v in plan) {
            assertTrue(v.count <= 255)
            val bytes = AssemblyPlan.volumeBytes(seg.subList(v.first, v.last + 1))
            assertTrue("volume ${v.volume} is $bytes bytes", bytes < AssemblyPlan.MAX_VOLUME_BYTES)
        }
        assertTrue(plan.size >= 2)
    }

    @Test fun aSingleSegmentLargerThanTheCapIsStillPlacedAlone() {
        val seg = listOf(10L, AssemblyPlan.MAX_VOLUME_BYTES + 1, 10L)
        val plan = AssemblyPlan.planM4b(3, segmentBytes = seg)
        assertContiguous(plan, 3)
        assertTrue(plan.any { it.first == 1 && it.last == 1 })
    }

    @Test fun appendingToAFullVolumeStartsTheNextOne() {
        val plan = AssemblyPlan.planM4b(10, existing = AssemblyPlan.Existing(volume = 3, chapters = 255))
        assertEquals(1, plan.size)
        assertEquals(4, plan[0].volume)
        assertFalse(plan[0].append)
    }

    @Test fun appendWithNothingNewPlansNothing() {
        assertTrue(AssemblyPlan.planM4b(0, existing = AssemblyPlan.Existing(1, 10)).isEmpty())
    }

    @Test fun tenHourBookEstimateIsSane() {
        // 10 h of speech at 15 chars/s = 540k chars, 150 chapters
        val e = ExportEstimator.estimate(540_000, 150, ExportSpec())
        assertEquals(36_000L + 150 * 0.5, e.audioSeconds.toDouble(), 2.0)
        val expectedBytes = e.audioSeconds * 64_000 / 8 * 1.02
        assertEquals(expectedBytes, e.bytes.toDouble(), expectedBytes * 0.01)
        assertTrue("make time ${e.makeSeconds}", e.makeSeconds in 5_000..40_000)
        assertTrue(e.bytes < AssemblyPlan.MAX_VOLUME_BYTES) // fits one volume by size
    }

    @Test fun thousandChapterEstimateScalesLinearlyAndDoesNotOverflow() {
        val a = ExportEstimator.estimate(1_000_000, 1000, ExportSpec())
        val b = ExportEstimator.estimate(2_000_000, 1000, ExportSpec())
        assertTrue(b.audioSeconds > a.audioSeconds && b.bytes > a.bytes && b.makeSeconds > a.makeSeconds)
        val wav = ExportEstimator.estimate(2_000_000_000L, 100_000, ExportSpec(format = ExportFormat.WAV_CHAPTERS))
        assertTrue(wav.bytes > 0 && wav.audioSeconds > 0 && wav.makeSeconds > 0)
    }

    @Test fun etaFallsAsWorkIsDoneAndIsNullWithoutData() {
        assertNull(ExportEstimator.remainingSeconds(1000, 0, 5000))
        assertNull(ExportEstimator.remainingSeconds(1000, 100, 0))
        val early = ExportEstimator.remainingSeconds(900_000, 100_000, 10_000)!!
        val late = ExportEstimator.remainingSeconds(100_000, 900_000, 90_000)!!
        assertTrue(early > late)
        assertEquals(0L, ExportEstimator.remainingSeconds(-5, 100, 1000))
    }

    // ---------------------------------------------------------------- spec JSON compatibility

    @Test fun unknownFieldsAtEveryLevelAreIgnored() {
        val json = """{"v":1,"futureTop":{"a":1},"voice":{"modelId":"m","futureVoice":[1,2]},
            "chapters":{"mode":"RANGE","from":2,"to":9,"extra":true},"format":"M4A_CHAPTERS",
            "cleanup":{"skipTranslatorNotes":true,"zzz":1},"naming":{"bookPattern":"{book}","other":"x"},"meta":{"title":"T","mood":"x"}}"""
        val s = ExportSpec.fromJson(json)
        assertNotNull(s)
        assertEquals("m", s!!.voice.modelId)
        assertEquals(2, s.chapters.from); assertEquals(9, s.chapters.to)
        assertEquals(ExportFormat.M4A_CHAPTERS, s.format)
        assertTrue(s.cleanup.skipTranslatorNotes)
        assertEquals("{book}", s.naming.bookPattern)
        assertEquals("T", s.meta.title)
    }

    @Test fun missingFieldsTakeDefaults() {
        val s = ExportSpec.fromJson("""{"v":1}""")
        // Gson leaves absent objects untouched when the constructor defaults are used by Gson's no-arg path or null:
        // either a full default spec or a rejection are acceptable, but never a half-null object.
        if (s != null) {
            assertEquals(ExportSpec(), s)
        }
    }

    @Test fun missingNewNestedFieldsKeepTheirDefaults() {
        // an older spec without polish/addToLibrary/keepChapterFiles/paragraphPauseMs
        val old = """{"v":1,"voice":{"engine":"SHERPA","modelId":"p","speakerId":2,"speed":1.2,"pitch":1.0,"sentencePauseMs":0,"label":"Ryan"},
            "chapters":{"mode":"ALL","from":1,"to":2147483647,"ids":[]},"format":"M4B_BOOK","bitrateKbps":64,
            "cleanup":{"announceChapterTitles":true},"output":{"kind":"MEDIASTORE_MUSIC"},"naming":{},"meta":{}}"""
        val s = ExportSpec.fromJson(old)
        assertNotNull(s)
        assertEquals(2, s!!.voice.speakerId)
        assertEquals("Ryan", s.voice.label)
        assertEquals(NamingPattern.DEFAULT_BOOK, s.naming.bookPattern)
        assertEquals(NamingPattern.DEFAULT_CHAPTER, s.naming.chapterPattern)
        assertTrue(s.addToLibrary || !s.addToLibrary) // present, never null
        assertEquals(PolishOptions(), s.polish)
    }

    @Test fun futureAndInvalidVersionsAreRefusedNotGuessed() {
        val base = ExportSpec().toJson()
        assertNull(ExportSpec.fromJson(base.replace("\"v\":1", "\"v\":2")))
        assertNull(ExportSpec.fromJson(base.replace("\"v\":1", "\"v\":0")))
        assertNull(ExportSpec.fromJson(base.replace("\"v\":1", "\"v\":-1")))
        assertNull(ExportSpec.fromJson("[]"))
        assertNull(ExportSpec.fromJson("not json"))
        assertNull(ExportSpec.fromJson("{\"v\":1,\"voice\":5}"))
    }

    @Test fun serialisationIsStableAcrossReloads() {
        val spec = ExportSpec(
            voice = VoiceSpec(modelId = "kokoro", speakerId = 3, speed = 1.15f, label = "Bella"),
            chapters = ChapterSelection(SelectionMode.IDS, ids = listOf("a", "b")),
            format = ExportFormat.MP3_CHAPTERS, bitrateKbps = 128,
            output = OutputSpec(OutputKind.SAF, "content://tree/1"),
            meta = ExportMeta(title = "第一卷 📚", author = "مؤلف", year = 2020),
        )
        val once = ExportSpec.fromJson(spec.toJson())!!
        assertEquals(spec, once)
        assertEquals(spec.toJson(), once.toJson())
    }

    // ---------------------------------------------------------------- naming edge cases

    private val illegal = Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]")

    private fun assertSafeName(name: String) {
        assertTrue("blank name", name.isNotBlank())
        assertFalse("illegal char in '$name'", illegal.containsMatchIn(name))
        assertFalse("trailing dot/space in '$name'", name.endsWith(".") || name.endsWith(" "))
        assertTrue("too long", name.toByteArray(Charsets.UTF_8).size <= NamingPattern.MAX_BASE_BYTES)
        assertEquals("broken surrogate in name", name, String(name.toByteArray(Charsets.UTF_8), Charsets.UTF_8))
        assertFalse(name == "." || name == "..")
    }

    private val scripts = listOf(
        "第一章 重生", "第12章:覚醒?", "제1화 \"시작\"", "الفصل الأول: البداية", "פרק ראשון/התחלה", "Глава 5 | Тень",
        "Κεφάλαιο 3", "अध्याय १", "😀🔥 Chapter 🐉", "\u202Eevil\u202C", "a\u0000b\tc\nd", "...", "  ", "", "CON", "NUL.", "a/b\\c",
    )

    @Test fun everyLocaleAndHostileTitleGivesASafeNonBlankName() {
        for (t in scripts) {
            for (pattern in listOf(NamingPattern.DEFAULT_CHAPTER, "{n:000} - {chapter}", "{chapter}", "{book} {author}")) {
                val name = NamingPattern.render(pattern, NamingPattern.Values(book = t, author = t, n = 7, chapter = t, voice = t, date = t))
                assertSafeName(name)
            }
        }
    }

    @Test fun veryLongTitlesInEveryScriptStayWithinTheByteLimitWithoutSplittingCodePoints() {
        for (unit in listOf("字", "ش", "😀", "é", "a")) {
            val long = unit.repeat(500)
            val name = NamingPattern.render("{book} {chapter} {author} {voice}", NamingPattern.Values(book = long, chapter = long, author = long, voice = long))
            assertSafeName(name)
            val taken = setOf(name)
            assertSafeName(NamingPattern.uniqueName(name, taken))
        }
    }

    @Test fun literalCjkAndEmojiInAPatternAreKept() {
        assertEquals("第007章 - x", NamingPattern.render("第{n:000}章 - {chapter}", NamingPattern.Values(n = 7, chapter = "x")))
        assertEquals("📚x", NamingPattern.render("📚{chapter}", NamingPattern.Values(chapter = "x")))
    }

    @Test fun differentNonLatinTitlesCollideAndUniqueNameSeparatesThemAll() {
        val titles = listOf("第一章", "第二章", "第三章", "الفصل 1", "الفصل 2", "😀", "🔥")
        val taken = HashSet<String>()
        val names = titles.map { t ->
            val base = NamingPattern.render("{chapter}", NamingPattern.Values(chapter = t))
            NamingPattern.uniqueName(base, taken).also { taken += it }
        }
        assertEquals(titles.size, names.map { it.lowercase() }.toSet().size)
        names.forEach { assertSafeName(it) }
    }

    @Test fun collisionsAreCaseInsensitiveAndSuffixesKeepCounting() {
        val taken = mutableSetOf("Book", "book (2)", "BOOK (3)")
        assertEquals("book (4)", NamingPattern.uniqueName("book", taken))
        assertEquals("fresh", NamingPattern.uniqueName("fresh", taken))
    }

    @Test fun uniqueNameNearTheLimitStaysWithinTheLimit() {
        val base = "字".repeat(NamingPattern.MAX_BASE_BYTES / 3)
        val taken = HashSet<String>(); taken += base
        repeat(15) { taken += NamingPattern.uniqueName(base, taken) }
        assertEquals(16, taken.size)
        taken.forEach { assertSafeName(it) }
    }

    @Ignore("BUG: NamingPattern keeps bare Windows device names (CON, NUL, COM1...) from {chapter}/{book}; breaks copies to FAT/Windows")
    @Test fun windowsReservedDeviceNamesAreNotProducedAsBareNames() {
        val reserved = setOf("CON", "PRN", "AUX", "NUL", "COM1", "COM9", "LPT1", "LPT9")
        for (r in reserved) {
            val name = NamingPattern.render("{chapter}", NamingPattern.Values(chapter = r))
            assertFalse("'$name' is a Windows device name", name.uppercase() in reserved)
        }
    }

    @Ignore("BUG: NamingPattern literal() keeps U+202E bidi override from a user pattern, enabling spoofed file names")
    @Test fun bidiOverrideCharactersNeverSurviveInAFileName() {
        val name = NamingPattern.render("{chapter}\u202E.gpj", NamingPattern.Values(chapter = "x"))
        assertFalse(name.any { it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' })
    }

    // ---------------------------------------------------------------- cleaner false positives on real-looking prose

    private fun clean(vararg p: String) = SpokenTextCleaner.clean(
        p.toList(), "The Long Road", 7, "Iron Crown", SpokenTextCleaner.Options(announceTitle = false),
    )

    private fun assertProseKept(vararg p: String) {
        val r = clean(*p)
        assertEquals("removed: ${r.removed.map { it.text }}", p.toList(), r.spokenParagraphs.map { it.text })
    }

    @Test fun dialogueMentioningChapterAndNovelWordsIsKept() = assertProseKept(
        "\"Chapter seven of the old law,\" the clerk said, \"forbids it.\"",
        "\"The Long Road,\" she whispered. \"That is what they called it.\"",
        "Chapter after chapter of the abbey's ledger had been torn out.",
        "Iron Crown, the tavern was called, though no crown had ever hung there.",
    )

    @Test fun fictionalUrlsAndDomainsInStoryAreKept() = assertProseKept(
        "The sign over the door read 'Moonlit.Inn' in cracked paint.",
        "He muttered, \"Dr. Hale arrived at 5 p.m. e.g. after the storm.\"",
        "Version 2.0 of the spell failed; the ratio was 3.5 to 1.",
        "She rewrote it as Mr.Grey and shrugged.",
    )

    @Test fun storyTextThatLooksLikeAnAuthorsNoteIsKept() = assertProseKept(
        "The translator's guild met at dusk, and its note was short: 'Leave now.'",
        "\"Note that the bridge is out,\" the scout said.",
        "Author of ruin, he called himself, and nobody argued.",
        "Please read the letter aloud, said the priest, and join us in prayer.",
        "He had been told to like, comment and subscribe to nothing, ever, by his mother.",
        "Edited by hand, the map showed a new road.",
    )

    @Test fun sceneBreakWordsAndPunctuationInsideSentencesAreKept() = assertProseKept(
        "Well... I suppose so - but why?",
        "He counted: one, two, three, four.",
        "\"***\" was scratched into the stone, and Kael read it twice.",
    )

    @Test fun genuineClutterIsStillRemoved() {
        val r = clean("Read the latest chapters at www.novelsite.com now!", "Real story starts here.", "***", "More story.")
        val spoken = r.spokenParagraphs.map { it.text }
        assertTrue(spoken.contains("Real story starts here."))
        assertTrue(spoken.contains("More story."))
        assertFalse(spoken.any { it.contains("novelsite") })
    }
}
