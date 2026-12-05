package com.junkfood.seal.ui.component

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.junkfood.seal.ui.common.AsyncImageImpl
import com.junkfood.seal.util.MediaFileType
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Keep only small decoded video frames and audio covers in memory.
private val frameCache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
}

private fun sampleSize(width: Int, height: Int): Int {
    var sample = 1
    while (maxOf(width, height) / sample > 720) sample *= 2
    return sample
}

private fun embeddedCover(retriever: MediaMetadataRetriever): Bitmap? {
    val bytes = retriever.embeddedPicture ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
        inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
    })
}

private fun localModel(path: String): Any? {
    val file = File(path)
    if (!file.isFile || !file.canRead()) return null
    val type = MediaFileType.fromPath(path)
    if (type == MediaFileType.Images) return file // Coil downsamples the image to the UI size.
    if (type !in setOf(MediaFileType.Video, MediaFileType.Audio, MediaFileType.Mp3)) return null
    val key = "$path:${file.lastModified()}:${file.length()}"
    frameCache.get(key)?.let { return it }
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(path)
        val bitmap = if (type == MediaFileType.Video) {
            if (Build.VERSION.SDK_INT >= 27) {
                retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 640)
            } else {
                retriever.getFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { frame ->
                    val ratio = minOf(1f, 640f / maxOf(frame.width, frame.height))
                    Bitmap.createScaledBitmap(frame, (frame.width * ratio).toInt().coerceAtLeast(1),
                        (frame.height * ratio).toInt().coerceAtLeast(1), true).also {
                        if (it !== frame) frame.recycle()
                    }
                }
            }
        } else embeddedCover(retriever)
        bitmap?.also { frameCache.put(key, it) }
    } finally {
        runCatching { retriever.release() }
    }
}

@Composable
fun LocalMediaPreview(
    modifier: Modifier = Modifier,
    filePath: String? = null,
    fallbackModel: Any? = null,
    type: MediaFileType = MediaFileType.Other,
) {
    val model by produceState<Any?>(initialValue = null, key1 = filePath) {
        value = null
        if (!filePath.isNullOrBlank()) {
            value = withContext(Dispatchers.IO) { runCatching { localModel(filePath) }.getOrNull() }
        }
    }
    val remote = fallbackModel.takeUnless { it is String && (it.isBlank() || it == "null") }
    val source = model ?: remote
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        Icon(
            imageVector = when (type) {
                MediaFileType.Images -> Icons.Outlined.Image
                MediaFileType.Video -> Icons.Outlined.VideoFile
                MediaFileType.Audio, MediaFileType.Mp3 -> Icons.Outlined.AudioFile
                else -> Icons.Outlined.InsertDriveFile
            },
            contentDescription = null,
            modifier = Modifier.size(32.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (source != null) {
            AsyncImageImpl(model = source, contentDescription = null, modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop)
        }
    }
}
