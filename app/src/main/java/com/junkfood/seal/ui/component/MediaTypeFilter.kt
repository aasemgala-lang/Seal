package com.junkfood.seal.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.junkfood.seal.R
import com.junkfood.seal.util.MediaFileType

@Composable
fun MediaFileType.label(): String = when (this) {
    MediaFileType.All -> stringResource(R.string.all)
    MediaFileType.Images -> stringResource(R.string.media_filter_images)
    MediaFileType.Video -> stringResource(R.string.video)
    MediaFileType.Audio -> stringResource(R.string.audio)
    MediaFileType.Mp3 -> "MP3"
    MediaFileType.Other -> stringResource(R.string.media_filter_other)
}
