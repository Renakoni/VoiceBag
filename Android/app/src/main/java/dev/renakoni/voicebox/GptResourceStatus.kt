package dev.renakoni.voicebox

import android.content.Context
import dev.renakoni.voicebox.bridge.ResourcePack
import java.io.File
import org.json.JSONObject

// The model page can read file sizes before a compatible bridge is available.
// The bridge still owns resource validation and installation.
internal fun gptResourceStatus(context: Context, packs: List<ResourcePack>): List<ResourcePack> {
    val runtime = context.getExternalFilesDir(null)?.resolve("RuntimeAssets") ?: return packs
    if (!runtime.isDirectory) return packs

    fun asset(name: String) = context.assets.open("gpt-resources/$name").bufferedReader().use { JSONObject(it.readText()) }
    val catalog = asset("official-models.json")
    val outputs = asset("official-runtime/resources.lock.json").getJSONObject("outputs")
    val imported = runCatching { JSONObject(File(runtime, ".imported-runtime.json").readText()) }.getOrNull()
    fun bytes(path: String) = File(runtime, path).takeIf { it.isFile }?.length() ?: -1L
    fun outputPresent(path: String): Boolean {
        val size = bytes(path)
        if (size < 0) {
            return path == "language_frontends/japanese/COPYING" && imported != null &&
                imported.keys().asSequence().any { it.startsWith("language_frontends/japanese/") }
        }
        if (imported?.optJSONObject(path)?.optLong("bytes", -1) == size) return true
        val candidates = outputs.getJSONArray(path)
        return (0 until candidates.length()).any { candidates.getJSONObject(it).getLong("bytes") == size }
    }

    val english = "language_frontends/english"
    val externalGraphs = File(runtime, "$english/external").isDirectory
    return packs.map { pack ->
        val present = if (pack.id == "common") {
            val raw = catalog.getJSONArray("runtime")
            val language = catalog.getJSONArray("languageFrontends")
            (0 until raw.length()).all { i ->
                val entry = raw.getJSONObject(i)
                bytes(entry.getString("path")) == entry.getLong("bytes")
            } && (0 until language.length()).all { i ->
                val entry = language.getJSONObject(i)
                val path = entry.getString("path")
                !path.startsWith("pos-") || bytes("$english/$path") == entry.getLong("bytes")
            } && outputs.keys().asSequence().filter { path ->
                when {
                    path.startsWith("v4-vocoder/") || path.startsWith("v5-vocoder/") -> false
                    path.startsWith("$english/external/") -> externalGraphs
                    path == "$english/encoder.onnx" || path == "$english/decoder.onnx" -> !externalGraphs
                    else -> true
                }
            }.all(::outputPresent)
        } else {
            val paths = outputs.keys().asSequence().filter { it.startsWith("${pack.id}/") }.toList()
            paths.isNotEmpty() && paths.all(::outputPresent)
        }
        if (present) pack.copy(installed = true, remainingBytes = 0) else pack
    }
}
