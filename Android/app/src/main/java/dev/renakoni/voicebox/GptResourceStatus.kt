package dev.renakoni.voicebox

import android.content.Context
import dev.renakoni.voicebox.bridge.ResourcePack
import dev.renakoni.voicebox.bridge.ModelRef
import dev.renakoni.voicebox.bridge.OfficialVoice
import dev.renakoni.voicebox.core.regularFileAttributes
import java.io.File
import java.io.IOException
import org.json.JSONObject

internal fun gptStorageCatalog(context: Context) = context.assets.open("gpt-resources/official-models.json")
    .bufferedReader().use { JSONObject(it.readText()) }

internal fun bundledGptVoices(catalog: JSONObject): List<OfficialVoice> {
    val rows = catalog.getJSONArray("models")
    return List(rows.length()) { i ->
        val row = rows.getJSONObject(i)
        val variant = row.getString("architecture")
        val ref = ModelRef("gptsovits", variant, row.getString("id"))
        val label = when (variant) {
            "v2ProPlus" -> "model_v2_pro_plus"
            "v4" -> "model_v4"
            "v5turbo" -> "model_v5_turbo"
            else -> ""
        }
        OfficialVoice(ref, row.getString("name"), label)
    }
}

// The model page can read file sizes before a compatible bridge is available.
// The bridge still owns resource validation and installation.
internal fun gptResourceStatus(context: Context, packs: List<ResourcePack>): List<ResourcePack> {
    val runtime = context.getExternalFilesDir(null)?.resolve("RuntimeAssets") ?: return packs
    if (!runtime.isDirectory) return packs

    fun asset(name: String) = context.assets.open("gpt-resources/$name").bufferedReader().use { JSONObject(it.readText()) }
    val catalog = gptStorageCatalog(context)
    val outputs = asset("official-runtime/resources.lock.json").getJSONObject("outputs")
    val imported = runCatching { JSONObject(File(runtime, ".imported-runtime.json").readText()) }.getOrNull()
    fun present(path: String, officialBytes: Long? = null): Boolean {
        if (path == "language_frontends/japanese/COPYING" && imported != null && !imported.has(path) &&
            imported.keys().asSequence().any { it.startsWith("language_frontends/japanese/") }) return true
        val size = try {
            File(runtime, path).regularFileAttributes()?.size() ?: return false
        } catch (_: IOException) {
            return false
        }
        if (imported?.optJSONObject(path)?.optLong("bytes", -1) == size) return true
        if (officialBytes != null) return officialBytes == size
        val candidates = outputs.getJSONArray(path)
        return (0 until candidates.length()).any { candidates.getJSONObject(it).getLong("bytes") == size }
    }

    val english = "language_frontends/english"
    val externalGraphs = File(runtime, "$english/external").isDirectory
    return packs.map { pack ->
        val installed = if (pack.id == "common") {
            val raw = catalog.getJSONArray("runtime")
            val language = catalog.getJSONArray("languageFrontends")
            (0 until raw.length()).all { i ->
                val entry = raw.getJSONObject(i)
                present(entry.getString("path"), entry.getLong("bytes"))
            } && (0 until language.length()).all { i ->
                val entry = language.getJSONObject(i)
                val path = entry.getString("path")
                !path.startsWith("pos-") || present("$english/$path", entry.getLong("bytes"))
            } && outputs.keys().asSequence().filter { path ->
                when {
                    path.startsWith("v4-vocoder/") || path.startsWith("v5-vocoder/") -> false
                    path.startsWith("$english/external/") -> externalGraphs
                    path == "$english/encoder.onnx" || path == "$english/decoder.onnx" -> !externalGraphs
                    else -> true
                }
            }.all { present(it) }
        } else {
            val paths = outputs.keys().asSequence().filter { it.startsWith("${pack.id}/") }.toList()
            paths.isNotEmpty() && paths.all { present(it) }
        }
        if (installed) pack.copy(installed = true, remainingBytes = 0) else pack
    }
}
