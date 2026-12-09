package com.abhinavxt.novelforge.data.manga

import android.content.Context
import android.os.Environment
import java.io.File
import java.security.MessageDigest

/**
 * The one place that turns a novel id into its page directory. Pages of source comics live under the
 * active root (`filesDir/manga`, or `<SD card app dir>/manga` after [configureRoot]); imported comics
 * (`local_*` ids) always stay under `filesDir/manga` because they are the user's own copy and the
 * importer stages them there.
 */
object MangaPaths {
    private val SAFE = Regex("[A-Za-z0-9_][A-Za-z0-9._-]*")
    private const val MAX_BYTES = 150
    const val UNAVAILABLE_MESSAGE = "The SD card is not available. Insert it, or switch comic storage back to internal in Settings."

    @Volatile private var configured: File? = null

    /** Sets the active root for source comics (null = internal). Called at startup and when a move switches over. */
    fun configureRoot(dir: File?) { configured = dir }

    fun internalRoot(filesDir: File) = File(filesDir, "manga")

    /** Active root for source comics. */
    fun root(filesDir: File): File = configured ?: internalRoot(filesDir)

    /** False when the active root sits on a volume that is gone (card removed). Internal is always available. */
    fun isRootAvailable(): Boolean = isAvailable(configured)

    internal fun isAvailable(root: File?): Boolean = root == null || root.parentFile?.isDirectory == true

    /** Free bytes on the volume of the active root (nearest existing parent). */
    fun usableSpace(filesDir: File): Long =
        generateSequence(root(filesDir)) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace ?: 0L

    /** Imported comics never move off internal storage. */
    internal fun internalOnly(novelId: String) = novelId.startsWith("local_")

    /** Folder name for [novelId]: the id itself when it is a safe single segment, else a stable hash. */
    internal fun segment(novelId: String): String =
        if (novelId.length <= MAX_BYTES && SAFE.matches(novelId)) novelId
        else "h_" + MessageDigest.getInstance("SHA-256").digest(novelId.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(32)

    /** `<root>/<segment>`; throws if it would resolve outside the root. */
    fun dirFor(filesDir: File, novelId: String): File {
        val root = (if (internalOnly(novelId)) internalRoot(filesDir) else root(filesDir)).canonicalFile
        val dir = File(root, segment(novelId)).canonicalFile
        require(dir.parentFile == root) { "Comic directory escapes the manga folder" }
        return dir
    }

    /** Total bytes of every file under [dir]; 0 when it does not exist. Blocking: call off the main thread. */
    fun sizeOf(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}

/** Where comic pages are kept, plus the shrink setting, in `manga_storage` prefs. */
class ComicStoragePrefs(context: Context) {
    private val ctx = context.applicationContext
    private val prefs = ctx.getSharedPreferences("manga_storage", Context.MODE_PRIVATE)

    /** App-specific files dir of the chosen removable volume, or null for internal. */
    var externalBase: String?
        get() = prefs.getString(KEY_BASE, null)
        set(v) { prefs.edit().apply { if (v == null) remove(KEY_BASE) else putString(KEY_BASE, v) }.commit() }

    /** Max page width for new downloads; 0 = off. */
    var shrinkWidth: Int
        get() = prefs.getInt(KEY_SHRINK, 0).let { if (it in PageShrink.CHOICES) it else 0 }
        set(v) { prefs.edit().putInt(KEY_SHRINK, v).apply(); PageShrink.maxWidth = v }

    /** A move that started but has not finished: source root, destination root and the destination's volume base (null = internal). */
    class PendingMove(val fromRoot: String, val toRoot: String, val toBase: String?)

    var pendingMove: PendingMove?
        get() = prefs.getString(KEY_FROM, null)?.let { f ->
            prefs.getString(KEY_TO, null)?.let { PendingMove(f, it, prefs.getString(KEY_TO_BASE, null)) }
        }
        set(v) { prefs.edit().apply {
            if (v == null) { remove(KEY_FROM); remove(KEY_TO); remove(KEY_TO_BASE) }
            else { putString(KEY_FROM, v.fromRoot); putString(KEY_TO, v.toRoot); if (v.toBase == null) remove(KEY_TO_BASE) else putString(KEY_TO_BASE, v.toBase) }
        }.commit() }

    /** Last move failure, shown in Settings until the next attempt. */
    var lastError: String?
        get() = prefs.getString(KEY_ERROR, null)
        set(v) = prefs.edit().apply { if (v == null) remove(KEY_ERROR) else putString(KEY_ERROR, v) }.apply()

    /** Applies the saved choices to [MangaPaths] and [PageShrink]. Call at startup. */
    fun apply(filesDir: File) {
        PageShrink.maxWidth = shrinkWidth
        MangaPaths.configureRoot(rootFor(externalBase))
    }

    /** Mounted removable volumes (not the primary one) with their app-specific dir. */
    fun removableVolumes(): List<File> =
        ctx.getExternalFilesDirs(null).orEmpty().drop(1).filterNotNull().filter {
            Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED && Environment.isExternalStorageRemovable(it)
        }

    companion object {
        private const val KEY_BASE = "external_base"
        private const val KEY_SHRINK = "shrink_width"
        private const val KEY_FROM = "move_from"
        private const val KEY_TO = "move_to"
        private const val KEY_TO_BASE = "move_to_base"
        private const val KEY_ERROR = "move_error"

        /** The manga root for a volume [base] (null = internal, represented by a null root). */
        fun rootFor(base: String?): File? = base?.let { File(it, "manga") }
    }
}
