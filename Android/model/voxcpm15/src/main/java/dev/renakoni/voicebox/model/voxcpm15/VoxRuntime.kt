package dev.renakoni.voicebox.model.voxcpm15

import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import dev.renakoni.voicebox.bridge.*
import dev.renakoni.voicebox.core.OutputStorage
import dev.renakoni.voicebox.core.i18n.UiText
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID

internal object VoxNative {
    fun load(directory: File) {
        System.load(File(directory, "libonnxruntime.so").absolutePath)
        System.load(File(directory, "libvoicebox_voxcpm15.so").absolutePath)
    }

    external fun hasAdreno(): Boolean
    external fun serve(models: String, libraries: String, work: String, route: String, cache: String,
        commandFd: Int, reportFd: Int)
}

internal class VoxRuntime(private val context: Context, private val directory: File, private val work: File,
    override val backend: ExecutionBackend, private val htp: Boolean) : BackendRuntime {
    private val models = File(directory, "models")
    private val route = if (htp) "htp" else if (backend == ExecutionBackend.WEBGPU) "adreno" else "cpu"
    override val runtimeLabel = when (route) {
        "htp" -> "CPU + Adreno + HTP"
        "adreno" -> "CPU + Adreno"
        else -> "CPU"
    }
    private var engine: Thread? = null
    private var commands: BufferedWriter? = null
    private var responses: BufferedReader? = null

    private fun contextCache(): File {
        val cache = File(context.codeCacheDir, "voxcpm15/${directory.name}").also { it.mkdirs() }
        val identity = File(cache, "device-build")
        val update = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        val build = "${Build.FINGERPRINT}\n$update"
        val graph = File(cache, "velocity.onnx")
        if (!identity.isFile || identity.readText() != build) {
            Files.deleteIfExists(graph.toPath())
            identity.writeText(build)
        }
        return graph
    }

    private fun open() {
        if (engine?.isAlive == true) return
        close()
        VoxNative.load(directory)
        listOf("prompt.f32", "prompt_text.txt").forEach { name ->
            File(models, name).copyTo(File(work, name), overwrite = true)
        }
        val cache = if (htp) contextCache().absolutePath else ""
        val command = ParcelFileDescriptor.createPipe()
        val report = ParcelFileDescriptor.createPipe()
        commands = ParcelFileDescriptor.AutoCloseOutputStream(command[1]).bufferedWriter()
        responses = ParcelFileDescriptor.AutoCloseInputStream(report[0]).bufferedReader()
        engine = Thread({
            command[0].use { input ->
                report[1].use { output ->
                    VoxNative.serve(models.absolutePath, directory.absolutePath, work.absolutePath, route,
                        cache, input.fd, output.fd)
                }
            }
        }, "VoxCPM-engine").also(Thread::start)
        try {
            Log.i("VoxCPM", "$runtimeLabel ${readReport("{\"load_seconds\"")}")
        } catch (error: IOException) {
            close()
            throw error
        }
    }

    private fun readReport(prefix: String): String {
        val line = responses?.readLine() ?: throw IOException("VoxCPM engine stopped")
        if (line.startsWith("ERROR ")) throw IOException(line.removePrefix("ERROR "))
        if (!line.startsWith(prefix)) throw IOException("Unexpected VoxCPM report: $line")
        return line
    }

    override fun warmup(request: GenerationRequest) {
        request.context.checkCancelled()
        open()
    }

    override fun generate(request: GenerationRequest, callbacks: BackendRuntimeCallbacks): GeneratedAudioFile {
        request.context.checkCancelled()
        require(request.synthesisText.isNotBlank())
        require(request.referenceAudioPath.isBlank() && request.referenceText.isBlank() &&
            request.auxiliaryReferenceAudioPaths.isEmpty()) { "VoxCPM 1.5 uses the bundled reference voice" }
        callbacks.onStage(GenerationStage.INITIALIZING_BACKEND,
            UiText("prototype_stage_initializing_backend", runtimeLabel).resolve(context.resources))
        open()
        File(work, "text.txt").writeText(request.synthesisText.trim())
        callbacks.onStage(GenerationStage.RUNNING_INFERENCE, UiText("stage_generating").resolve(context.resources))
        val stream = request.context.streamDirectory
        val command = if (stream == null) "offline" else "stream $stream"
        checkNotNull(commands).apply { write(command); newLine(); flush() }
        val report = readReport("{\"trial\"")
        readReport("DONE")
        request.context.checkCancelled()
        val metrics = JSONObject(report)
        val samples = metrics.getInt("samples")
        check(samples > 0)
        val outputRoot = OutputStorage(requireNotNull(context.getExternalFilesDir(null))).outputRoot()
        val output = File(outputRoot, "voxcpm15-${UUID.randomUUID()}.wav")
        Files.move(File(work, "speech.wav").toPath(), output.toPath())
        Log.i("VoxCPM", "$runtimeLabel ${if (stream == null) "offline" else "stream"} $report")
        return GeneratedAudioFile(output, samples, 44100, metrics.getDouble("wall"))
    }

    override fun trimMemory() = close()

    override fun close() {
        runCatching { commands?.close() }
        commands = null
        engine?.join()
        engine = null
        responses?.close()
        responses = null
    }
}
