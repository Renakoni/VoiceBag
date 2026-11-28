package dev.renakoni.voicebox.core

import dev.renakoni.voicebox.bridge.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.CancellationException

class AccelerationRuntimeTest {
    private val request = GenerationRequest(CharacterModel(ModelRef("test", "test", "test"), "test", "test"),
        "en", synthesisText = "test", referenceAudioPath = "", referenceText = "")
    private val audio = GeneratedAudioFile(File("test.wav"), 10, 24000)
    private val callbacks = object : BackendRuntimeCallbacks {
        override fun onStage(stage: GenerationStage, message: String, progressPercent: Int?, progressLabel: String?) = Unit
    }
    private fun engine(selection: RuntimeSelection, close: () -> Unit = {},
        generate: (GenerationRequest, BackendRuntimeCallbacks) -> GeneratedAudioFile) = object : BackendRuntime {
        override val backend = selection.backend
        override val runtimeLabel = if (selection.npu) "NPU" else backend.name
        override fun generate(request: GenerationRequest, callbacks: BackendRuntimeCallbacks) = generate(request, callbacks)
        override fun close() = close.invoke()
    }

    @Test fun failedInitializationTriesGpuThenCpuInFreshWorkers() {
        val opened = mutableListOf<RuntimeSelection>()
        var closed = 0
        val failed = mutableListOf<RuntimeSelection>()
        val runtime = AccelerationRuntime(RuntimeSelection(ExecutionBackend.WEBGPU, true), { selection ->
            opened += selection
            engine(selection, { closed++ }) { _, _ ->
                if (selection.backend != ExecutionBackend.CPU) error("driver initialization failed")
                audio
            }
        }, { selection, _ -> failed += selection })
        assertEquals(audio, runtime.generate(request, callbacks))
        assertEquals(listOf(RuntimeSelection(ExecutionBackend.WEBGPU, true), RuntimeSelection(ExecutionBackend.WEBGPU),
            RuntimeSelection(ExecutionBackend.CPU)), opened)
        assertEquals(2, failed.size)
        assertEquals(2, closed)
        assertEquals(ExecutionBackend.CPU, runtime.backend)
        assertEquals("CPU", runtime.runtimeLabel)
        runtime.close()
        assertEquals(3, closed)
    }

    @Test fun failureAfterInferenceStartsIsNotReplayed() {
        var opened = 0
        val runtime = AccelerationRuntime(RuntimeSelection(ExecutionBackend.WEBGPU, true), { selection ->
            opened++
            engine(selection) { _, events ->
                events.onStage(GenerationStage.RUNNING_INFERENCE, "running")
                error("inference failed")
            }
        }, { _, _ -> throw AssertionError("Must not retry after inference starts") })
        assertThrows(IllegalStateException::class.java) { runtime.generate(request, callbacks) }
        assertEquals(1, opened)
    }

    @Test fun cancellationNeverTriggersFallback() {
        val runtime = AccelerationRuntime(RuntimeSelection(ExecutionBackend.WEBGPU, true), { selection ->
            engine(selection) { _, _ -> throw CancellationException() }
        }, { _, _ -> throw AssertionError("Cancellation is not an accelerator failure") })
        assertThrows(CancellationException::class.java) { runtime.generate(request, callbacks) }
    }

    @Test fun gpuOnlyFallbackNeverAttemptsNpu() {
        val opened = mutableListOf<RuntimeSelection>()
        val runtime = AccelerationRuntime(RuntimeSelection(ExecutionBackend.WEBGPU), { selection ->
            opened += selection
            engine(selection) { _, _ ->
                if (selection.backend == ExecutionBackend.WEBGPU) error("driver initialization failed")
                audio
            }
        }, { _, _ -> })
        runtime.generate(request, callbacks)
        assertEquals(listOf(RuntimeSelection(ExecutionBackend.WEBGPU), RuntimeSelection(ExecutionBackend.CPU)), opened)
    }

    @Test fun cancelledContextPreventsRetryOfWorkerFailure() {
        val runtime = AccelerationRuntime(RuntimeSelection(ExecutionBackend.WEBGPU, true), { selection ->
            engine(selection) { request, _ ->
                request.context.cancel("SETTINGS_CHANGED")
                error("worker disconnected")
            }
        }, { _, _ -> throw AssertionError("Cancelled work must not restart on another device") })
        assertThrows(GenerationCancelledException::class.java) { runtime.generate(request, callbacks) }
    }

    @Test fun cpuFailureStopsTheFallbackChain() {
        val opened = mutableListOf<RuntimeSelection>()
        val runtime = AccelerationRuntime(RuntimeSelection(ExecutionBackend.WEBGPU), { selection ->
            opened += selection
            engine(selection) { _, _ -> error("initialization failed") }
        }, { _, _ -> })
        assertThrows(IllegalStateException::class.java) { runtime.generate(request, callbacks) }
        assertEquals(listOf(RuntimeSelection(ExecutionBackend.WEBGPU), RuntimeSelection(ExecutionBackend.CPU)), opened)
    }
}
