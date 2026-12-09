package com.abhinavxt.novelforge.data.source

/** A source whose novel ids carry enough to rebuild the novel's URL. Used by [SourceManager.constructNovelUrl]. */
interface NovelIdCodec {
    fun novelUrlFromId(novelId: String): String
}
