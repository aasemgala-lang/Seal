package com.junkfood.seal.util

import android.os.Environment
import com.junkfood.seal.App
import com.junkfood.seal.database.objects.DownloadedVideoInfo
import java.io.File
import java.net.URI
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*

/** Separate, packaged gallery-dl process. No shell, runtime pip, or external download service. */
object GalleryEngine {
    data class Item(val index: Int, val extension: String, val preview: String?)
    private val context get() = App.context
    private val mutex = Mutex() // Avoid simultaneous gallery requests to the same service.
    private const val bundleName = "seal-gallery-1.32.22.zip"

    fun instagramPost(url: String): String? = GalleryPostUrl.instagramPost(url)

    private fun bundle(): File {
        val target = File(context.noBackupFilesDir, bundleName.removeSuffix(".zip"))
        if (File(target, ".ready").isFile) return target
        target.deleteRecursively()
        check(target.mkdirs()) { "Cannot prepare gallery engine" }
        try {
            ZipInputStream(context.assets.open(bundleName)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val file = File(target, entry.name).canonicalFile
                    check(file.path.startsWith(target.canonicalPath + File.separator)) { "Invalid gallery bundle" }
                    if (entry.isDirectory) file.mkdirs() else {
                        file.parentFile?.mkdirs()
                        file.outputStream().use { zip.copyTo(it) }
                    }
                    zip.closeEntry()
                }
            }
            check(File(target, "gallery_dl/__main__.py").isFile) { "Gallery engine missing" }
            File(target, ".ready").writeText("1.32.22")
            return target
        } catch (e: Exception) {
            target.deleteRecursively()
            throw e
        }
    }

    private suspend fun run(args: List<String>, work: File, preferences: DownloadUtil.DownloadPreferences, timeout: Long): String =
        withTimeout(timeout) {
            runInterruptible(Dispatchers.IO) {
                // Reuse the Python runtime already initialized by youtubedl-android 0.17.3.
                EngineAccess.run {
                    val python = File(context.applicationInfo.nativeLibraryDir, "libpython.so")
                    val home = File(context.noBackupFilesDir, "youtubedl-android/packages/python/usr")
                    check(python.isFile && home.isDirectory) { "Gallery Python runtime unavailable" }
                    val modules = bundle()
                    val out = File(work, "stdout.txt")
                    val err = File(work, "stderr.txt")
                    val command = mutableListOf(python.absolutePath, "-m", "gallery_dl", "--config-ignore", "--no-input",
                        "--cache-file", File(work, "cache.sqlite3").absolutePath, "--retries", "1", "--http-timeout", "30")
                    // Only use cookies explicitly enabled by the user, scoped to Instagram.
                    if (preferences.cookies) {
                        val cookies = DownloadUtil.getCookiesContentFromDatabase().getOrNull().orEmpty()
                            .lineSequence().filter { line ->
                                val domain = line.removePrefix("#HttpOnly_").substringBefore('\t').trimStart('.').lowercase()
                                domain == "instagram.com" || domain.endsWith(".instagram.com")
                            }.toList()
                        if (cookies.isNotEmpty()) {
                            val jar = File(work, "cookies.txt")
                            jar.writeText("# Netscape HTTP Cookie File\n" + cookies.joinToString("\n", postfix = "\n"))
                            command += listOf("--cookies", jar.absolutePath)
                        }
                    }
                    if (preferences.proxy) command += listOf("--proxy", preferences.proxyUrl)
                    if (preferences.forceIpv4) command += "--force-ipv4"
                    if (preferences.userAgentString.isNotBlank()) command += listOf("--user-agent", preferences.userAgentString)
                    command += args
                    val pb = ProcessBuilder(command).directory(work).redirectOutput(out).redirectError(err)
                    pb.environment().apply {
                        put("PYTHONHOME", home.absolutePath)
                        put("PYTHONPATH", modules.absolutePath)
                        put("PYTHONDONTWRITEBYTECODE", "1")
                        put("PYTHONNOUSERSITE", "1")
                        put("PYTHONUTF8", "1")
                        put("LD_LIBRARY_PATH", File(home, "lib").absolutePath + ":" + context.applicationInfo.nativeLibraryDir)
                        put("HOME", work.absolutePath)
                        put("TMPDIR", work.absolutePath)
                        remove("HTTP_PROXY"); remove("HTTPS_PROXY"); remove("ALL_PROXY")
                        remove("http_proxy"); remove("https_proxy"); remove("all_proxy")
                    }
                    val process = pb.start()
                    try {
                        process.outputStream.close()
                        val code = process.waitFor()
                        if (code != 0) {
                            // Do not leak signed media URLs, cookies or proxy credentials into reports.
                            val diagnostic = err.bufferedReader().use { it.readText().take(64 * 1024) }.lowercase()
                            val reason = when {
                                "no module named" in diagnostic || "cannot link executable" in diagnostic || "failed to get the python codec" in diagnostic -> "Gallery Python runtime or dependencies unavailable"
                                "429" in diagnostic || "rate limit" in diagnostic -> "Instagram request limit reached; try later"
                                "login" in diagnostic || "401" in diagnostic || "403" in diagnostic -> "Instagram requires access to this post"
                                else -> "Gallery extraction/download failed; check the post and connection"
                            }
                            error("$reason (exit $code)")
                        }
                        check(out.length() <= 16 * 1024 * 1024) { "Gallery response too large" }
                        out.readText()
                    } finally {
                        process.destroy()
                    }
                }
            }
        }

    private suspend fun <T> inWork(block: suspend (File) -> T): T = mutex.withLock {
        withContext(Dispatchers.IO) {
            val work = File.createTempFile("seal-gallery-", ".tmp", context.cacheDir)
            check(work.delete() && work.mkdir()) { "Cannot create gallery work directory" }
            try { block(work) } finally { work.deleteRecursively() }
        }
    }

    suspend fun list(url: String, preferences: DownloadUtil.DownloadPreferences): List<Item> = inWork { work ->
        val post = requireNotNull(instagramPost(url)) { "Unsupported gallery URL" }
        val raw = run(listOf("--dump-json", post), work, preferences, 120_000)
        val entries = Json.parseToJsonElement(raw) as? JsonArray ?: error("Invalid gallery response")
        var index = 0
        val items = entries.mapNotNull { element ->
            val row = element as? JsonArray ?: return@mapNotNull null
            if ((row.getOrNull(0) as? JsonPrimitive)?.intOrNull != 3) return@mapNotNull null
            index++ // Count URL messages exactly as gallery-dl --range does.
            val mediaUrl = (row.getOrNull(1) as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val data = row.getOrNull(2) as? JsonObject ?: return@mapNotNull null
            val ext = (data["extension"] as? JsonPrimitive)?.contentOrNull?.lowercase().orEmpty()
            val type = MediaFileType.fromPath("item.$ext")
            if (type !in setOf(MediaFileType.Images, MediaFileType.Video)) return@mapNotNull null
            val preview = mediaUrl.takeIf { type == MediaFileType.Images && !preferences.privateMode && !preferences.privateDirectory &&
                runCatching { val u = URI(it); u.scheme == "https" && u.host != null }.getOrDefault(false) }
            Item(index, ext, preview)
        }
        check(items.isNotEmpty()) { "No downloadable images or videos returned by gallery-dl" }
        items
    }

    suspend fun download(url: String, index: Int, extension: String, preferences: DownloadUtil.DownloadPreferences): String = inWork { work ->
        val post = requireNotNull(instagramPost(url)) { "Unsupported gallery URL" }
        require(index > 0)
        val output = File(work, "media").apply { mkdirs() }
        run(listOf("--range", index.toString(), "-D", output.absolutePath,
            "-f", "${URI(post).path.trim('/').substringAfter('/')}_${index}.{extension}", post), work, preferences, 900_000)
        val expectedType = MediaFileType.fromPath("item.$extension")
        val files = output.walkTopDown().filter { it.isFile && it.length() > 0 &&
            MediaFileType.fromPath(it.name) == expectedType }.toList()
        check(files.size == 1) { "Selected item did not produce exactly one media file; reopen the post and select again" }
        val privateMedia = preferences.privateDirectory || preferences.privateMode
        val directory = if (privateMedia) File(App.privateDownloadDir, "Gallery") else
            if (expectedType == MediaFileType.Images) File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Seal")
            else File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "Seal")
        val path = FileUtil.publishImage(files.single(), directory, privateMedia)
        if (!preferences.privateMode) {
            DatabaseUtil.insertInfoAwait(DownloadedVideoInfo(0, File(path).nameWithoutExtension, "", post, "", path, "Instagram"))
        }
        path
    }
}
