package com.junkfood.seal.util

import java.net.URI

/** Only allow actual Instagram post URLs; discard tracking parameters for extraction. */
object GalleryPostUrl {
    fun instagramPost(url: String): String? = runCatching {
        val uri = URI(url)
        val host = uri.host?.lowercase()
        if (uri.scheme != "https" || host !in setOf("instagram.com", "www.instagram.com", "m.instagram.com")) return null
        val parts = uri.path.trim('/').split('/')
        if (parts.size != 2 || parts[0] !in setOf("p", "reel", "reels", "tv") ||
            !parts[1].matches(Regex("[A-Za-z0-9_-]{1,64}"))) return null
        "https://www.instagram.com/${if (parts[0] == "reels") "reel" else parts[0]}/${parts[1]}/"
    }.getOrNull()

}
