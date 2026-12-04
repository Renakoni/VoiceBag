package dev.renakoni.voicebox.studio.community

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.renakoni.voicebox.core.DownloadSources
import dev.renakoni.voicebox.core.community.CommunityVoice
import dev.renakoni.voicebox.studio.VoiceAvatar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt

@Composable
internal fun CommunityAvatar(voice: CommunityVoice, cache: CommunityAvatarCache, name: String, size: Dp = 44.dp) {
    val path by produceState("", cache, voice.avatarUrl) {
        value = ""
        value = cache.thumbnail(voice.avatarUrl)
    }
    VoiceAvatar(
        name = name,
        path = path,
        modifier = Modifier.size(size)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f), CircleShape),
    )
}

internal class CommunityAvatarCache(cacheDir: File, private val scope: CoroutineScope) {
    private val directory by lazy {
        File(cacheDir, "community-avatars").deleteRecursively()
        File(cacheDir, "community-avatar-thumbnails")
    }
    private val downloads = Semaphore(4)
    private val pending = mutableMapOf<String, Deferred<String>>()

    suspend fun thumbnail(url: String?): String {
        if (url == null) return ""
        return withContext(Dispatchers.Main.immediate) {
            // Leaving a list item must not cancel the request another item is waiting for.
            val request = pending[url] ?: scope.async(Dispatchers.Main.immediate, start = CoroutineStart.LAZY) {
                try {
                    loadThumbnail(url)
                } finally {
                    pending.remove(url)
                }
            }.also { pending[url] = it }
            request.await()
        }
    }

    private suspend fun loadThumbnail(url: String): String =
        withContext(Dispatchers.IO) {
            val key = UUID.nameUUIDFromBytes(url.encodeToByteArray())
            val target = File(directory, "$key.webp")
            if (target.isFile) return@withContext target.absolutePath
            try {
                downloads.withPermit {
                    val path = url.removePrefix("https://")
                    val bytes = thumbnailBytes("${DownloadSources.cnbIndex}/avatars/$path.webp", preSized = true)
                        ?: thumbnailBytes(url, preSized = false) ?: return@withPermit ""
                    check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
                    val temporary = File.createTempFile("avatar-", ".webp", directory)
                    try {
                        temporary.writeBytes(bytes)
                        Files.move(temporary.toPath(), target.toPath(), REPLACE_EXISTING)
                    } finally { temporary.delete() }
                    target.absolutePath
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                ""
            }
        }

    private suspend fun thumbnailBytes(url: String, preSized: Boolean): ByteArray? {
        try {
            val connection = URL(url).openConnection() as HttpsURLConnection
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.setRequestProperty("Accept", "image/webp,image/png,image/jpeg")
            val data = try {
                if (connection.responseCode != 200 || connection.contentLengthLong > MAX_IMAGE_BYTES ||
                    connection.contentType?.substringBefore(';') !in imageTypes) return null
                connection.inputStream.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (output.size() + count > MAX_IMAGE_BYTES) return null
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
            } finally { connection.disconnect() }
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data))) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val size = info.size
                if (preSized) require(info.mimeType == "image/webp" && maxOf(size.width, size.height) <= 160)
                val scale = minOf(1.0, 160.0 / maxOf(size.width, size.height))
                decoder.setTargetSize((size.width * scale).roundToInt().coerceAtLeast(1),
                    (size.height * scale).roundToInt().coerceAtLeast(1))
            }
            return try {
                if (preSized) data else ByteArrayOutputStream().use { output ->
                    check(bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 88, output))
                    output.toByteArray()
                }
            } finally { bitmap.recycle() }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return null
        }
    }

    private companion object {
        val imageTypes = setOf("image/webp", "image/png", "image/jpeg")
        const val MAX_IMAGE_BYTES = 4 * 1024 * 1024
    }
}
