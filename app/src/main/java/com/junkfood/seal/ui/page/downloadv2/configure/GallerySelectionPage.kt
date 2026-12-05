package com.junkfood.seal.ui.page.downloadv2.configure

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.junkfood.seal.R
import com.junkfood.seal.download.DownloaderV2
import com.junkfood.seal.download.Task
import com.junkfood.seal.ui.common.AsyncImageImpl
import com.junkfood.seal.util.CarouselSelection
import com.junkfood.seal.util.GalleryEngine
import com.junkfood.seal.util.MediaFileType
import org.koin.compose.koinInject

@Composable
fun GallerySelectionPage(
    state: DownloadDialogViewModel.SelectionState.GallerySelection,
    onDismissRequest: () -> Unit,
    downloader: DownloaderV2 = koinInject(),
) {
    val hint = CarouselSelection.requestedInstagramSlide(state.sourceUrl)
    val available = remember(state.items) { state.items.map { it.index }.toSet() }
    var selected by remember(state) { mutableStateOf(if (hint != null && hint in available) setOf(hint) else emptySet()) }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(R.string.gallery_select_items)) },
        text = {
            Column {
                Text(stringResource(R.string.gallery_select_hint))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = selected == available, onCheckedChange = { selected = if (it) available else emptySet() })
                    Text(stringResource(R.string.select_all), Modifier.weight(1f))
                    Text("${selected.size}/${available.size}")
                }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.items, key = { it.index }) { item ->
                        val image = MediaFileType.fromPath("item.${item.extension}") == MediaFileType.Images
                        val toggle = { selected = if (item.index in selected) selected - item.index else selected + item.index }
                        Row(Modifier.fillMaxWidth().clickable { toggle() }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = item.index in selected, onCheckedChange = { toggle() })
                            Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                                Icon(if (image) Icons.Outlined.Image else Icons.Outlined.VideoFile, contentDescription = null)
                                item.preview?.let { AsyncImageImpl(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text("#${item.index} · ${stringResource(if (image) R.string.gallery_photo else R.string.gallery_video)}")
                                Text(item.extension.uppercase(), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = selected.isNotEmpty(), onClick = {
                val source = GalleryEngine.instagramPost(state.sourceUrl) ?: return@TextButton
                for (item in state.items.filter { it.index in selected }) {
                    val task = Task(source, Task.TypeInfo.Gallery(item.index, item.extension),
                        state.preferences.copy(extractAudio = false))
                    // Do not persist signed CDN URLs or cookies in queue state.
                    downloader.enqueue(task, Task.State(Task.DownloadState.Idle, null,
                        Task.ViewState(url = source, title = "Instagram #${item.index}.${item.extension}", extractorKey = "Instagram")))
                }
                onDismissRequest()
            }) { Text(stringResource(R.string.gallery_download_selected, selected.size)) }
        },
        dismissButton = { TextButton(onClick = onDismissRequest) { Text(stringResource(android.R.string.cancel)) } },
    )
}
