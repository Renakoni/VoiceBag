package dev.renakoni.voicebox.model.indextts

import android.content.Context
import android.os.SystemClock
import android.util.Log
import dev.renakoni.voicebox.bridge.*
import dev.renakoni.voicebox.core.MediaAudioDecoder
import dev.renakoni.voicebox.core.OutputStorage
import dev.renakoni.voicebox.core.WavFileWriter
import dev.renakoni.voicebox.core.i18n.UiText
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.UUID

internal class IndexRuntime(private val context: Context, private val directory: File, private val work: File,
    private val resources: IndexResources, override val backend: ExecutionBackend, allowNpu: Boolean,
    cpuThreads: Int, vocoderThreads: Int) : BackendRuntime {
    private val gpu = backend == ExecutionBackend.WEBGPU
    private val npu = gpu && allowNpu
    private val cores = Runtime.getRuntime().availableProcessors()
    private val threads = threadCount(cpuThreads, (cores + 1) / 2)
    private val decoderThreads = threadCount(vocoderThreads, cores - cores / 4)
    private var handle = 0L
    override var runtimeLabel = backend.label
        private set

    private fun threadCount(requested: Int, automatic: Int) =
        if (requested > 0) requested.coerceAtMost(cores) else automatic

    private fun prepareVoice(request: GenerationRequest, audio: File): File {
        val digest = MessageDigest.getInstance("SHA-256")
        audio.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                request.context.checkCancelled()
                val size = input.read(buffer)
                if (size < 0) break
                digest.update(buffer, 0, size)
            }
        }
        val cached = File(resources.cache, "${digest.digest().toHexString()}.voice.f32")
        if (cached.isFile) return cached
        if (!resources.hasEncoders) throw BackendFailure("INDEXTTS_CLONE_ENCODERS_REQUIRED",
            UiText("indextts_clone_encoders_required").resolve(context.resources))

        // Avoid loading the large reference encoder alongside GPT and the acoustic sessions.
        close()
        val wav = if (audio.extension.equals("wav", ignoreCase = true)) audio else {
            val pcm = requireNotNull(MediaAudioDecoder.decodeMonoPcm(audio)) { "Cannot decode reference audio." }
            File(work, "reference.wav").also { WavFileWriter.writeMonoPcm16(it, pcm.samples, pcm.sampleRate) }
        }
        check(resources.cache.mkdirs() || resources.cache.isDirectory)
        val pending = File.createTempFile("voice-", ".partial", resources.cache)
        try {
            IndexNative.extract(resources.weights.absolutePath, resources.encoders.absolutePath, wav.absolutePath,
                pending.absolutePath, threads)
            request.context.checkCancelled()
            Files.move(pending.toPath(), cached.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
        return cached
    }

    override fun generate(request: GenerationRequest, callbacks: BackendRuntimeCallbacks): GeneratedAudioFile {
        request.context.checkCancelled()
        require(request.auxiliaryReferenceAudioPaths.size <= 1 && request.synthesisText.isNotBlank())
        val language = requireNotNull(indexLanguage(request.language, request.synthesisText))
        val options = IndexSynthesisOptions(request.options)
        val emotionAudio = request.auxiliaryReferenceAudioPaths.singleOrNull()?.takeIf { options.emotionVector == null }
        val start = SystemClock.elapsedRealtimeNanos()
        callbacks.onStage(GenerationStage.INITIALIZING_BACKEND,
            UiText("prototype_stage_initializing_backend", "IndexTTS-2.5").resolve(context.resources))
        if (handle == 0L) IndexNative.load(directory, gpu)
        callbacks.onStage(GenerationStage.PREPARING_FEATURES, UiText("prototype_stage_preparing_features").resolve(context.resources))
        val voice = prepareVoice(request, File(request.referenceAudioPath))
        request.context.checkCancelled()
        val emotion = emotionAudio?.let { prepareVoice(request, File(it)) }
        request.context.checkCancelled()
        if (handle == 0L) {
            val cache = if (gpu) resources.graphCache(directory).absolutePath else ""
            val htp = npu && runCatching { resources.htp.load() }
                .onFailure { Log.w("IndexTTS", "Cannot load the shared Hexagon runtime", it) }.isSuccess
            handle = IndexNative.open(resources.weights.absolutePath, cache, threads, decoderThreads, gpu, htp)
            check(handle != 0L) { "Cannot open IndexTTS-2.5" }
        }
        val scratch = File(work, "indextts.wav")
        val generating = UiText("prototype_stage_running_inference").resolve(context.resources)
        callbacks.onStage(GenerationStage.RUNNING_INFERENCE, generating)
        val inferenceStart = SystemClock.elapsedRealtimeNanos()
        runtimeLabel = IndexNative.synthesize(handle, voice.absolutePath, request.synthesisText.toByteArray(), language,
            options.samplingSteps, options.durationFactor, options.cfgRate, options.intervalSilence, options.segmentTokens,
            options.maxMelTokens, options.repetitionPenalty, options.numBeams, options.lengthPenalty, options.doSample,
            options.temperature, options.topK, options.topP, options.seed, emotion?.absolutePath.orEmpty(),
            options.emotionWeight, options.emotionVector, options.randomEmotion,
            scratch.absolutePath, request.context.streamDirectory.orEmpty()) { done, total ->
            if (done < total) {
                callbacks.onStage(GenerationStage.INITIALIZING_BACKEND, "initializing_backend", null,
                    "NPU compiling $done/$total")
            } else {
                callbacks.onStage(GenerationStage.RUNNING_INFERENCE, generating)
            }
        }
        val seconds = (SystemClock.elapsedRealtimeNanos() - inferenceStart) / 1e9
        request.context.checkCancelled()
        val samples = ((scratch.length() - 44) / 2).toInt()
        check(samples > 0) { "IndexTTS-2.5 generated no samples." }
        callbacks.onStage(GenerationStage.WRITING_OUTPUT, UiText("prototype_stage_writing_output").resolve(context.resources))
        val output = File(OutputStorage(requireNotNull(context.getExternalFilesDir(null))).outputRoot(),
            "indextts-${UUID.randomUUID()}.wav")
        Files.move(scratch.toPath(), output.toPath())
        Log.i("IndexTTS", "runtime=$runtimeLabel steps=${options.samplingSteps} language=$language setup_ms=${(inferenceStart - start) / 1e6} " +
            "samples=$samples seconds=$seconds rtf=${seconds * SAMPLE_RATE / samples}")
        return GeneratedAudioFile(output, samples, SAMPLE_RATE, seconds)
    }

    override fun trimMemory() = close()

    override fun close() {
        if (handle != 0L) IndexNative.close(handle)
        handle = 0L
    }
}
