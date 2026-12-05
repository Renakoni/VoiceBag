package dev.renakoni.voicebox.studio

import android.app.Application
import android.util.Log
import android.util.Xml
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.renakoni.voicebox.BuildConfig
import dev.renakoni.voicebox.R
import dev.renakoni.voicebox.core.DownloadSources
import dev.renakoni.voicebox.core.GitHubReleases
import dev.renakoni.voicebox.core.ModelDownload
import dev.renakoni.voicebox.core.downloadModelFile
import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.core.i18n.requireUi
import dev.renakoni.voicebox.core.i18n.userText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

private const val APP_RELEASES_URL = GitHubReleases.releasesUrl
private val apkDownloadLock = Mutex()

internal data class AppUpdate(val version: String, val code: Int, val notesHtml: String?, val apk: ModelDownload) {
    val releaseUrl get() = apk.url.substringBefore("/download/") + "/tag/v$version"

    fun notesFor(language: String): String? {
        val html = notesHtml ?: return null
        if (html.isBlank()) return ""
        val title = if (language == "zh") "\u4e2d\u6587" else "English"
        val headings = notesHeading.findAll(html).toList()
        val index = headings.indexOfFirst { it.groupValues[1].trim().equals(title, ignoreCase = true) }
        if (index < 0) return null
        val start = headings[index].range.last + 1
        val end = headings.getOrNull(index + 1)?.range?.first ?: html.length
        return html.substring(start, end).trim().takeIf { it.isNotEmpty() }
    }

    companion object {
        // GitHub renders level-two Markdown headings as HTML.
        private val notesHeading = Regex("<h2\\b[^>]*>(.*?)</h2\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        suspend fun fetch(): AppUpdate? = coroutineScope {
            val upstream = async(Dispatchers.IO) { runCatching { GitHubReleases.latestTag() } }
            val domestic = runCatching { mirrorRelease() }
            val latest = upstream.await()
            if (domestic.isFailure && latest.isFailure) throw checkNotNull(latest.exceptionOrNull())
            val installed = checkNotNull(releaseVersion("v${BuildConfig.VERSION_NAME}"))
            val mirror = domestic.getOrNull()?.takeIf {
                it.code > BuildConfig.VERSION_CODE && compareVersions(checkNotNull(releaseVersion("v${it.version}")), installed) > 0
            }
            val tag = latest.getOrNull() ?: return@coroutineScope mirror
            val candidate = releaseVersion(tag) ?: return@coroutineScope mirror
            val available = mirror?.let { checkNotNull(releaseVersion("v${it.version}")) } ?: installed
            val comparison = compareVersions(candidate, available)
            if (comparison < 0 || (comparison == 0 && mirror == null)) return@coroutineScope mirror
            try { githubRelease(tag) ?: mirror } catch (error: Exception) { mirror ?: throw error }
        }

        private fun mirrorRelease(): AppUpdate {
            val manifest = JSONObject(GitHubReleases.indexText("${DownloadSources.cnbIndex}/stable.json"))
            val tag = manifest.getString("tag")
            val version = manifest.getString("versionName")
            val code = manifest.getInt("versionCode")
            require(tag == "v$version" && releaseVersion(tag) != null && code > 0)
            val apk = manifest.getJSONObject("apk")
            val name = apk.getString("name")
            require(name in listOf("Voicebox-$version-arm64.apk", "VoiceBag-$version-arm64.apk"))
            val url = "${DownloadSources.cnbReleases}/download/$tag/$name"
            val bytes = apk.getLong("size")
            val digest = apk.getString("sha256")
            require(apk.getString("url") == url && bytes > 0 && digest.matches(Regex("[0-9a-f]{64}")))
            val notes = if (manifest.isNull("notesHtml")) null else manifest.getString("notesHtml")
            return AppUpdate(version, code, notes, ModelDownload(url, bytes, digest))
        }

        private fun githubRelease(tag: String): AppUpdate? {
            val versions = GitHubReleases.text("https://raw.githubusercontent.com/${GitHubReleases.repository}/refs/tags/$tag/Android/gradle.properties")
            val properties = Properties().apply { versions.reader().use(::load) }
            val code = properties.getProperty("voiceboxVersionCode").toInt()
            val version = properties.getProperty("voiceboxVersionName")
            require(code > 0 && tag == "v$version")
            if (code <= BuildConfig.VERSION_CODE) return null

            val assetBase = "$APP_RELEASES_URL/download/$tag"
            val checksums = GitHubReleases.text("$assetBase/SHA256SUMS.txt")
            val checksum = Regex("([0-9a-fA-F]{64})[ \\t]+\\*?((?:Voicebox|VoiceBag)-${Regex.escape(version)}-arm64\\.apk)")
            val (_, digest, name) = checksums.lineSequence().mapNotNull { checksum.matchEntire(it.trim()) }.single().groupValues
            val url = "$assetBase/$name"
            val bytes = GitHubReleases.size(url)
            val notes = try {
                releaseNotes(tag)
            } catch (e: Exception) {
                Log.w("VoiceBoxUpdate", "Could not load release notes", e)
                null
            }
            return AppUpdate(version, code, notes, ModelDownload(url, bytes, digest.lowercase()))
        }

        private fun releaseVersion(tag: String): Triple<Int, Int, Int>? {
            val parts = Regex("v([0-9]+)\\.([0-9]+)\\.([0-9]+)").matchEntire(tag)?.groupValues ?: return null
            return Triple(parts[1].toIntOrNull() ?: return null, parts[2].toIntOrNull() ?: return null,
                parts[3].toIntOrNull() ?: return null)
        }

        private fun compareVersions(a: Triple<Int, Int, Int>, b: Triple<Int, Int, Int>) =
            compareValuesBy(a, b, { it.first }, { it.second }, { it.third })

        private fun releaseNotes(tag: String): String? {
            val parser = Xml.newPullParser().apply { setInput(GitHubReleases.text("$APP_RELEASES_URL.atom").reader()) }
            var matchingEntry = false
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != XmlPullParser.START_TAG) continue
                when (parser.name) {
                    "entry" -> matchingEntry = false
                    "id" -> matchingEntry = parser.nextText().substringAfterLast('/') == tag
                    "content" -> if (matchingEntry) return parser.nextText().trim()
                }
            }
            // Independent bridge releases can push the app tag out of the public feed.
            return GitHubReleases.releaseNotesHtml(tag)
        }
    }
}

internal sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object Current : UpdateState
    data class Failed(val reason: UiText) : UpdateState
    data object Available : UpdateState
    data class Downloading(val percent: Int) : UpdateState
    data class Ready(val file: File) : UpdateState
}

internal class AppUpdateViewModel(private val app: Application) : AndroidViewModel(app) {
    var release by mutableStateOf<AppUpdate?>(null)
        private set
    var state by mutableStateOf<UpdateState>(UpdateState.Idle)
        private set

    var show by mutableStateOf(false)
        private set
    private var showWhenAvailable = false

    fun checkOnLaunch() {
        if (state != UpdateState.Idle) return
        showWhenAvailable = true
        check()
    }

    fun open() {
        showWhenAvailable = false
        show = true
        if (release == null) check()
    }

    fun dismiss() {
        show = false
    }

    fun check() {
        if (state == UpdateState.Checking || state is UpdateState.Downloading) return
        release = null
        state = UpdateState.Checking
        viewModelScope.launch {
            state = try {
                val update = withContext(Dispatchers.IO) { AppUpdate.fetch() }
                release = update
                if (showWhenAvailable && update != null) show = true
                if (update == null) UpdateState.Current else UpdateState.Available
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("VoiceBoxUpdate", "Update check failed", e)
                UpdateState.Failed(e.userText() ?: UiText(R.string.update_check_failed))
            } finally {
                showWhenAvailable = false
            }
        }
    }

    fun download() {
        val update = release ?: return
        if (state != UpdateState.Available && state !is UpdateState.Failed) return
        state = UpdateState.Downloading(0)
        viewModelScope.launch {
            state = try {
                val file = apkDownloadLock.withLock {
                    withContext(Dispatchers.IO) {
                        val directory = File(app.cacheDir, "app-updates").apply { mkdirs() }
                        // Only a fully validated download is published under this release-specific name.
                        val apk = File(directory, "Voicebox-${update.code}-${update.apk.sha256}.apk")
                        directory.listFiles().orEmpty().forEach { file ->
                            val code = file.name.removePrefix("Voicebox-").takeWhile(Char::isDigit).toIntOrNull()
                            if (file.name.startsWith("download-") || (code != null && code <= BuildConfig.VERSION_CODE)) file.delete()
                        }
                        if (apk.isFile && apk.length() == update.apk.bytes) return@withContext apk
                        Files.deleteIfExists(apk.toPath())
                        val part = File.createTempFile("download-", ".apk", directory)
                        try {
                            downloadModelFile(update.apk, part, { ensureActive() }) { state = UpdateState.Downloading(it) }
                            @Suppress("DEPRECATION")
                            val info = app.packageManager.getPackageArchiveInfo(part.path, 0)
                            requireUi(info != null && info.packageName == app.packageName &&
                                info.longVersionCode == update.code.toLong() && info.versionName == update.version) {
                                UiText(R.string.update_package_mismatch)
                            }
                            Files.move(part.toPath(), apk.toPath(), StandardCopyOption.ATOMIC_MOVE)
                            apk
                        } finally {
                            part.delete()
                        }
                    }
                }
                UpdateState.Ready(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                UpdateState.Failed(e.userText() ?: UiText(R.string.download_failed))
            }
        }
    }
}
