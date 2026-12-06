package com.junkfood.seal.util

/** Built-in thumbnail-only command; full gallery extraction remains a separate feature. */
internal object ImageCommandPreset {
    const val NAME = "Images Downloader"
    const val COMMAND = "--ignore-no-formats-error --no-simulate --skip-download --yes-playlist --write-thumbnail --convert-thumbnails jpg"

    private fun normalize(value: String): String = value.trim().replace(Regex("\\s+"), " ")

    fun matches(value: String): Boolean = normalize(value) == COMMAND

    fun availableName(existingNames: Collection<String>): String {
        if (existingNames.none { it.equals(NAME, ignoreCase = true) }) return NAME
        val base = "$NAME (built-in)"
        var candidate = base
        var number = 2
        while (existingNames.any { it.equals(candidate, ignoreCase = true) }) {
            candidate = "$base ${number++}"
        }
        return candidate
    }
}
