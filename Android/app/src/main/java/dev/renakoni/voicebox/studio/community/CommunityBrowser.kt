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
import dev.renakoni.voicebox.core.community.CommunityReferenceSource
import dev.renakoni.voicebox.core.community.CommunityVoice
import dev.renakoni.voicebox.core.community.CommunityWeightPair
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
import java.nio.file.Files

internal data class CommunitySelection(val voice: CommunityVoice, val pair: CommunityWeightPair,
    val gpt: File, val sovits: File, val archive: CommunityArchive, val cover: File?)

internal data class CommunityReferences(val source: CommunityReferenceSource, val bundleId: String,
    val options: List<CommunityReference>, val selected: CommunityReference? = null)

internal class CommunityBrowser(private val context: Context, private val scope: CoroutineScope) {
    var visible by mutableStateOf(false); private set
    var catalog by mutableStateOf<CommunityCatalog?>(null); private set
    var loading by mutableStateOf(false); private set
    var selected by mutableStateOf<CommunityVoice?>(null); private set
    var working by mutableStateOf(false); private set
    var error by mutableStateOf<UiText?>(null); private set
    val avatars = CommunityAvatarCache(context.cacheDir, scope)
    private val session = lazy { createSession(context) }
    val downloads = CommunityDownloads(context, scope, session)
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
        error = null
    }

    fun back() {
        if (working) return
        if (selected != null) {
            selected = null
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
        error = null
        if (!working) discardFiles()
    }

    fun prepare(pair: CommunityWeightPair, onReady: (CommunitySelection) -> Unit) {
        val voice = selected ?: return
        val contents = downloads.state(voice)?.archive ?: return
        if (working || pair !in contents.pairs) return
        val request = GenerationContext()
        operation = request
        working = true
        error = null
        job = scope.launch {
            var selection: CommunitySelection? = null
            try {
                selection = withContext(Dispatchers.IO) {
                    val stage = File(session.value, "selected").apply {
                        deleteRecursively()
                        check(mkdirs())
                    }
                    fun extract(path: String, name: String, limit: Long) = File(stage, name).also {
                        contents.extract(path, it, limit) { request.checkCancelled(); ensureActive() }
                    }
                    val gpt = extract(pair.gpt, "gpt.ckpt", 2L * 1024 * 1024 * 1024)
                    val sovits = extract(pair.sovits, "sovits.pth", 2L * 1024 * 1024 * 1024)
                    val cover = contents.cover?.let {
                        extract(it, "cover.${it.substringAfterLast('.').lowercase()}", 16L * 1024 * 1024)
                    }
                    CommunitySelection(voice, pair, gpt, sovits, contents, cover)
                }.also { request.checkCancelled() }
            } catch (failure: Exception) {
                if (failure !is CancellationException) error = failure.userText() ?: UiText(R.string.community_prepare_failed)
            } finally {
                if (selection == null || !visible) withContext(NonCancellable + Dispatchers.IO) { discardFiles() }
                operation = null
                working = false
            }
            if (visible) selection?.let(onReady)
        }
    }

    fun cancel() {
        operation?.cancel("CANCELLED")
    }

    fun dispose(importing: Boolean) {
        visible = false
        cancel()
        job?.cancel()
        downloads.dispose()
        if (!working && !importing) discardFiles()
    }

    private fun discardFiles() {
        if (session.isInitialized()) {
            File(session.value, "selected").deleteRecursively()
            session.value.delete()
        }
    }

    private companion object {
        private var started = false

        @Synchronized fun createSession(context: Context): File {
            val root = File(context.noBackupFilesDir, "community-import")
            if (!started) {
                // Only sessions from the previous process can be abandoned here.
                root.deleteRecursively()
                started = true
            }
            check(root.isDirectory || root.mkdirs())
            return Files.createTempDirectory(root.toPath(), "session-").toFile()
        }
    }
}
