package dev.renakoni.voicebox.core

import dev.renakoni.voicebox.bridge.ExecutionBackend

internal data class RuntimeSelection(val backend: ExecutionBackend, val npu: Boolean = false)

/** Worker-thread state for one installed bridge. Only successful probes are reused. */
internal class BackendAcceleration {
    private var gpu = false
    private var npu = false

    fun select(requested: ExecutionBackend, allowGpu: Boolean, allowNpu: Boolean,
        probeGpu: () -> Boolean, probeNpu: () -> Boolean): RuntimeSelection {
        if (requested == ExecutionBackend.CPU || !allowGpu) return RuntimeSelection(ExecutionBackend.CPU)
        gpu = gpu || probeGpu()
        if (!gpu) return RuntimeSelection(ExecutionBackend.CPU)
        if (allowNpu) npu = npu || probeNpu()
        return RuntimeSelection(ExecutionBackend.WEBGPU, allowNpu && npu)
    }

    fun known(requested: ExecutionBackend, allowGpu: Boolean, allowNpu: Boolean): RuntimeSelection? = when {
        requested == ExecutionBackend.CPU || !allowGpu -> RuntimeSelection(ExecutionBackend.CPU)
        !gpu || (allowNpu && !npu) -> null
        else -> RuntimeSelection(ExecutionBackend.WEBGPU, allowNpu)
    }

    fun failed(selection: RuntimeSelection) {
        if (selection.npu) npu = false else { gpu = false; npu = false }
    }
}
