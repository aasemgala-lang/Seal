package com.junkfood.seal.util

/** Classifies by the final file extension, never by a title or URL. */
enum class MediaFileType {
    All, Images, Video, Audio, Mp3, Other;

    fun matches(type: MediaFileType): Boolean =
        this == All || this == type || (this == Audio && type == Mp3)

    companion object {
        fun fromPath(path: String?): MediaFileType {
            val extension = path.orEmpty().substringAfterLast('/', "").let {
                if (it.isEmpty()) path.orEmpty() else it
            }.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
            return when (extension) {
                "jpg", "jpeg", "png", "webp", "gif", "avif", "bmp", "heic", "heif", "tiff", "tif", "svg" -> Images
                "mp4", "mkv", "webm", "mov", "avi", "flv", "m4v", "3gp", "ts", "mpeg", "mpg", "wmv", "ogv" -> Video
                "mp3" -> Mp3
                "m4a", "aac", "opus", "ogg", "oga", "flac", "wav", "wma", "alac", "aiff", "mka", "m4b", "amr" -> Audio
                else -> Other
            }
        }
    }
}
