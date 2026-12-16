package dev.renakoni.voicebox.model.cosyvoice

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import dev.renakoni.voicebox.bridge.*
import dev.renakoni.voicebox.core.DeviceFacts
import dev.renakoni.voicebox.core.MediaAudioDecoder
import dev.renakoni.voicebox.core.OutputStorage
import dev.renakoni.voicebox.core.WavFileWriter
import dev.renakoni.voicebox.core.i18n.UiText
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.UUID

private const val RATE = 24000
private const val TAG = "CosyVoiceWorker"
private const val DIMENSITY_TAG = "VB-DIMENSITY"

internal class CosyRuntime(private val context: Context, private val directory: File, private val work: File,
    private val resources: CosyResources, private val example: ModelRef, private val execution: ExecutionBackend,
    private val allowNpu: Boolean, private val t2sThreads: Int, private val vocoderThreads: Int) : BackendRuntime {
    private var handle = 0L
    private var activeVoice: File? = null
    private val deviceFacts by lazy { DeviceFacts.read(context) }
    private val deviceProfileLogged = java.util.concurrent.atomic.AtomicBoolean(false)
    // OpenCL tuning caches are only valid for the same SoC, OS build and MNN configuration.
    private val flowCacheFile by lazy {
        val tuning = listOf("VOICEBOX_COSY_MNN_TYPE", "VOICEBOX_COSY_MNN_BACKUP", "VOICEBOX_COSY_MNN_MODE",
            "VOICEBOX_COSY_MNN_PRECISION", "VOICEBOX_COSY_MNN_POWER")
            .joinToString("|") { name -> "$name=${System.getenv(name).orEmpty()}" }
        val identity = listOf(deviceFacts.manufacturer, deviceFacts.soc, deviceFacts.hardware, deviceFacts.abi,
            Build.VERSION.SDK_INT.toString(), Build.FINGERPRINT, tuning).joinToString("|")
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
        val suffix = digest.take(6).joinToString("") { byte -> "%02x".format(byte) }
        File(resources.cache, "flow-opencl-$suffix.cache")
    }

    private fun logDeviceProfileOnce() {
        if (!deviceProfileLogged.compareAndSet(false, true)) return
        val facts = deviceFacts
        val vendor = when {
            facts.isMediaTek -> "MediaTek"
            facts.isQualcomm -> "Qualcomm"
            else -> facts.manufacturer
        }
        Log.i(DIMENSITY_TAG, "device vendor=$vendor soc=${facts.soc} hardware=${facts.hardware} " +
            "model=${facts.model} sdk=${Build.VERSION.SDK_INT} abi=${facts.abi}")
        val info = runCatching { CosyNative.openClInfo() }.getOrNull().orEmpty()
        if (info.isNotBlank() && info != "{}") Log.i(DIMENSITY_TAG, "opencl=$info")
    }
    private val htpConfiguration by lazy {
        resources.htp.configuration()?.also { CosyNative.configureHtp(it.backend) }
    }
    private val openClAvailable by lazy {
        try {
            CosyNative.loadOpenCl(directory)
            true
        } catch (error: IllegalStateException) {
            Log.w(TAG, "Cannot initialize OpenCL. Using CPU synthesis.", error)
            Log.w(DIMENSITY_TAG, "OpenCL backend unavailable: ${error.message}")
            false
        }
    }
    private val failedModes = mutableSetOf<Mode>()
    override var backend = execution
        private set
    override var runtimeLabel = execution.label
        private set

    private enum class Mode(val nativeId: String, val label: String) {
        GPU("opencl", "CPU + OpenCL"),
        HTP("htp", "CPU + OpenCL + Hexagon"),
        STREAM_GPU("stream-gpu", "CPU + OpenCL"),
        CPU("stream-cpu", "CPU"),
    }

    private fun open() {
        if (handle != 0L) return
        val processors = Runtime.getRuntime().availableProcessors()
        val threads = (if (t2sThreads > 0) t2sThreads else 4).coerceAtMost(processors)
        val ortThreads = (if (vocoderThreads > 0) vocoderThreads else 6).coerceAtMost(processors)
        Log.i(DIMENSITY_TAG, "open threads=$threads ortThreads=$ortThreads processors=$processors")
        handle = CosyNative.open(resources.weights.absolutePath, flowCacheFile.absolutePath, threads, ortThreads)
        check(handle != 0L) { "Cannot open CosyVoice" }
    }

    private fun useVoice(voice: File) {
        if (voice != activeVoice) {
            CosyNative.setVoice(handle, voice.absolutePath)
            activeVoice = voice
        }
    }

    private fun prepareVoice(request: GenerationRequest, onExtract: () -> Unit) {
        if (request.characterModel.ref == example) {
            open()
            useVoice(resources.prompt)
            return
        }
        val audio = File(request.referenceAudioPath)
        val text = request.referenceText.trim()
        require(audio.isFile && text.isNotEmpty() && '\u0000' !in text) { "CosyVoice requires reference audio and its transcript" }
        val digest = MessageDigest.getInstance("SHA-256")
        val audioDigest = audio.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                request.context.checkCancelled()
                val size = input.read(buffer)
                if (size < 0) break
                digest.update(buffer, 0, size)
            }
            digest.digest()
        }
        digest.update(audioDigest)
        val cached = File(resources.cache, "${digest.digest(text.toByteArray()).toHexString()}.gguf")
        if (cached.isFile) {
            open()
            try {
                useVoice(cached)
                return
            } catch (error: IllegalStateException) {
                request.context.checkCancelled()
                if (!cached.delete()) throw error
                Log.w(TAG, "Could not load cached reference features. Extracting them again.", error)
            }
        }
        onExtract()
        // Release the synthesis weights before the CPU reference encoders allocate their ONNX sessions.
        close()
        val wav = if (audio.extension.equals("wav", ignoreCase = true)) audio else {
            val pcm = requireNotNull(MediaAudioDecoder.decodeMonoPcm(audio)) { "Cannot decode CosyVoice reference audio" }
            File(work, "reference.wav").also { WavFileWriter.writeMonoPcm16(it, pcm.samples, pcm.sampleRate) }
        }
        val pending = File.createTempFile("prompt-", ".partial", work)
        try {
            CosyNative.extract(resources.encoders.absolutePath, wav.absolutePath, text.toByteArray(), pending.absolutePath)
            request.context.checkCancelled()
            Files.move(pending.toPath(), cached.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
        open()
        useVoice(cached)
    }

    override fun generate(request: GenerationRequest, callbacks: BackendRuntimeCallbacks): GeneratedAudioFile {
        request.context.checkCancelled()
        logDeviceProfileOnce()
        require(request.auxiliaryReferenceAudioPaths.isEmpty() && request.synthesisText.isNotBlank())
        if (!resources.hasEncoders) {
            throw BackendFailure("COSYVOICE_CLONE_ENCODERS_REQUIRED", UiText("cosyvoice_clone_encoders_required").resolve(context.resources))
        }
        val stream = request.context.streamDirectory?.let(::File)
        val options = CosySynthesisOptions(request.options)
        val speed = if (stream == null) options.speed else 1f
        val start = SystemClock.elapsedRealtimeNanos()
        callbacks.onStage(GenerationStage.INITIALIZING_BACKEND,
            UiText("prototype_stage_initializing_backend", "CosyVoice").resolve(context.resources))
        CosyNative.load(directory)
        check(resources.cache.mkdirs() || resources.cache.isDirectory)
        prepareVoice(request) {
            callbacks.onStage(GenerationStage.PREPARING_FEATURES, UiText("saving_reference").resolve(context.resources))
        }
        // QNN/HTP only exists on Qualcomm; MediaTek Dimensity devices skip the
        // failing HTP probe entirely and use the OpenCL (Mali) or CPU path.
        val htpAvailable = allowNpu && resources.htp.available()
        val modes = when {
            execution == ExecutionBackend.CPU || !openClAvailable -> listOf(Mode.CPU)
            stream != null -> listOf(Mode.STREAM_GPU, Mode.CPU)
            htpAvailable -> listOf(Mode.HTP, Mode.GPU, Mode.CPU)
            else -> listOf(Mode.GPU, Mode.CPU)
        }
        Log.i(DIMENSITY_TAG, "modes=${modes.joinToString(",") { it.nativeId }} npuRequested=$allowNpu htpAvailable=$htpAvailable")
        val scratch = File(work, "cosyvoice.wav")
        val text = request.synthesisText.toByteArray()
        val instruction = options.instruction.toByteArray()
        for (mode in modes) {
            request.context.checkCancelled()
            if (mode in failedModes) continue
            var chunks = 0
            var samples = 0
            var firstPcmMs = 0.0
            var prepared = false
            val seconds = try {
                val htp = if (mode == Mode.HTP) {
                    checkNotNull(htpConfiguration) { "CosyVoice NPU resources are unavailable" }
                } else null
                CosyNative.prepare(handle, mode.nativeId, htp?.source?.absolutePath, htp?.backend?.absolutePath,
                    htp?.cache?.absolutePath)
                prepared = true
                request.context.checkCancelled()
                backend = if (mode == Mode.CPU) ExecutionBackend.CPU else ExecutionBackend.WEBGPU
                runtimeLabel = mode.label
                callbacks.onStage(GenerationStage.RUNNING_INFERENCE,
                    UiText("cosyvoice_generating", runtimeLabel).resolve(context.resources))
                RandomAccessFile(scratch, "rw").use { file ->
                    file.setLength(0)
                    file.seek(44)
                    val elapsed = CosyNative.synthesize(handle, text, instruction,
                        speed, options.seed, options.topK, options.topP) { pcm ->
                        if (request.context.cancellationReason != null) return@synthesize false
                        if (chunks == 0) firstPcmMs = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
                        if (stream != null) {
                            val pending = File(stream, "fragment.tmp")
                            pending.writeBytes(WavFileWriter.toPcm16LeBytes(pcm))
                            Files.move(pending.toPath(), File(stream, "$chunks.pcm").toPath(), ATOMIC_MOVE)
                        }
                        val data = ByteBuffer.allocate(4 * pcm.size).order(LITTLE_ENDIAN)
                        data.asFloatBuffer().put(pcm)
                        file.write(data.array())
                        chunks++
                        samples += pcm.size
                        true
                    }
                    request.context.checkCancelled()
                    check(samples > 0 && elapsed > 0) { "CosyVoice did not produce audio" }
                    val header = ByteBuffer.allocate(44).order(LITTLE_ENDIAN)
                        .put("RIFF".toByteArray()).putInt(36 + samples * 4).put("WAVEfmt ".toByteArray())
                        .putInt(16).putShort(3).putShort(1).putInt(RATE).putInt(4 * RATE).putShort(4).putShort(32)
                        .put("data".toByteArray()).putInt(samples * 4)
                    file.seek(0)
                    file.write(header.array())
                    elapsed
                }
            } catch (error: IllegalStateException) {
                request.context.checkCancelled()
                if (mode == Mode.CPU || (stream != null && chunks != 0)) throw error
                if (!prepared) failedModes += mode
                Log.w(TAG, "${mode.label} failed before playback. Trying the next synthesis mode.", error)
                Log.w(DIMENSITY_TAG, "mode=${mode.nativeId} failed: ${error.message}")
                continue
            }
            callbacks.onStage(GenerationStage.WRITING_OUTPUT, UiText("prototype_stage_writing_output").resolve(context.resources))
            val output = File(OutputStorage(requireNotNull(context.getExternalFilesDir(null))).outputRoot(),
                "cosyvoice-${UUID.randomUUID()}.wav")
            Files.move(scratch.toPath(), output.toPath())
            Log.i(TAG, "mode=${mode.nativeId} first_pcm_ms=$firstPcmMs chunks=$chunks samples=$samples wav=${output.absolutePath}")
            return GeneratedAudioFile(output, samples, RATE, seconds)
        }
        error("No CosyVoice synthesis mode completed")
    }

    override fun trimMemory() = close()

    override fun close() {
        if (handle != 0L) CosyNative.close(handle)
        handle = 0L
        activeVoice = null
    }
}
