package dev.renakoni.voicebox.studio.community

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.renakoni.voicebox.R
import dev.renakoni.voicebox.bridge.GenerationContext
import dev.renakoni.voicebox.core.community.CommunityArchive
import dev.renakoni.voicebox.core.community.CommunityPresetFiles
import dev.renakoni.voicebox.core.community.CommunityVoice
import dev.renakoni.voicebox.core.community.prepareCommunityPreset
import dev.renakoni.voicebox.core.downloadSizedFile
import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.core.i18n.userText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files

private val presetCacheLock = Mutex()

internal fun clearIdlePresetDownloads(clear: () -> Unit) {
    check(presetCacheLock.tryLock()) { "A community download is active" }
    try { clear() } finally { presetCacheLock.unlock() }
}

internal data class CommunityDownload(
    val percent: Int? = null,
    val archive: CommunityArchive? = null,
    val preset: CommunityPresetFiles? = null,
    val error: UiText? = null,
) {
    fun ready(needsWeights: Boolean) =
        archive != null || preset?.let { !needsWeights || (it.gpt?.isFile == true && it.sovits?.isFile == true) } == true
}

internal class CommunityDownloads(context: Context, private val scope: CoroutineScope, private val session: Lazy<File>) {
    private val entries = mutableStateMapOf<String, CommunityDownload>()
    private val directory = lazy { File(session.value, "downloads") }
    private val sharedCache = File(context.noBackupFilesDir, "community-downloads")
    private var request: GenerationContext? = null
    private var disposed = false
    var activeId by mutableStateOf<String?>(null)
        private set

    fun state(voice: CommunityVoice) = entries[voice.id]

    fun start(voice: CommunityVoice, needsWeights: Boolean) {
        val previous = state(voice)
        if (activeId != null || disposed || previous?.ready(needsWeights) == true) return
        val transfer = GenerationContext()
        request = transfer
        activeId = voice.id
        entries[voice.id] = CommunityDownload()
        scope.launch {
            var stage: File? = null
            var completed = false
            try {
                val result = withContext(Dispatchers.IO) {
                    fun progress(percent: Int) {
                        scope.launch {
                            if (request === transfer && transfer.cancellationReason == null) {
                                entries[voice.id] = CommunityDownload(percent = percent)
                            }
                        }
                    }
                    val root = directory.value
                    check(root.isDirectory || root.mkdirs())
                    val target = Files.createTempDirectory(root.toPath(), "download-").toFile()
                    stage = target
                    if (voice.preset == null) {
                        val zip = File(target, "package.zip")
                        downloadSizedFile(voice.downloadUrl, voice.bytes, zip, transfer, ::progress)
                        CommunityDownload(archive = CommunityArchive(zip, voice))
                    } else {
                        val job = coroutineContext.job
                        val files = transfer.onCancel { job.cancel() }.use {
                            presetCacheLock.withLock {
                                prepareCommunityPreset(voice, sharedCache, target, needsWeights, transfer, ::progress)
                            }
                        }
                        CommunityDownload(preset = files)
                    }
                }
                transfer.checkCancelled()
                completed = true
                entries[voice.id] = result
            } catch (failure: Exception) {
                val error = if (failure is CancellationException || transfer.cancellationReason != null) null
                    else failure.userText() ?: UiText(R.string.community_download_failed)
                if (previous == null && error == null) entries.remove(voice.id)
                else entries[voice.id] = (previous ?: CommunityDownload()).copy(error = error)
            } finally {
                request = null
                withContext(NonCancellable) {
                    withContext(Dispatchers.IO) {
                        if (completed) previous?.preset?.audio?.parentFile?.deleteRecursively()
                        else stage?.deleteRecursively()
                    }
                    activeId = null
                    if (disposed) withContext(Dispatchers.IO) { discardFiles() }
                }
            }
        }
    }

    fun cancel(voice: CommunityVoice) {
        if (activeId == voice.id) request?.cancel("CANCELLED")
    }

    fun dispose() {
        disposed = true
        request?.cancel("CANCELLED")
        if (activeId == null) discardFiles()
    }

    private fun discardFiles() {
        if (directory.isInitialized()) {
            directory.value.deleteRecursively()
            session.value.delete()
        }
    }
}
