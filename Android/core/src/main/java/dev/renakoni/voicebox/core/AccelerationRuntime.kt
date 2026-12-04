package dev.renakoni.voicebox.core

import dev.renakoni.voicebox.bridge.*
import java.util.concurrent.CancellationException

/** Retry initialization in a fresh worker. Never restart inference after it has begun. */
internal class AccelerationRuntime(private var selection: RuntimeSelection,
    private val open: (RuntimeSelection) -> BackendRuntime,
    private val failed: (RuntimeSelection, Exception) -> Unit,
) : BackendRuntime {
    private var delegate = open(selection)
    override val backend get() = delegate.backend
    override val runtimeLabel get() = delegate.runtimeLabel

    override fun generate(request: GenerationRequest, callbacks: BackendRuntimeCallbacks): GeneratedAudioFile {
        while (true) {
            var inferenceStarted = false
            try {
                request.context.checkCancelled()
                return delegate.generate(request, object : BackendRuntimeCallbacks {
                    override fun onStage(stage: GenerationStage, message: String, progressPercent: Int?, progressLabel: String?) {
                        if (stage == GenerationStage.RUNNING_INFERENCE) inferenceStarted = true
                        callbacks.onStage(stage, message, progressPercent, progressLabel)
                    }
                })
            } catch (error: Exception) {
                request.context.checkCancelled()
                val reportedFailure = error is BackendFailure && error.code != WorkerProtocol.GENERIC_FAILURE
                if (reportedFailure || error is CancellationException || inferenceStarted ||
                    selection.backend == ExecutionBackend.CPU) throw error
                if (!selection.npu && ExecutionBackend.CPU !in request.characterModel.executionModes) throw error
                failed(selection, error)
                delegate.close()
                selection = if (selection.npu) RuntimeSelection(ExecutionBackend.WEBGPU) else RuntimeSelection(ExecutionBackend.CPU)
                delegate = open(selection)
            }
        }
    }

    override fun warmup(request: GenerationRequest) = delegate.warmup(request)
    override fun trimMemory() = delegate.trimMemory()
    override fun close() = delegate.close()
}
