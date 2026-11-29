package dev.renakoni.voicebox.studio.community

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.renakoni.voicebox.R
import dev.renakoni.voicebox.bridge.GenerationContext
import dev.renakoni.voicebox.core.community.CommunityArchive
import dev.renakoni.voicebox.core.community.CommunityCatalog
import dev.renakoni.voicebox.core.community.CommunityReference
import dev.renakoni.voicebox.core.community.CommunityVoice
import dev.renakoni.voicebox.core.community.CommunityWeightPair
import dev.renakoni.voicebox.core.downloadSizedFile
import dev.renakoni.voicebox.core.community.prepareCommunityPreset
import dev.renakoni.voicebox.core.community.CommunityPresetFiles
import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.core.i18n.userText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

internal data class CommunitySelection(val voice: CommunityVoice, val pair: CommunityWeightPair,
    val gpt: File, val sovits: File, val audio: File?, val reference: CommunityReference?, val cover: File?)

internal class CommunityBrowser(private val context: Context, private val scope: CoroutineScope) {
    var visible by mutableStateOf(false); private set
    var catalog by mutableStateOf<CommunityCatalog?>(null); private set
    var loading by mutableStateOf(false); private set
    var selected by mutableStateOf<CommunityVoice?>(null); private set
    var archive by mutableStateOf<CommunityArchive?>(null); private set
    var working by mutableStateOf(false); private set
    var progress by mutableStateOf<Int?>(null); private set
    var error by mutableStateOf<UiText?>(null); private set
    val avatars = CommunityAvatarCache(context.cacheDir, scope)
    private val root = File(context.noBackupFilesDir, "community-import")
    private val cache = File(context.noBackupFilesDir, "community-downloads")
    private var operation: GenerationContext? = null
    private var job: Job? = null

    fun open() {
        visible = true
        if (catalog == null && !loading) {
            loading = true
            error = null
            scope.launch {
                try {
                    catalog = withContext(Dispatchers.IO) {
                        val characters = context.assets.open("community-characters.json").bufferedReader().use { JSONObject(it.readText()) }
                        CommunityCatalog(context.assets.open("community-voices.json").bufferedReader().use { it.readText() }, characters)
                    }
                } catch (failure: Exception) {
                    if (failure is CancellationException) throw failure
                    error = UiText(R.string.community_catalog_failed)
                } finally { loading = false }
            }
        }
    }

    fun select(voice: CommunityVoice) {
        if (working) return
        selected = voice
        archive = null
        error = null
    }

    fun back() {
        if (working) {
            cancel()
            return
        }
        if (selected != null) {
            selected = null
            archive = null
            error = null
        } else {
            visible = false
        }
        discardFiles()
    }

    fun close() {
        cancel()
        visible = false
        selected = null
        archive = null
        error = null
        if (!working) discardFiles()
    }

    fun download() {
        val voice = selected ?: return
        if (working) return
        runOperation { request ->
            val downloaded = withContext(Dispatchers.IO) {
                root.deleteRecursively()
                check(root.mkdirs())
                val zip = File(root, "package.zip")
                downloadSizedFile(voice.downloadUrl, voice.bytes, zip, request) { percent ->
                    scope.launch { if (operation === request) progress = percent }
                }
                CommunityArchive(zip, voice)
            }
            archive = downloaded
        }
    }

    fun preparePreset(voice: CommunityVoice, needsWeights: Boolean, onReady: (CommunityPresetFiles) -> Unit) {
        if (working || voice != selected || voice.preset == null) return
        runOperation { request ->
            val files = withContext(Dispatchers.IO) {
                root.deleteRecursively()
                prepareCommunityPreset(voice, cache, root, needsWeights, request) { percent ->
                    scope.launch { if (operation === request) progress = percent }
                }
            }
            request.checkCancelled()
            onReady(files)
        }
    }

    fun prepare(pair: CommunityWeightPair, reference: CommunityReference?, onReady: (CommunitySelection) -> Unit) {
        val voice = selected ?: return
        val contents = archive ?: return
        if (working || pair !in contents.pairs || (reference != null && reference !in contents.references)) return
        runOperation { request ->
            val selection = withContext(Dispatchers.IO) {
                val stage = File(root, "selected").apply {
                    deleteRecursively()
                    check(mkdirs())
                }
                fun extract(path: String, name: String, limit: Long) = File(stage, name).also {
                    contents.extract(path, it, limit) { request.checkCancelled(); ensureActive() }
                }
                val gpt = extract(pair.gpt, "gpt.ckpt", 2L * 1024 * 1024 * 1024)
                val sovits = extract(pair.sovits, "sovits.pth", 2L * 1024 * 1024 * 1024)
                val audio = reference?.let { extract(it.path, "reference.${it.path.substringAfterLast('.').lowercase()}", 32L * 1024 * 1024) }
                val cover = contents.cover?.let { extract(it, "cover.${it.substringAfterLast('.').lowercase()}", 16L * 1024 * 1024) }
                CommunitySelection(voice, pair, gpt, sovits, audio, reference, cover)
            }
            request.checkCancelled()
            onReady(selection)
        }
    }

    private fun runOperation(block: suspend (GenerationContext) -> Unit) {
        val request = GenerationContext()
        operation = request
        working = true
        progress = null
        error = null
        job = scope.launch {
            var succeeded = false
            try {
                block(request)
                succeeded = true
            } catch (failure: Exception) {
                if (failure !is CancellationException) error = failure.userText() ?: UiText(R.string.community_download_failed)
            } finally {
                if ((!succeeded && archive == null) || !visible) withContext(NonCancellable + Dispatchers.IO) { root.deleteRecursively() }
                operation = null
                progress = null
                working = false
            }
        }
    }

    fun cancel() {
        operation?.cancel("CANCELLED")
    }

    fun dispose(importing: Boolean) {
        visible = false
        cancel()
        job?.cancel()
        if (!working && !importing) discardFiles()
    }

    private fun discardFiles() {
        root.deleteRecursively()
    }
}
