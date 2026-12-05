package com.junkfood.seal.download

import android.app.PendingIntent
import android.content.Context
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.junkfood.seal.App
import com.junkfood.seal.R
import com.junkfood.seal.download.Task.DownloadState
import com.junkfood.seal.download.Task.DownloadState.Canceled
import com.junkfood.seal.download.Task.DownloadState.Completed
import com.junkfood.seal.download.Task.DownloadState.Error
import com.junkfood.seal.download.Task.DownloadState.FetchingInfo
import com.junkfood.seal.download.Task.DownloadState.Idle
import com.junkfood.seal.download.Task.DownloadState.ReadyWithInfo
import com.junkfood.seal.download.Task.DownloadState.Running
import com.junkfood.seal.download.Task.RestartableAction.Download
import com.junkfood.seal.download.Task.RestartableAction.FetchInfo
import com.junkfood.seal.download.Task.TypeInfo
import com.junkfood.seal.util.DownloadUtil
import com.junkfood.seal.util.GalleryEngine
import com.junkfood.seal.util.FileUtil
import com.junkfood.seal.util.NotificationUtil
import com.junkfood.seal.util.PreferenceUtil
import com.junkfood.seal.util.VideoInfo
import com.junkfood.seal.util.ToastUtil
import com.yausername.youtubedl_android.YoutubeDL
import kotlin.collections.component1
import kotlin.collections.component2
import kotlin.collections.set
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent

private const val TAG = "DownloaderV2"

private const val MAX_CONCURRENCY = 3

interface DownloaderV2 {
    fun getTaskStateMap(): SnapshotStateMap<Task, Task.State>

    fun cancel(task: Task): Boolean

    fun cancel(taskId: String): Boolean {
        return getTaskStateMap().keys.find { it.id == taskId }?.let { cancel(it) } ?: false
    }

    fun restart(task: Task)

    /** Enqueue a [Task] with an empty [Task.State] */
    fun enqueue(task: Task)

    fun enqueue(task: Task, state: Task.State)

    fun enqueue(taskWithState: TaskFactory.TaskWithState) {
        val (task, state) = taskWithState
        enqueue(task, state)
    }

    fun remove(task: Task): Boolean
}

internal object FakeDownloaderV2 : DownloaderV2 {
    override fun getTaskStateMap(): SnapshotStateMap<Task, Task.State> {
        return mutableStateMapOf()
    }

    override fun cancel(task: Task): Boolean {
        return false
    }

    override fun restart(task: Task) {}

    override fun enqueue(task: Task) {}

    override fun enqueue(task: Task, state: Task.State) {}

    override fun remove(task: Task): Boolean {
        return true
    }
}

/**
 * TODO:
 *     - Notification
 *     - Custom commands
 *     - States for ViewModels
 */
@OptIn(FlowPreview::class)
class DownloaderV2Impl(private val appContext: Context) : DownloaderV2, KoinComponent {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO +
        CoroutineExceptionHandler { _, error -> Log.e(TAG, "Unexpected download failure", error) })
    private val taskStateMap = mutableStateMapOf<Task, Task.State>()
    private val snapshotFlow = snapshotFlow { taskStateMap.toMap() }

    init {
        // Restore before accepting new tasks or observing the queue.
        enqueueFromBackup()
        scope.launch(Dispatchers.Default) {
            snapshotFlow
                .onEach { doYourWork() }
                .map { it.countRunning() }
                .distinctUntilChanged()
                .collect { if (it > 0) App.startService() else App.stopService() }
        }
    }

    @Synchronized
    private fun persistQueue() {
        // Do not persist private-mode tasks. Keep completed tasks for the home screen.
        PreferenceUtil.encodeTaskListBackup(taskStateMap.toMap().filterKeys { !it.preferences.privateMode })
    }

    private fun enqueueFromBackup() {
        val taskList =
            PreferenceUtil.decodeTaskListBackup()
                .filterKeys { !it.preferences.privateMode }
                .mapValues { (_, state) ->
                    val preState = state.downloadState
                    val downloadState =
                        when (preState) {
                            is FetchingInfo,
                            Idle -> {
                                Canceled(action = FetchInfo)
                            }
                            is Running -> {
                                Canceled(action = Download, progress = preState.progress)
                            }

                            ReadyWithInfo -> {
                                Canceled(action = Download, progress = null)
                            }
                            else -> {
                                preState
                            }
                        }
                    state.copy(downloadState = downloadState)
                }
        taskStateMap.putAll(taskList)
    }

    private fun Map<Task, Task.State>.countRunning(): Int = count { (_, state) ->
        state.downloadState is Running || state.downloadState is FetchingInfo
    }

    override fun getTaskStateMap(): SnapshotStateMap<Task, Task.State> {
        return taskStateMap
    }

    override fun enqueue(task: Task) {
        enqueue(task, Task.State(Idle, null, Task.ViewState(url = task.url, title = task.url)))
    }

    @Synchronized
    override fun enqueue(task: Task, state: Task.State) {
        val existing = taskStateMap[task]?.downloadState
        if (existing == Idle || existing == ReadyWithInfo || existing is DownloadState.Cancelable) return
        taskStateMap[task] = state
        persistQueue()
    }

    /**
     * Noted the caller is responsible for stopping the [task] before removing it
     *
     * @return true if the task was removed
     */
    override fun remove(task: Task): Boolean {
        if (taskStateMap.contains(task)) {
            taskStateMap.remove(task)
            persistQueue()
            return true
        }
        return false
    }

    override fun cancel(task: Task): Boolean = task.cancelImpl()

    override fun restart(task: Task) {
        task.restartImpl()
    }

    private var Task.state: Task.State
        get() = taskStateMap[this]!!
        set(value) {
            taskStateMap[this] = value
        }

    private var Task.downloadState: DownloadState
        get() = state.downloadState
        set(value) {
            val prevState = state
            taskStateMap[this] = prevState.copy(downloadState = value)
            if (prevState.downloadState::class != value::class) persistQueue()
        }

    private var Task.info: VideoInfo?
        get() = state.videoInfo
        set(value) {
            val prevState = state
            taskStateMap[this] = prevState.copy(videoInfo = value)
        }

    private var Task.viewState: Task.ViewState
        get() = state.viewState
        set(value) {
            val prevState = state
            taskStateMap[this] = prevState.copy(viewState = value)
        }

    private fun Task.watchJob(job: Job, action: Task.RestartableAction) {
        val task = this
        job.invokeOnCompletion { cause ->
            val current = taskStateMap[task]?.downloadState as? DownloadState.Cancelable
            if (current?.job != job || cause == null) return@invokeOnCompletion
            if (cause is CancellationException) {
                downloadState = Canceled(action)
                NotificationUtil.cancelNotification(notificationId)
            } else {
                downloadState = Error(cause, action)
                NotificationUtil.notifyError(viewState.title, R.string.download_error_msg,
                    notificationId, cause.stackTraceToString())
            }
        }
    }

    private val Task.notificationId: Int
        get() = id.hashCode()

    /** Processes pending tasks, prioritizing downloads. */
    private fun doYourWork() {
        if (taskStateMap.countRunning() >= MAX_CONCURRENCY) return

        taskStateMap.entries
            .sortedBy { (_, state) -> state.downloadState }
            .firstOrNull { (_, state) ->
                state.downloadState == ReadyWithInfo || state.downloadState == Idle
            }
            ?.let { (task, state) ->
                when (state.downloadState) {
                    Idle -> task.prepare()
                    ReadyWithInfo -> task.download()
                    else -> {
                        throw IllegalStateException()
                    }
                }
            }
    }

    private fun Task.prepare() {
        check(downloadState == Idle)
        when (type) {
            is TypeInfo.CustomCommand -> execute()
            is TypeInfo.Gallery -> downloadGallery()
            else -> fetchInfo()
        }
    }

    private fun Task.fetchInfo() {
        check(downloadState == Idle)
        val task = this
        val taskInfo = task.type
        val playlistIndex = if (taskInfo is TypeInfo.Playlist) taskInfo.index else null
        scope
            .launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                DownloadUtil.fetchVideoInfoFromUrl(
                        url = url,
                        playlistIndex = playlistIndex,
                        preferences = preferences,
                        taskKey = id,
                    )
                    .onSuccess {
                        if (taskStateMap[task]?.downloadState !is FetchingInfo) return@onSuccess
                        info = it
                        viewState = Task.ViewState.fromVideoInfo(it)
                        downloadState = ReadyWithInfo
                    }
                    .onFailure { throwable ->
                        if (throwable is YoutubeDL.CanceledException) {
                            if (taskStateMap[task]?.downloadState is DownloadState.Cancelable) {
                                downloadState = Canceled(action = (taskStateMap[task]?.downloadState as? DownloadState.Cancelable)?.action ?: Download)
                                NotificationUtil.cancelNotification(notificationId)
                            }
                            return@onFailure
                        }
                        if (taskStateMap[task]?.downloadState !is FetchingInfo) return@onFailure
                        task.downloadState = Error(throwable = throwable, action = FetchInfo)
                        NotificationUtil.notifyError(
                            title = viewState.title,
                            textId = R.string.download_error_msg,
                            notificationId = notificationId,
                            report = throwable.stackTraceToString(),
                        )
                    }
            }
            .also { job ->
                downloadState = FetchingInfo(job = job, taskId = id)
                watchJob(job, FetchInfo)
                job.start()
            }
    }

    private fun Task.download() {
        val task = this
        check(downloadState == ReadyWithInfo && info != null)
        scope
            .launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                DownloadUtil.downloadVideo(
                        videoInfo = info,
                        playlistUrl = if (type is TypeInfo.Playlist) url else "",
                        playlistItem = (type as? TypeInfo.Playlist)?.index ?: 0,
                        taskId = id,
                        downloadPreferences = preferences,
                        progressCallback = { progressPercentage, _, text ->
                            val progress = if (progressPercentage.isFinite()) progressPercentage / 100f else -1f
                            when (val preState = taskStateMap[task]?.downloadState) {
                                is Running -> {
                                    downloadState =
                                        preState.copy(progress = progress, progressText = text)
                                    NotificationUtil.notifyProgress(
                                        notificationId = notificationId,
                                        progress = progressPercentage.toInt(),
                                        text = text,
                                        title = viewState.title,
                                        taskId = id,
                                    )
                                }
                                else -> {}
                            }
                        },
                    )
                    .onSuccess { pathList ->
                        if (taskStateMap[task]?.downloadState !is Running) return@onSuccess
                        downloadState = Completed(pathList.firstOrNull())

                        val text =
                            appContext.getString(
                                if (pathList.isEmpty()) R.string.status_completed
                                else R.string.download_finish_notification
                            )
                        FileUtil.createIntentForOpeningFile(pathList.firstOrNull()).run {
                            NotificationUtil.finishNotification(
                                notificationId,
                                title = viewState.title,
                                text = text,
                                intent =
                                    if (this != null)
                                        PendingIntent.getActivity(
                                            appContext,
                                            notificationId,
                                            this,
                                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                                        )
                                    else null,
                            )
                        }
                    }
                    .onFailure { throwable ->
                        if (throwable is YoutubeDL.CanceledException) {
                            if (taskStateMap[task]?.downloadState is DownloadState.Cancelable) {
                                downloadState = Canceled(action = (taskStateMap[task]?.downloadState as? DownloadState.Cancelable)?.action ?: Download)
                                NotificationUtil.cancelNotification(notificationId)
                            }
                            return@onFailure
                        }
                        if (taskStateMap[task]?.downloadState !is Running) return@onFailure
                        downloadState = Error(throwable = throwable, action = Download)
                        NotificationUtil.notifyError(
                            title = viewState.title,
                            textId = R.string.fetch_info_error_msg,
                            notificationId = notificationId,
                            report = throwable.stackTraceToString(),
                        )
                    }
            }
            .also { job ->
                downloadState = Running(job = job, taskId = id)
                watchJob(job, Download)
                job.start()
            }
    }

    private fun Task.cancelImpl(): Boolean {
        when (val preState = downloadState) {
            is DownloadState.Cancelable -> {
                val res = if (type is TypeInfo.Gallery) true else YoutubeDL.destroyProcessById(preState.taskId)
                if (res) {
                    preState.job.cancel()
                    val progress = if (preState is Running) preState.progress else null
                    NotificationUtil.cancelNotification(notificationId)
                    downloadState =
                        DownloadState.Canceled(action = preState.action, progress = progress)
                }
                return res
            }
            Idle -> {
                downloadState = DownloadState.Canceled(action = FetchInfo)
            }
            ReadyWithInfo -> {
                downloadState = DownloadState.Canceled(action = Download)
            }

            else -> {
                return false
            }
        }
        return true
    }

    private fun Task.restartImpl() {
        when (val preState = downloadState) {
            is DownloadState.Restartable -> {
                downloadState =
                    when (preState.action) {
                        Download -> if (type is TypeInfo.CustomCommand || type is TypeInfo.Gallery || info == null) Idle else ReadyWithInfo
                        FetchInfo -> Idle
                    }
            }
            else -> {
                throw IllegalStateException()
            }
        }
    }

    /** One queue entry per selected gallery item, with its real saved path. */
    private fun Task.downloadGallery() {
        val task = this
        val gallery = type as TypeInfo.Gallery
        check(downloadState == Idle)
        scope.launch(start = CoroutineStart.LAZY) {
            try {
                NotificationUtil.notifyProgress(viewState.title, notificationId, -1, id)
                val path = GalleryEngine.download(url, gallery.index, gallery.extension, preferences)
                if (taskStateMap[task]?.downloadState !is Running) return@launch
                val file = java.io.File(path)
                viewState = viewState.copy(title = file.name, fileSizeApprox = file.length().toDouble())
                downloadState = Completed(path.takeUnless { preferences.privateMode })
                val intent = FileUtil.createIntentForOpeningFile(path)?.let {
                    PendingIntent.getActivity(appContext, notificationId, it,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                }
                NotificationUtil.finishNotification(notificationId, viewState.title,
                    appContext.getString(R.string.download_finish_notification), intent)
                ToastUtil.makeToastSuspend(appContext.getString(R.string.status_completed))
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                if (taskStateMap[task]?.downloadState is Running) {
                    val error = IllegalStateException("Gallery request timed out")
                    downloadState = Error(error, Download)
                    NotificationUtil.notifyError(viewState.title, R.string.download_error_msg, notificationId, error.message.orEmpty())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (taskStateMap[task]?.downloadState !is Running) return@launch
                downloadState = Error(e, Download)
                NotificationUtil.notifyError(viewState.title, R.string.download_error_msg, notificationId, e.stackTraceToString())
            }
        }.also { job ->
            downloadState = Running(job = job, taskId = id)
            watchJob(job, Download)
            job.start()
        }
    }

    /**
     * Execute a custom command task
     *
     * @see Task.TypeInfo.CustomCommand
     */
    private fun Task.execute() {
        val task = this
        check(downloadState == Idle)
        check(type is TypeInfo.CustomCommand)
        val template = type.template
        scope
            .launch(start = CoroutineStart.LAZY) {
                DownloadUtil.executeCustomCommandTask(url, id, template, preferences) {
                        progressPercentage,
                        _,
                        text ->
                        val progress = if (progressPercentage.isFinite()) progressPercentage / 100f else -1f
                        when (val preState = taskStateMap[task]?.downloadState) {
                            is Running -> {
                                downloadState =
                                    preState.copy(progress = progress, progressText = text)
                                NotificationUtil.makeNotificationForCustomCommand(
                                    notificationId = notificationId,
                                    taskId = id,
                                    progress = progressPercentage.toInt(),
                                    templateName = template.name,
                                    taskUrl = url,
                                    text = text,
                                )
                            }
                            else -> {}
                        }
                    }
                    .onFailure { throwable ->
                        if (throwable is YoutubeDL.CanceledException) {
                            if (taskStateMap[task]?.downloadState is DownloadState.Cancelable) {
                                downloadState = Canceled(action = (taskStateMap[task]?.downloadState as? DownloadState.Cancelable)?.action ?: Download)
                                NotificationUtil.cancelNotification(notificationId)
                            }
                            return@onFailure
                        }
                        if (taskStateMap[task]?.downloadState !is Running) return@onFailure
                        downloadState = Error(throwable = throwable, action = Download)
                        NotificationUtil.notifyError(
                            title = viewState.title,
                            textId = R.string.fetch_info_error_msg,
                            notificationId = notificationId,
                            report = throwable.stackTraceToString(),
                        )
                    }
                    .onSuccess { result ->
                        if (taskStateMap[task]?.downloadState !is Running) return@onSuccess
                        val path = result.paths.firstOrNull()
                        if (path != null) viewState = viewState.copy(title = java.io.File(path).nameWithoutExtension)
                        downloadState = Completed(if (preferences.privateMode) null else path)
                        val text = appContext.getString(
                            if (path == null) R.string.status_completed else R.string.download_finish_notification
                        )
                        val openIntent = FileUtil.createIntentForOpeningFile(path)?.let {
                            PendingIntent.getActivity(appContext, notificationId, it,
                                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                        }
                        NotificationUtil.finishNotification(notificationId, template.name, text, openIntent)
                        ToastUtil.makeToastSuspend(appContext.getString(R.string.status_completed))
                    }
            }
            .also { job ->
                downloadState = Running(job = job, taskId = id)
                watchJob(job, Download)
                job.start()
            }
    }
}
