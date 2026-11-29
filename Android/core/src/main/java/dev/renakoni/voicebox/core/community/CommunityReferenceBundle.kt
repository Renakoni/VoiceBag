package dev.renakoni.voicebox.core.community

import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.core.i18n.requireUi
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** App-owned archive containing the original recordings and their labels, without the model weights. */
class CommunityReferenceBundle(private val file: File) : CommunityReferenceSource {
    override val references = ZipFile(file).use { zip ->
        val index = zip.getEntry("references.json")
        val items = zip.getInputStream(index).bufferedReader().use { JSONArray(it.readText()) }
        List(items.length()) { i ->
            val item = items.getJSONObject(i)
            CommunityReference(item.getString("path"), item.getString("transcript"), item.getString("language"))
        }
    }

    override fun extract(path: String, destination: File, maxBytes: Long, checkCancelled: () -> Unit) {
        val index = references.indexOfFirst { it.path == path }
        require(index >= 0)
        try {
            ZipFile(file).use { zip ->
                val entry = zip.getEntry("audio/$index")
                requireUi(entry != null && entry.size in 1..maxBytes) { UiText("community_archive_invalid") }
                requireUi(destination.parentFile!!.usableSpace >= entry.size) { UiText("download_storage_full") }
                zip.getInputStream(entry).use { input ->
                    destination.outputStream().buffered().use { output ->
                        copy(input, output, entry.size, ByteArray(64 * 1024), checkCancelled)
                    }
                }
            }
        } catch (failure: Exception) {
            destination.delete()
            throw failure
        }
    }

    companion object {
        fun save(file: File, archive: CommunityArchive, checkCancelled: () -> Unit) {
            val directory = requireNotNull(file.parentFile)
            check(directory.isDirectory || directory.mkdirs())
            val temporary = File.createTempFile("references-", ".zip", directory)
            try {
                val index = JSONArray()
                val buffer = ByteArray(64 * 1024)
                ZipOutputStream(temporary.outputStream().buffered()).use { output ->
                    output.setLevel(Deflater.BEST_SPEED)
                    archive.copyReferences(checkCancelled) { reference, input, bytes ->
                        output.putNextEntry(ZipEntry("audio/${index.length()}"))
                        copy(input, output, bytes, buffer, checkCancelled)
                        output.closeEntry()
                        index.put(JSONObject().put("path", reference.path).put("transcript", reference.transcript)
                            .put("language", reference.language))
                    }
                    output.putNextEntry(ZipEntry("references.json"))
                    output.write(index.toString().toByteArray())
                    output.closeEntry()
                }
                checkCancelled()
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } finally { temporary.delete() }
        }

        private fun copy(input: InputStream, output: OutputStream, bytes: Long, buffer: ByteArray, checkCancelled: () -> Unit) {
            var copied = 0L
            while (true) {
                checkCancelled()
                val count = input.read(buffer)
                if (count < 0) break
                copied += count
                requireUi(copied <= bytes) { UiText("community_archive_invalid") }
                output.write(buffer, 0, count)
            }
            requireUi(copied == bytes) { UiText("community_archive_invalid") }
        }
    }
}
