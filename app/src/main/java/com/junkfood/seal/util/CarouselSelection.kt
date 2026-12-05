package com.junkfood.seal.util

import java.net.URI

/** Indices are 1-based positions in the list returned by yt-dlp, not necessarily Instagram slide numbers. */
object CarouselSelection {
    fun validIndices(selected: Iterable<Int>, available: Set<Int>): List<Int> =
        selected.filter { it > 0 && it in available }.distinct().sorted()

    /** A shared link may contain a slide hint. Never assume yt-dlp exposes the same ordering. */
    fun requestedInstagramSlide(url: String): Int? = runCatching {
        val uri = URI(url)
        val host = uri.host.orEmpty().lowercase()
        if (host != "instagram.com" && !host.endsWith(".instagram.com")) return null
        uri.rawQuery.orEmpty().split('&')
            .firstOrNull { it.startsWith("img_index=") }
            ?.substringAfter('=')?.toIntOrNull()?.takeIf { it > 0 }
    }.getOrNull()

    fun thumbnailCommand(indices: List<Int>): String {
        require(indices.isNotEmpty() && indices.all { it > 0 })
        val items = indices.distinct().sorted().joinToString(",")
        return "--ignore-no-formats-error --no-simulate --skip-download --yes-playlist " +
            "--playlist-items $items --write-thumbnail --convert-thumbnails jpg " +
            "-o thumbnail:%(id)s_%(playlist_index)s.%(ext)s"
    }
}
