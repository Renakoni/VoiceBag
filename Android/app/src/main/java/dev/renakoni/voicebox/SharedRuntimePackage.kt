package dev.renakoni.voicebox

import android.content.Context
import dev.renakoni.voicebox.core.deleteFileTree
import dev.renakoni.voicebox.core.installSizedModelArchive
import org.json.JSONObject
import java.io.File

internal class SharedRuntimePackage(private val context: Context) {
    private val catalog = context.assets.open("shared-runtime.json").bufferedReader().use { JSONObject(it.readText()) }
    private val directory = File(context.filesDir, "QualcommRuntime")
    private val version = catalog.getInt("version").toString()
    private val receipt = File(directory, ".voicebag-runtime")
    private val files = catalog.getJSONObject("files").let { names -> names.keys().asSequence().associateWith(names::getLong) }

    fun ensureInstalled(checkCancelled: () -> Unit) {
        checkCancelled()
        context.filesDir.listFiles { file -> file.name.startsWith(".resource-${directory.name}-") }
            .orEmpty().forEach(::deleteFileTree)
        val complete = files.all { (name, bytes) -> File(directory, name).let { it.isFile && it.length() == bytes } }
        if (complete && receipt.isFile && receipt.readText() == version) return
        if (!complete) {
            installSizedModelArchive(context, catalog.getString("url"), catalog.getLong("bytes"), files, directory,
                checkCancelled) {}
        }
        receipt.writeText(version)
    }
}
