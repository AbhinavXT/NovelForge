package com.abhinavxt.novelforge.data.manga

/** One chapter of an imported comic: its title and its page paths in reading order. */
data class ComicChapterPlan(val title: String, val paths: List<String>)

/**
 * Decides which archive/folder entries are pages and how they group into
 * chapters. Pure Kotlin (no Android types) so it is covered by JVM tests.
 */
object ComicLayout {

    val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

    /**
     * Normalises an entry name to a relative '/'-separated path, or null when it
     * must never be used: absolute, containing a ".." segment, or empty.
     * Output file names are generated, so this is a second line of defence for
     * zip-slip, and it keeps hostile names out of chapter grouping.
     */
    fun safePath(raw: String): String? {
        val p = raw.replace('\\', '/')
        if (p.startsWith("/") || p.contains('\u0000')) return null
        if (Regex("^[A-Za-z]:").containsMatchIn(p)) return null
        val segments = p.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.isEmpty() || segments.any { it == ".." }) return null
        return segments.joinToString("/")
    }

    fun extensionOf(path: String): String =
        path.substringAfterLast('/').substringAfterLast('.', "").lowercase()

    /** Mac resource forks, dotfiles and Windows thumbnail caches. */
    fun isJunk(path: String): Boolean {
        val segments = path.replace('\\', '/').split('/')
        if (segments.any { it == "__MACOSX" }) return true
        if (segments.any { it.startsWith(".") }) return true
        val name = segments.last().lowercase()
        return name == "thumbs.db" || name == "desktop.ini"
    }

    /** True for a safe, non-junk entry with an image extension. */
    fun isPage(raw: String): Boolean {
        val p = safePath(raw) ?: return false
        return !isJunk(p) && extensionOf(p) in IMAGE_EXTENSIONS
    }

    /**
     * Groups page paths into chapters. Every folder that directly holds images
     * is a chapter, ordered naturally; images at the root form chapter 1 (and
     * come first); a single wrapper folder around everything is stripped when
     * deciding chapters and titles. [ComicChapterPlan.paths] are the normalised
     * original paths, so callers can open the entries they name.
     */
    fun group(rawPaths: List<String>): List<ComicChapterPlan> {
        val pages = rawPaths.filter { isPage(it) }.mapNotNull { safePath(it) }.distinct()
        if (pages.isEmpty()) return emptyList()

        val stripped = stripWrapper(pages)
        val byDir = pages.indices.groupBy { stripped[it].substringBeforeLast('/', "") }
        val dirs = byDir.keys.sortedWith(NaturalOrder)
        return dirs.mapIndexed { index, dir ->
            val title = if (dir.isEmpty()) "Chapter ${index + 1}" else dir.substringAfterLast('/')
            ComicChapterPlan(title, byDir.getValue(dir).map { pages[it] }.sortedWith(NaturalOrder))
        }
    }

    /** Strips one wrapper folder shared by every page ("Series/Ch 1/001.jpg" -> "Ch 1/001.jpg"). */
    fun stripWrapper(pages: List<String>): List<String> {
        if (pages.isEmpty() || !pages.all { it.contains('/') }) return pages
        if (pages.map { it.substringBefore('/') }.distinct().size != 1) return pages
        return pages.map { it.substringAfter('/') }
    }
}
