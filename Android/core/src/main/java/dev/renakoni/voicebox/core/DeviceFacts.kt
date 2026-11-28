package dev.renakoni.voicebox.core

import android.content.Context
import android.os.Build
import java.io.File

/** Platform facts for the running process, including APKs running under ABI translation. */
data class DeviceFacts(val manufacturer: String, val soc: String, val hardware: String, val model: String,
    val fingerprint: String, val abi: String) {
    companion object {
        @JvmStatic private external fun queryHexagonArch(): Int

        // Kept for installed Qwen bridges. Only their NPU path requests the DSP ISA.
        val hexagonArch: Int by lazy {
            try {
                System.loadLibrary("voicebox_device_npu")
                queryHexagonArch()
            } catch (error: LinkageError) {
                android.util.Log.w("VoiceBoxProbe", "Could not query Hexagon architecture", error)
                -1
            }
        }

        fun read(context: Context): DeviceFacts {
            val abi = when (File(context.applicationInfo.nativeLibraryDir).name) {
                "arm64" -> "arm64-v8a"
                "x86_64" -> "x86_64"
                else -> Build.SUPPORTED_ABIS.first()
            }
            return DeviceFacts(if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER else Build.HARDWARE,
                if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.BOARD,
                Build.HARDWARE, Build.MODEL, Build.FINGERPRINT, abi)
        }
    }
}
