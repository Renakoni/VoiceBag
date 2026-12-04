package dev.renakoni.voicebox.model.omnivoice

import android.content.Context
import android.content.res.Resources
import android.os.SystemClock
import android.util.Log
import dev.renakoni.voicebox.bridge.*
import dev.renakoni.voicebox.core.MediaAudioDecoder
import dev.renakoni.voicebox.core.OutputStorage
import dev.renakoni.voicebox.core.WavFileWriter
import dev.renakoni.voicebox.core.i18n.UiText
import java.io.File
import java.util.UUID

internal class OmniRuntime(private val context: Context, private val directory: File, private val work: File,
    private val resources: OmniResources, allowNpu: Boolean) : BackendRuntime {
    override val backend = ExecutionBackend.WEBGPU
    override var runtimeLabel = backend.label
        private set
    private val htp by lazy { if (allowNpu) resources.htp() else null }
    private var htpFailed = false
    private var engine: Synth? = null

    override fun generate(request: GenerationRequest, callbacks: BackendRuntimeCallbacks): GeneratedAudioFile {
        val start = SystemClock.elapsedRealtimeNanos()
        request.context.checkCancelled()
        val options = try {
            OmniSynthesisOptions(request.options)
        } catch (error: IllegalArgumentException) {
            throw BackendFailure("OMNIVOICE_INVALID_REQUEST", error.message.orEmpty())
        }
        if (request.referenceAudioPath.isBlank() || request.referenceText.isBlank()) {
            throw BackendFailure("OMNIVOICE_INVALID_REQUEST", UiText("reference_required").resolve(context.resources))
        }
        require(request.auxiliaryReferenceAudioPaths.isEmpty())
        if (resources.encoders.missing.isNotEmpty()) {
            throw BackendFailure("OMNIVOICE_ENCODERS_REQUIRED", UiText("omnivoice_encoders_required").resolve(context.resources))
        }
        callbacks.onStage(GenerationStage.INITIALIZING_BACKEND,
            UiText("prototype_stage_initializing_backend", "OmniVoice").resolve(context.resources))
        val synth = engine ?: try {
            Synth(resources.weights.directory, resources.encoders.directory, resources.shared, directory).also { engine = it }
        } catch (error: LinkageError) {
            throw BackendFailure("OMNIVOICE_GPU_UNAVAILABLE", error.message.orEmpty())
        }
        val reference = File(request.referenceAudioPath)
        val wav = if (reference.extension.equals("wav", ignoreCase = true)) reference else {
            val audio = requireNotNull(MediaAudioDecoder.decodeMonoPcm(reference)) { "Cannot decode the reference audio" }
            File(work, "reference.wav").also { WavFileWriter.writeMonoPcm16(it, audio.samples, audio.sampleRate) }
        }
        try {
            synth.reference(wav, request.referenceText)
        } catch (error: IllegalArgumentException) {
            throw BackendFailure("OMNIVOICE_INVALID_REQUEST", error.message.orEmpty())
        }
        val language = request.language.takeUnless { it.isBlank() || it == "auto" } ?: "None"
        fun generateWith(accelerator: OmniHtp?): Synth.Output =
            synth.synthesize(request.synthesisText, language, 42, options, accelerator, request.context::checkCancelled) { part, count ->
                runtimeLabel = if (accelerator != null) "CPU + GPU + HTP" else backend.label
                callbacks.onStage(GenerationStage.RUNNING_INFERENCE,
                    UiText("prototype_stage_running_inference").resolve(context.resources),
                    progressPercent = (part * 100 / count).takeIf { count > 1 },
                    progressLabel = if (count > 1) "${part + 1}/$count" else null)
            }
        val result = try {
            val accelerator = htp.takeUnless { htpFailed }
            try {
                generateWith(accelerator)
            } catch (error: Synth.HtpFailure) {
                request.context.checkCancelled()
                htpFailed = true
                Log.w("OmniVoiceWorker", "HTP graph failed. Retrying on QNN GPU.", error)
                generateWith(null)
            }
        } catch (error: Synth.GpuFailure) {
            throw BackendFailure("OMNIVOICE_GPU_UNAVAILABLE", error.message.orEmpty())
        } catch (_: Synth.SplitFailure) {
            val message = try {
                UiText("omnivoice_split_failed").resolve(context.resources)
            } catch (_: Resources.NotFoundException) {
                "OmniVoice could not split this text. Shorten the text or reference audio, or adjust the target duration."
            }
            throw BackendFailure("OMNIVOICE_INVALID_REQUEST", message)
        } catch (error: IllegalArgumentException) {
            throw BackendFailure("OMNIVOICE_INVALID_REQUEST", error.message.orEmpty())
        }
        val seconds = (SystemClock.elapsedRealtimeNanos() - start) / 1e9
        request.context.checkCancelled()
        val output = File(OutputStorage(requireNotNull(context.getExternalFilesDir(null))).outputRoot(),
            "omnivoice-${UUID.randomUUID()}.wav")
        Synth.wav(output, result.pcm)
        val samples = result.pcm.size / 2
        val route = if (runtimeLabel == backend.label) "gpu" else "htp"
        Log.i("OmniVoiceWorker", "route=$route clone=true steps=${options.steps} samples=$samples seconds=$seconds " +
            "bucket=${result.bucket} parts=${result.parts}")
        return GeneratedAudioFile(output, samples, 24000, seconds)
    }

    override fun trimMemory() = close()
    override fun close() {
        engine?.close()
        engine = null
    }
}
