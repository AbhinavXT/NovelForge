package com.abhinavxt.novelforge.ui.screens

/** Validation for user-picked custom covers. */
internal object CoverImage {
    const val MAX_BYTES = 15L * 1024 * 1024

    /** File extension for a supported image MIME type, or null when the type is not accepted. */
    fun extensionFor(mime: String?): String? = when (mime?.lowercase()?.substringBefore(';')?.trim()) {
        "image/jpeg", "image/jpg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        else -> null
    }

    /** True when a known size exceeds the cap. An unknown size (negative) passes. */
    fun tooLarge(size: Long): Boolean = size > MAX_BYTES
}
