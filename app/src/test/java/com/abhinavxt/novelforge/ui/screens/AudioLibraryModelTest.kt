package com.abhinavxt.novelforge.ui.screens

import com.abhinavxt.novelforge.data.audiobook.AudiobookSource
import com.abhinavxt.novelforge.data.database.AudiobookEntity
import com.abhinavxt.novelforge.ui.viewmodel.AudioNovel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioLibraryModelTest {
    private fun made(title: String, voice: String? = "Piper: Ryan (Medium, en-US)") = AudiobookEntity(
        id = title, title = title, author = null, isFolder = true, origin = "imported", trackUri = null, addedAt = 0,
        rootUri = AudiobookSource.partsRoot(
            AudiobookSource.PartsRoot("fp", listOf(AudiobookSource.Part("u", 1, 20, 21)), "novel1", voice)
        )
    )

    private fun added(title: String) = AudiobookEntity(
        id = title, title = title, author = null, rootUri = "content://x", isFolder = false,
        origin = "imported", trackUri = null, addedAt = 0
    )

    private fun folder(name: String) = AudioNovel(name, name.replace('_', ' '), emptyList())

    @Test fun exportInfoReadsNovelAndVoice() {
        val info = exportInfo(made("Mother of Learning"))!!
        assertEquals("novel1", info.novelId)
        assertEquals("Piper: Ryan (Medium, en-US)", info.voice)
        assertNull(exportInfo(added("Mine")))
    }

    @Test fun oldEntriesWithoutNovelIdStillRead() {
        val root = AudiobookSource.PARTS_PREFIX + """{"fingerprint":"a","parts":[{"uri":"u","volume":1,"firstOrd":1,"lastOrd":2}]}"""
        val info = AudiobookSource.readParts(root)
        assertNull(info.novelId)
        assertEquals(1, info.parts.size)
    }

    @Test fun madeInLabelShowsVoiceWithoutDetails() {
        assertEquals("Made in NovelForge · Piper Ryan", madeInLabel("Piper: Ryan (Medium, en-US)"))
        assertEquals("Made in NovelForge", madeInLabel(null))
        assertEquals("Made in NovelForge", madeInLabel("  "))
    }

    @Test fun exportsComeFirst() {
        val books = listOf(added("A"), made("B"), added("C"), made("D"))
        assertEquals(listOf("B", "D", "A", "C"), exportsFirst(books).map { it.id })
    }

    @Test fun legacyFolderOfARegisteredBookIsFolded() {
        val (shown, folded) = splitLegacyFolders(
            listOf(folder("Mother_of_Learning"), folder("The_Runesmith")), listOf(made("Mother of Learning"))
        )
        assertEquals(listOf("The_Runesmith"), shown.map { it.folderName })
        assertEquals(listOf("Mother_of_Learning"), folded.map { it.folderName })
    }

    @Test fun nothingFoldedWithoutAnExportEntryOrForAddedBooks() {
        val novels = listOf(folder("Mother_of_Learning"))
        assertEquals(novels to emptyList<AudioNovel>(), splitLegacyFolders(novels, emptyList()))
        assertEquals(novels to emptyList<AudioNovel>(), splitLegacyFolders(novels, listOf(added("Mother of Learning"))))
    }
}
