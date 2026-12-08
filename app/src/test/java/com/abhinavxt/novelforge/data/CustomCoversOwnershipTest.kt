package com.abhinavxt.novelforge.data

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomCoversOwnershipTest {
    private fun tmp(): File = Files.createTempDirectory("cc").toFile()

    @Test fun ownedFileInsideDirIsAccepted() {
        val dir = File(tmp(), "covers/custom").also { it.mkdirs() }
        val f = File(dir, customCoverName("n1", 123L, "jpg")).also { it.writeText("x") }
        assertTrue(CustomCovers.isOwned(f.absolutePath, dir))
        assertTrue(CustomCovers.isOwned(f.absolutePath))
        CustomCovers.deleteOwned(f.absolutePath, dir)
        assertFalse(f.exists())
    }

    @Test fun foreignPathsAreRejectedAndNotDeleted() {
        val root = tmp()
        val dir = File(root, "covers/custom").also { it.mkdirs() }
        val outside = File(root, "novelforge.db").also { it.writeText("x") }
        val traversal = File(dir, "../../novelforge.db")
        assertFalse(CustomCovers.isOwned(outside.absolutePath, dir))
        assertFalse(CustomCovers.isOwned(traversal.path, dir))
        CustomCovers.deleteOwned(traversal.path, dir)
        CustomCovers.deleteOwned(outside.absolutePath)
        assertTrue(outside.exists())
        assertFalse(CustomCovers.isOwned(null, dir))
        assertFalse(CustomCovers.isOwned("", dir))
    }

    @Test fun symlinkEscapeIsRejected() {
        val root = tmp()
        val dir = File(root, "covers/custom").also { it.mkdirs() }
        val target = File(root, "secret.jpg").also { it.writeText("x") }
        val link = File(dir, customCoverName("n1", 1L, "jpg"))
        Files.createSymbolicLink(link.toPath(), target.toPath())
        assertFalse(CustomCovers.isOwned(link.absolutePath, dir))
        CustomCovers.deleteOwned(link.absolutePath, dir)
        assertTrue(target.exists())
    }
}
