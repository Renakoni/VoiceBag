package dev.renakoni.voicebox.core

import dev.renakoni.voicebox.bridge.ExecutionBackend.*
import org.junit.Assert.*
import org.junit.Test

class BackendAccelerationTest {
    private fun unexpected(): Boolean = throw AssertionError("Disabled path was probed")

    @Test fun cpuAndGlobalOffNeverProbeAccelerators() {
        val state = BackendAcceleration()
        assertEquals(RuntimeSelection(CPU), state.select(CPU, true, true, ::unexpected, ::unexpected))
        assertEquals(RuntimeSelection(CPU), state.select(WEBGPU, false, true, ::unexpected, ::unexpected))
    }

    @Test fun gpuOnlyNeverQueriesNpuEvenAfterSuccessfulNpuUse() {
        val state = BackendAcceleration()
        assertEquals(RuntimeSelection(WEBGPU), state.select(WEBGPU, true, false, { true }, ::unexpected))
        assertEquals(RuntimeSelection(WEBGPU, true), state.select(WEBGPU, true, true, ::unexpected, { true }))
        assertEquals(RuntimeSelection(WEBGPU), state.select(WEBGPU, true, false, ::unexpected, ::unexpected))
    }

    @Test fun gpuFailureFallsBackToCpuAndCanBeRetried() {
        val state = BackendAcceleration()
        assertEquals(RuntimeSelection(CPU), state.select(WEBGPU, true, true, { false }, ::unexpected))
        assertEquals(RuntimeSelection(WEBGPU, true), state.select(WEBGPU, true, true, { true }, { true }))
    }

    @Test fun npuFailurePreservesGpuAndCanBeRetried() {
        val state = BackendAcceleration()
        assertEquals(RuntimeSelection(WEBGPU), state.select(WEBGPU, true, true, { true }, { false }))
        assertEquals(RuntimeSelection(WEBGPU, true), state.select(WEBGPU, true, true, ::unexpected, { true }))
        assertEquals(RuntimeSelection(WEBGPU, true), state.select(WEBGPU, true, true, ::unexpected, ::unexpected))
    }

    @Test fun initializationFailureInvalidatesOnlyTheFailedAcceleration() {
        val state = BackendAcceleration()
        state.select(WEBGPU, true, true, { true }, { true })
        state.failed(RuntimeSelection(WEBGPU, true))
        assertEquals(RuntimeSelection(WEBGPU), state.known(WEBGPU, true, false))
        assertNull(state.known(WEBGPU, true, true))
        state.failed(RuntimeSelection(WEBGPU))
        assertNull(state.known(WEBGPU, true, false))
    }
}
