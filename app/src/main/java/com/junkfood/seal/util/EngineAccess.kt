package com.junkfood.seal.util

import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Called from IO workers, never from Compose. */
internal object EngineAccess {
    private val ready = CountDownLatch(1)
    private val gate = ReentrantReadWriteLock(true)
    private val mutableVersion = MutableStateFlow("")
    val version = mutableVersion.asStateFlow()
    @Volatile private var initializationError: Throwable? = null

    fun initialize(block: () -> Unit) {
        try {
            gate.write {
                block()
                refreshVersionLocked()
            }
        } catch (error: Throwable) {
            initializationError = error
            throw error
        } finally {
            ready.countDown()
        }
    }

    private fun awaitReady() {
        check(ready.await(90, TimeUnit.SECONDS)) { "Download engine initialization timed out" }
        initializationError?.let { throw IllegalStateException("Download engine initialization failed", it) }
    }

    fun <T> run(block: () -> T): T {
        awaitReady()
        return gate.read { block() }
    }

    fun <T> update(block: () -> T): T {
        awaitReady()
        val lock = gate.writeLock()
        check(lock.tryLock()) { "Wait for active downloads to finish before updating yt-dlp" }
        try {
            return block().also { refreshVersionLocked() }
        } finally {
            lock.unlock()
        }
    }

    // Ask the executable, not the library's cached version preference.
    private fun refreshVersionLocked() {
        val version = runCatching {
            val request = YoutubeDLRequest(emptyList<String>()).apply { addOption("--version") }
            YoutubeDL.getInstance().execute(request, null, null).out.trim()
                .lineSequence().firstOrNull { it.matches(Regex("[0-9]{4}\\.[0-9]{2}\\.[0-9]{2}(\\.[0-9]+)?")) }
                .orEmpty()
        }.onFailure { Log.w("EngineAccess", "Cannot read executable version", it) }.getOrDefault("")
        mutableVersion.value = version
        PreferenceUtil.encodeString(YT_DLP_VERSION, version)
    }
}
