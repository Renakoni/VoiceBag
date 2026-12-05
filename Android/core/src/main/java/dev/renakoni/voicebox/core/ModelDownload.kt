package dev.renakoni.voicebox.core

import dev.renakoni.voicebox.bridge.GenerationContext
import dev.renakoni.voicebox.core.i18n.LocalizedArgumentException
import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.core.i18n.requireUi
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

import java.io.File
import java.io.IOException
import java.io.UncheckedIOException
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

private val downloadClient by lazy {
    OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
}
private val mirrorClient by lazy { downloadClient.newBuilder().callTimeout(4, TimeUnit.SECONDS).build() }

data class ModelDownload(val url: String, val bytes: Long, val sha256: String, val mirrors: List<String> = emptyList())

data class ModelDownloadFile(val source: ModelDownload, val target: File)

/** Local copies of catalogued release assets can be staged before an offline install. */
fun modelImportDirectory(context: android.content.Context): File? =
    context.getExternalFilesDir(null)?.let { File(it, "VoiceBoxImports") }

fun stageModelFile(source: ModelDownload, target: File, imports: File?, checkCancelled: () -> Unit, progress: (Int) -> Unit) {
    val name = URL(source.url).path.substringAfterLast('/')
    val local = imports?.let { File(it, name) }
    if (local != null && local.isFile && local.length() == source.bytes) {
        checkCancelled()
        prepareDownloadTarget(target, source.bytes)
        if (downloadSourceFailure {
            readDownloadSource { local.inputStream() }.use {
                copyDownload(it, target, source.bytes, source.sha256, checkCancelled, progress)
            }
        } == null) return
    }
    downloadModelFile(source, target, checkCancelled, progress = progress)
}

private fun prepareDownloadTarget(target: File, bytes: Long) {
    val directory = requireNotNull(target.absoluteFile.parentFile)
    requireUi(directory.mkdirs() || directory.isDirectory) { UiText("download_directory_failed") }
    if (directory.usableSpace >= bytes) return
    // A retry can reclaim space held by its own partial file.
    requireUi(target.isFile) { UiText("download_storage_full") }
    Files.delete(target.toPath())
    requireUi(directory.usableSpace >= bytes) { UiText("download_storage_full") }
}

/** Choose a reachable mirror once per host group, then transfer up to two missing files at a time. */
fun downloadModelFiles(files: List<ModelDownloadFile>, checkCancelled: () -> Unit,
    onInstalled: (ModelDownloadFile) -> Unit = {},
    progress: (completed: Int, total: Int, percent: Int) -> Unit) {
    if (files.isEmpty()) return
    val batch = GenerationContext()
    val cancelBatch = GenerationContext.current()?.onCancel { batch.cancel("CANCELLED") }
    val pool = Executors.newFixedThreadPool(2)
    var interrupted = false
    fun checkActive() {
        checkCancelled()
        batch.checkCancelled()
        if (Thread.currentThread().isInterrupted) throw CancellationException()
    }
    try {
        val preferredMirrors = mutableMapOf<List<String>, Int>()
        val routes = files.map { file ->
            checkActive()
            orderedSources(listOf(file.source.url) + file.source.mirrors, file.source.bytes, ::checkActive, preferredMirrors)
        }
        checkActive()
        val received = LongArray(files.size)
        val totalBytes = files.sumOf { it.source.bytes }
        var completed = 0
        fun publish() = progress(completed, files.size,
            (received.sum() * 100 / totalBytes).toInt().coerceAtMost(if (completed == files.size) 100 else 99))
        publish()
        val completion = ExecutorCompletionService<Unit>(pool)
        files.forEachIndexed { index, file -> completion.submit(Callable {
            checkActive()
            val temporary = File(file.target.parentFile, ".${file.target.name}.download")
            batch.run {
                downloadPinned(file.source, temporary, ::checkActive, routes[index]) { percent ->
                    synchronized(received) {
                        received[index] = file.source.bytes * percent / 100
                        publish()
                    }
                }
            }
            checkActive()
            Files.move(temporary.toPath(), file.target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            onInstalled(file)
            synchronized(received) { completed++; publish() }
        }) }
        repeat(files.size) { completion.take().get() }
    } catch (error: ExecutionException) {
        throw error.cause ?: error
    } catch (error: InterruptedException) {
        interrupted = true
        throw error
    } finally {
        cancelBatch?.close()
        batch.cancel("CANCELLED")
        pool.shutdownNow()
        // A retry must not clear this component while any of its writers are still running.
        while (true) {
            try { if (pool.awaitTermination(1, TimeUnit.SECONDS)) break }
            catch (_: InterruptedException) { interrupted = true }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }
}

/** Downloads are checked once while streaming; only verified files reach the installer. */
fun downloadModelFile(source: ModelDownload, target: File, checkCancelled: () -> Unit,
    ordered: List<String> = listOf(source.url) + source.mirrors,
    progress: (Int) -> Unit) {
    downloadPinned(source, target, checkCancelled, orderedSources(ordered, source.bytes, checkCancelled), progress)
}

private fun downloadPinned(source: ModelDownload, target: File, checkCancelled: () -> Unit,
    urls: List<String>, progress: (Int) -> Unit) {
    checkCancelled()
    prepareDownloadTarget(target, source.bytes)
    downloadFromSources(urls, source.bytes, checkCancelled) { input ->
        copyDownload(input, target, source.bytes, source.sha256, checkCancelled, progress)
    }
}

private fun downloadFromSources(urls: List<String>, bytes: Long, checkCancelled: () -> Unit, consume: (java.io.InputStream) -> Unit) {
    var failure: Exception? = null
    for (url in urls) {
        checkCancelled()
        failure = downloadSourceFailure { downloadFromUrl(url, bytes, checkCancelled, consume) } ?: return
        checkCancelled()
    }
    throw requireNotNull(failure)
}

internal inline fun downloadSourceFailure(action: () -> Unit): Exception? = try {
    action()
    null
} catch (error: UncheckedIOException) {
    requireNotNull(error.cause)
} catch (error: LocalizedArgumentException) {
    error
}

// Keep input failures recoverable without retrying output writes or cancellations.
internal inline fun <T> readDownloadSource(read: () -> T): T =
    try { read() } catch (error: IOException) { throw UncheckedIOException(error) }

private fun orderedSources(original: List<String>, bytes: Long, checkCancelled: () -> Unit,
    preferred: MutableMap<List<String>, Int>? = null): List<String> {
    checkCancelled()
    val urls = DownloadSources.candidates(original)
    if (urls.size < 2) return urls
    val preferFirst = DownloadSources.isGitHubReleaseAsset(urls.first())
    val index = preferred?.getOrPut(urls.map { URL(it).authority }) { preferredMirror(urls, bytes, preferFirst, checkCancelled) }
        ?: preferredMirror(urls, bytes, preferFirst, checkCancelled)
    return listOf(urls[index]) + urls.filterIndexed { i, _ -> i != index }
}

private fun Response.offersFile(bytes: Long): Boolean {
    val length = header("Content-Length")?.toLongOrNull()
    return code == 200 && !header("Content-Type")?.substringBefore(';').equals("text/html", ignoreCase = true) &&
        (length == null || length == bytes)
}

internal fun preferredMirror(urls: List<String>, bytes: Long, preferFirst: Boolean, checkCancelled: () -> Unit): Int {
    val calls = urls.map { mirrorClient.newCall(Request.Builder().url(it).head().header("Accept-Encoding", "identity").build()) }
    val results = LinkedBlockingQueue<Pair<Int, Boolean>>()
    try {
        calls.forEachIndexed { index, call -> call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { results.add(index to false) }
            override fun onResponse(call: Call, response: Response) {
                response.use { results.add(index to it.offersFile(bytes)) }
            }
        }) }
        var remaining = calls.size
        var awaitingPrimary = preferFirst
        var fallback: Int? = null
        while (remaining > 0) {
            checkCancelled()
            val (index, available) = results.poll(100, TimeUnit.MILLISECONDS) ?: continue
            remaining--
            if (available) {
                if (index == 0 || !awaitingPrimary) return index
                if (fallback == null) fallback = index
            } else if (index == 0) {
                awaitingPrimary = false
                fallback?.let { return it }
            }
        }
        return 0
    } finally {
        calls.forEach(Call::cancel)
    }
}

internal data class BridgePart(val url: String, val bytes: Long)

fun downloadSizedFile(url: String, bytes: Long, target: File, context: GenerationContext,
    progress: (Int) -> Unit) {
    try {
        context.run { downloadPart(BridgePart(url, bytes), target, context::checkCancelled, progress) }
        context.checkCancelled()
    } catch (error: Exception) {
        target.delete()
        context.checkCancelled()
        throw error
    }
}

internal fun downloadPart(part: BridgePart, target: File, checkCancelled: () -> Unit, progress: (Int) -> Unit,
    unpackedBytes: Long = 0, accept: () -> Unit = {}) {
    prepareDownloadTarget(target, part.bytes + unpackedBytes)
    downloadFromSources(orderedSources(listOf(part.url), part.bytes, checkCancelled), part.bytes, checkCancelled) { input ->
        copyDownload(input, target, part.bytes, null, checkCancelled, progress)
        accept()
    }
}

private fun downloadFromUrl(url: String, bytes: Long, checkCancelled: () -> Unit, consume: (java.io.InputStream) -> Unit) {
    val request = Request.Builder().url(url).header("User-Agent", "VoiceBag/${BuildConfig.VERSION_NAME}").build()
    val call = downloadClient.newCall(request)
    val headers = CompletableFuture<Response>()
    val hook = GenerationContext.current()?.onCancel {
        // DNS can still be resolving. Release the installer and close any active socket off the UI thread.
        headers.cancel(false)
        downloadClient.dispatcher.executorService.execute(call::cancel)
    }
    var complete = false
    try {
        checkCancelled()
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { headers.completeExceptionally(UncheckedIOException(e)) }
            override fun onResponse(call: Call, response: Response) {
                if (!headers.complete(response)) response.close()
            }
        })
        val response = try { headers.join() } catch (error: CompletionException) { throw error.cause ?: error }
        response.use {
            checkCancelled()
            requireUi(it.offersFile(bytes)) { UiText("download_service_unavailable") }
            consume(it.body.byteStream())
        }
        complete = true
    } finally {
        hook?.close()
        if (!complete) call.cancel()
    }
}

private fun copyDownload(input: java.io.InputStream, target: File, bytes: Long, sha256: String?,
    checkCancelled: () -> Unit, progress: (Int) -> Unit) {
    val digest = sha256?.let { MessageDigest.getInstance("SHA-256") }
    var total = 0L
    var lastPercent = 0
    progress(0)
    target.outputStream().buffered().use { output ->
        val buffer = ByteArray(128 * 1024)
        while (true) {
            checkCancelled()
            val count = readDownloadSource { input.read(buffer) }
            if (count < 0) break
            total += count
            requireUi(total <= bytes) { UiText("download_size_mismatch") }
            digest?.update(buffer, 0, count)
            output.write(buffer, 0, count)
            val percent = (total * 100 / bytes).toInt()
            if (percent != lastPercent) { progress(percent); lastPercent = percent }
        }
    }
    checkCancelled()
    requireUi(total == bytes) { UiText("download_size_mismatch") }
    if (digest != null) requireUi(digest.digest().toHexString() == sha256) { UiText("download_checksum_failed") }
}
