package dev.renakoni.voicebox.core.community

import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.core.i18n.requireUi
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

data class CommunityWeightPair(val gpt: String, val sovits: String) {
    val label get() = "$gpt + ${sovits.substringAfterLast('/')}"
}
data class CommunityReference(val path: String, val transcript: String, val language: String)

interface CommunityReferenceSource {
    val references: List<CommunityReference>
    fun extract(path: String, destination: File, maxBytes: Long, checkCancelled: () -> Unit)
}

/** Extract only the selected files, never unpack paths from an untrusted ZIP. */
class CommunityArchive(private val file: File, voice: CommunityVoice) : CommunityReferenceSource {
    val pairs: List<CommunityWeightPair>
    override val references: List<CommunityReference>
    val cover: String?

    init {
        openZip().use { zip ->
            val language = voice.language
            requireUi(zip.size() <= 20_000) { UiText("community_archive_invalid") }
            val files = zip.entries().asSequence().filterNot { it.isDirectory }.toList()
            val entries = files.associateBy { entryName(it).replace('\\', '/') }
            requireUi(entries.size == files.size) { UiText("community_archive_invalid") }
            val names = entries.keys
            val groups = names.filter { it.endsWith(".ckpt", true) || it.endsWith(".pth", true) }
                .groupBy { it.substringBeforeLast('/', "") }
            // Headers are an early rejection only; the backend validates config and tensors.
            val expectedMarker = when (voice.architecture) {
                "v2Pro" -> "05"
                "v2ProPlus" -> "06"
                "v4" -> if (voice.weightType == "lora") "04" else "PK"
                else -> if (voice.weightType == "lora") "08" else "PK"
            }
            var hasWeightPair = false
            pairs = buildList {
                for (group in groups.values) {
                    val gpt = group.filter { it.endsWith(".ckpt", true) }
                    if (gpt.isEmpty()) continue
                    val sovits = group.filter { it.endsWith(".pth", true) }.filter { path ->
                        hasWeightPair = true
                        zip.getInputStream(entries.getValue(path)).buffered().use { input ->
                            val marker = "${input.read().toChar()}${input.read().toChar()}"
                            (marker == "PK" || marker == expectedMarker) &&
                                input.read() == 3 && input.read() == 4
                        }
                    }
                    requireUi(size + gpt.size.toLong() * sovits.size <= 100) { UiText("community_pair_missing") }
                    for (first in gpt) for (second in sovits) add(CommunityWeightPair(first, second))
                }
            }
            requireUi(pairs.isNotEmpty()) { UiText(if (hasWeightPair) "community_archive_unsupported" else "community_pair_missing") }
            val transcripts = mutableMapOf<String, Pair<String, String>>()
            val parsedLists = mutableSetOf<String>()
            val byFilename = names.groupBy { it.substringAfterLast('/') }
            val configs = names.filter { it.substringAfterLast('/') == "config.json" }
            configs.forEach { configPath ->
                val config = runCatching { JSONObject(readSmall(zip, entries.getValue(configPath))) }.getOrNull() ?: return@forEach
                val root = configPath.substringBeforeLast('/', "")
                val lists = config.optJSONArray("lists") ?: return@forEach
                repeat(lists.length()) { index ->
                    val list = lists.optJSONObject(index) ?: return@repeat
                    val path = list.optString("file")
                    val resolved = listOf(path, join(root, path)).firstOrNull { it in names } ?: return@repeat
                    if (parsedLists.add(resolved)) parseList(readSmall(zip, entries.getValue(resolved)), names,
                        byFilename, root, list.optString("lang", language), transcripts)
                }
            }
            names.filter { it.endsWith(".list", true) && it !in parsedLists }.forEach { path ->
                parseList(readSmall(zip, entries.getValue(path)), names, byFilename, path.substringBeforeLast('/', ""), language, transcripts)
            }
            references = names.filter { entries.getValue(it).size in 1..32L * 1024 * 1024 &&
                it.substringAfterLast('.').lowercase() in setOf("wav", "ogg", "mp3", "flac", "m4a") }
                .map { path ->
                    val text = transcripts[path]
                    val inferred = path.substringAfterLast('/').substringBeforeLast('.').replace(Regex("^【[^】]*】"), "").trim()
                    CommunityReference(path, text?.first ?: inferred.takeUnless { it.matches(Regex("[\\d_ -]+")) }.orEmpty(),
                        text?.second ?: language)
                }
            cover = names.firstOrNull { name ->
                entries.getValue(name).size in 1..16L * 1024 * 1024 &&
                    name.substringAfterLast('/').substringBeforeLast('.').lowercase() in setOf("cover", "avatar", "封面") &&
                    name.substringAfterLast('.').lowercase() in setOf("png", "jpg", "jpeg", "webp")
            }
        }
    }

    override fun extract(path: String, destination: File, maxBytes: Long, checkCancelled: () -> Unit) {
        openZip().use { zip ->
            val entry = requireNotNull(zip.entries().asSequence().firstOrNull { entryName(it).replace('\\', '/') == path })
            requireUi(entry.size in 1..maxBytes) { UiText("community_archive_invalid") }
            requireUi(destination.parentFile!!.usableSpace >= entry.size) { UiText("download_storage_full") }
            try {
                zip.getInputStream(entry).use { input -> destination.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var written = 0L
                    while (true) {
                        checkCancelled()
                        val count = input.read(buffer)
                        if (count < 0) break
                        written += count
                        requireUi(written <= entry.size) { UiText("community_archive_invalid") }
                        output.write(buffer, 0, count)
                    }
                    requireUi(written == entry.size) { UiText("community_archive_invalid") }
                } }
            } catch (error: Exception) {
                destination.delete()
                throw error
            }
        }
    }

    internal fun copyReferences(checkCancelled: () -> Unit,
        write: (CommunityReference, InputStream, Long) -> Unit) {
        openZip().use { zip ->
            val entries = zip.entries().asSequence().associateBy { entryName(it).replace('\\', '/') }
            for (reference in references) {
                checkCancelled()
                val entry = entries.getValue(reference.path)
                zip.getInputStream(entry).use { input -> write(reference, input, entry.size) }
            }
        }
    }

    private fun readSmall(zip: ZipFile, entry: ZipEntry): String {
        requireUi(entry.size in 0..2_097_152) { UiText("community_archive_invalid") }
        val bytes = ByteArray(entry.size.toInt())
        DataInputStream(zip.getInputStream(entry)).use { input ->
            input.readFully(bytes)
            requireUi(input.read() == -1) { UiText("community_archive_invalid") }
        }
        return bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
    }

    private fun parseList(text: String, names: Set<String>, byFilename: Map<String, List<String>>, root: String, fallback: String,
        result: MutableMap<String, Pair<String, String>>) {
        text.lineSequence().forEach { line ->
            val parts = line.split('|', limit = 4)
            if (parts.size != 4 || parts[3].isBlank()) return@forEach
            val path = parts[0].replace('\\', '/').removePrefix("./")
            val resolved = listOf(path, join(root, path)).firstOrNull { it in names }
                ?: byFilename[path.substringAfterLast('/')]?.singleOrNull()
                ?: return@forEach
            result[resolved] = parts[3].trim() to parts[2].trim().lowercase().ifBlank { fallback }
        }
    }

    private fun join(root: String, path: String) = if (root.isEmpty()) path else "$root/$path"

    private fun openZip() = ZipFile(file, Charset.forName("CP437"))

    // Many community ZIPs use legacy filenames plus Info-ZIP's Unicode Path
    // extra field instead of the UTF-8 flag. Java's ZipFile ignores that field.
    private fun entryName(entry: ZipEntry): String {
        val extra = ByteBuffer.wrap(entry.extra ?: return entry.name).order(ByteOrder.LITTLE_ENDIAN)
        while (extra.remaining() >= 4) {
            val tag = extra.short.toInt() and 0xffff
            val size = extra.short.toInt() and 0xffff
            if (size > extra.remaining()) break
            val end = extra.position() + size
            if (tag == 0x7075 && size >= 5 && extra.get().toInt() == 1) {
                extra.position(extra.position() + 4)
                return ByteArray(size - 5).also { extra.get(it) }.toString(Charsets.UTF_8)
            }
            extra.position(end)
        }
        return entry.name
    }
}
