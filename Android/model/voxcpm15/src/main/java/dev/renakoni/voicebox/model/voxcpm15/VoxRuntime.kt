package dev.renakoni.voicebox.model.voxcpm15

import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import dev.renakoni.voicebox.bridge.*
import dev.renakoni.voicebox.core.MediaAudioDecoder
import dev.renakoni.voicebox.core.OutputStorage
import dev.renakoni.voicebox.core.WavFileWriter
import dev.renakoni.voicebox.core.deleteFileTree
import dev.renakoni.voicebox.core.i18n.LocalizedFailure
import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.core.i18n.requireUi
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

internal object VoxNative {
    fun load(directory: File) {
        System.load(File(directory, "libvox_cpu_features.so").absolutePath)
        val kernels = if (hasFastKernels()) File(directory, "int8mm") else directory
        System.load(File(kernels, "libvoicebox_voxcpm15.so").absolutePath)
    }

    private external fun hasFastKernels(): Boolean
    external fun probeGpu(source: String): Boolean
    external fun probeHtp(libraries: String, graph: String): Boolean
    external fun serve(models: String, libraries: String, work: String, route: String, cache: String,
        schedules: String, commandFd: Int, reportFd: Int)
}

internal class VoxRuntime(private val context: Context, private val directory: File, private val work: File,
    private val resources: VoxResources,
    override val backend: ExecutionBackend, private val htp: Boolean) : BackendRuntime {
    private val route = if (htp) "htp" else if (backend == ExecutionBackend.WEBGPU) "opencl" else "cpu"
    override val runtimeLabel = when (route) {
        "htp" -> "CPU + OpenCL + HTP"
        "opencl" -> "CPU + OpenCL"
        else -> "CPU"
    }
    private var engine: Thread? = null
    private var commands: BufferedWriter? = null
    private var responses: BufferedReader? = null
    private data class Prompt(val file: File, val transcript: String)
    private data class Recording(val file: File, val size: Long, val modified: Long)
    private var activePrompt: Prompt? = null
    private var recentRecording: Recording? = null

    private fun contextCache(qnn: File): File {
        val cache = File(context.codeCacheDir, "voxcpm15").also { it.mkdirs() }
        val identity = File(cache, "device-build")
        val build = buildString {
            appendLine(Build.FINGERPRINT)
            val source = File(resources.root, "htp/velocity.onnx")
            (listOf(source) + resources.qnnLibraries.sorted().map { File(qnn, it) }).forEach {
                appendLine("${it.name}:${it.length()}:${it.lastModified()}")
            }
        }
        val graph = File(cache, "velocity.onnx")
        if (!identity.isFile || identity.readText() != build) {
            Files.deleteIfExists(graph.toPath())
            // Older bridges kept a compiled graph for every installation slot.
            cache.listFiles(File::isDirectory).orEmpty().forEach(::deleteFileTree)
            identity.writeText(build)
        }
        return graph
    }

    private fun open() {
        if (engine?.isAlive == true) return
        close()
        VoxNative.load(directory)
        val qnn = if (htp) checkNotNull(resources.qnn) { "Missing VoxCPM HTP resources" } else null
        val cache = qnn?.let(::contextCache)?.absolutePath.orEmpty()
        val command = ParcelFileDescriptor.createPipe()
        val report = ParcelFileDescriptor.createPipe()
        commands = ParcelFileDescriptor.AutoCloseOutputStream(command[1]).bufferedWriter()
        responses = ParcelFileDescriptor.AutoCloseInputStream(report[0]).bufferedReader()
        engine = Thread({
            command[0].use { input ->
                report[1].use { output ->
                    VoxNative.serve(resources.root.absolutePath, qnn?.absolutePath.orEmpty(), work.absolutePath, route,
                        cache, File(directory, "assets/steps").absolutePath, input.fd, output.fd)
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
        if (line == "ERROR Request exceeds model context") {
            close()
            throw generationLimit()
        }
        if (line.startsWith("ERROR ")) throw IOException(line.removePrefix("ERROR "))
        if (!line.startsWith(prefix)) throw IOException("Unexpected VoxCPM report: $line")
        return line
    }

    private fun generationLimit(): BackendFailure {
        val warning = UiText("voxcpm_generation_limit")
        val message = try { warning.resolve(context.resources) } catch (_: Resources.NotFoundException) {
            return BackendFailure("VOXCPM_GENERATION_LIMIT", "VoxCPM could not finish this text. Split it into shorter passages and try again.")
        }
        return object : BackendFailure("VOXCPM_GENERATION_LIMIT", message), LocalizedFailure {
            override val text = warning
        }
    }

    override fun warmup(request: GenerationRequest) {
        request.context.checkCancelled()
        open()
    }

    private fun command(value: String) {
        checkNotNull(commands).apply { write(value); newLine(); flush() }
    }

    private fun selectPrompt(request: GenerationRequest) {
        val transcript = request.referenceText.trim()
        val prompt = if (request.referenceAudioPath.isBlank()) {
            val official = resources.voiceDirectory
            Prompt(File(official, "prompt.f32"), File(official, "prompt_text.txt").readText().trim())
        } else {
            val file = File(request.referenceAudioPath).canonicalFile
            val recording = Recording(file, file.length(), file.lastModified())
            val encoded = encodeReference(recording, request.context)
            Prompt(encoded, transcript)
        }
        if (activePrompt == prompt) return
        prompt.file.copyTo(File(work, "prompt.f32"), overwrite = true)
        File(work, "prompt_text.txt").writeText(prompt.transcript)
        command("prompt")
        readReport("PROMPT")
        activePrompt = prompt
    }

    private fun encodeReference(recording: Recording, context: GenerationContext): File {
        val encoded = File(work, "encoded-prompt.f32")
        val studioReferences = File(this.context.filesDir, "studio_references").canonicalFile
        val cache = recording.file.takeIf { it.parentFile == studioReferences && it.nameWithoutExtension.matches(Regex("[0-9a-f-]{36}")) }
            ?.let { File(this.context.cacheDir, "voxcpm15-voices/${it.name}-${recording.size}-${recording.modified}.f32") }
        if (cache?.isFile == true) return cache
        if (cache == null && recentRecording == recording && encoded.isFile) return encoded

        val reference = File(work, "reference.wav")
        try {
            if (recording.file.extension.equals("wav", ignoreCase = true)) {
                recording.file.copyTo(reference, overwrite = true)
            } else {
                val audio = requireNotNull(MediaAudioDecoder.decodeMonoPcm(recording.file)) { "Cannot decode reference audio" }
                WavFileWriter.writeMonoPcm16(reference, audio.samples, audio.sampleRate)
            }
            context.checkCancelled()
            command("enroll")
            readReport("ENROLLED")
            context.checkCancelled()
        } finally {
            reference.delete()
        }
        recentRecording = recording
        // The scratch filename is reused for arbitrary API references.
        activePrompt = null
        if (cache == null) return encoded
        cache.parentFile!!.mkdirs()
        Files.move(encoded.toPath(), cache.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return cache
    }

    override fun generate(request: GenerationRequest, callbacks: BackendRuntimeCallbacks): GeneratedAudioFile {
        request.context.checkCancelled()
        val options = VoxSynthesisOptions(request.options)
        require(request.synthesisText.isNotBlank())
        require(request.auxiliaryReferenceAudioPaths.isEmpty())
        requireUi(request.referenceAudioPath.isBlank() == request.referenceText.isBlank()) { UiText("reference_required") }
        requireUi(request.referenceAudioPath.isBlank() || File(request.referenceAudioPath).isFile) { UiText("reference_file_invalid") }
        callbacks.onStage(GenerationStage.INITIALIZING_BACKEND,
            UiText("prototype_stage_initializing_backend", runtimeLabel).resolve(context.resources))
        open()
        File(work, "text.txt").writeText(request.synthesisText.trim())
        callbacks.onStage(GenerationStage.RUNNING_INFERENCE, UiText("stage_generating").resolve(context.resources))
        selectPrompt(request)
        val stream = request.context.streamDirectory
        val parameters = "${options.samplingSteps} ${options.cfgValue}"
        command(if (stream == null) "offline $parameters" else "stream $parameters $stream")
        val report = readReport("{\"trial\"")
        readReport("DONE")
        request.context.checkCancelled()
        val metrics = JSONObject(report)
        Log.i("VoxCPM", "$runtimeLabel ${if (stream == null) "offline" else "stream"} $report")
        val wav = File(work, "speech.wav")
        if (!metrics.getBoolean("stopped")) {
            wav.delete()
            throw generationLimit()
        }
        val samples = metrics.getInt("samples")
        check(samples > 0)
        val outputRoot = OutputStorage(requireNotNull(context.getExternalFilesDir(null))).outputRoot()
        val output = File(outputRoot, "voxcpm15-${UUID.randomUUID()}.wav")
        Files.move(wav.toPath(), output.toPath())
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
        activePrompt = null
        recentRecording = null
    }
}
