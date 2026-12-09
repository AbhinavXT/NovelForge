package com.abhinavxt.novelforge.data.epub.mobi

/** A MOBI/AZW3 file that cannot be imported. [userMessage] is safe to show to the user. */
class MobiParseException(val userMessage: String, cause: Throwable? = null) :
    Exception(userMessage, cause) {
    companion object {
        const val DAMAGED = "This MOBI file is damaged or uses a layout NovelForge can't read."
        const val TOO_LARGE = "File is too large to import."
        const val NOT_MOBI = "This file isn't a MOBI or AZW3 book."
        const val DRM = "This book is protected with DRM. NovelForge can only open DRM-free MOBI and AZW3 files."
        const val KFX = "This is a Kindle KFX file, which NovelForge can't read. Only MOBI and AZW3 files are supported."
        const val TOPAZ = "This is a Kindle Topaz file, which NovelForge can't read."

        fun damaged(cause: Throwable? = null) = MobiParseException(DAMAGED, cause)
        fun tooLarge() = MobiParseException(TOO_LARGE)
    }
}
