package dev.renakoni.voicebox.model.gptsovits.checkpoint

import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.core.i18n.requireUi
import dev.renakoni.voicebox.core.i18n.errorUi
import dev.renakoni.voicebox.model.gptsovits.checkpoint.lora.CfmLora

import android.content.Context
import android.net.Uri
import java.io.File

/** Read only the header and, for unmarked community checkpoints, tensor metadata. */
object CheckpointPreview {
    fun read(context: Context, uri: Uri): String? {
        val prefix = context.contentResolver.openInputStream(uri)?.use { input ->
            val bytes = ByteArray(8192)
            var size = 0
            while (size < bytes.size) {
                val count = input.read(bytes, size, bytes.size - size)
                if (count < 0) break
                size += count
            }
            bytes.copyOf(size)
        }
            ?: errorUi(UiText("checkpoint_read_failed"))
        identifyHeader(prefix)?.let { return it }
        // Some document providers expose a pipe. In that case defer recognition to
        // import rather than copying an entire checkpoint just to render a label.
        return runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                TorchCheckpoint(File("/proc/self/fd/${descriptor.fd}")).use { checkpoint ->
                    val config = (checkpoint.root["config"] as? Map<*, *>)?.get("model") as? Map<*, *>
                    when {
                        CfmLora.present(checkpoint) -> when (config?.get("version")) {
                            "v4" -> "v4-lora"
                            "v5turbo" -> "v5turbo-lora"
                            else -> "lora"
                        }
                        config != null && checkpoint.isV4Checkpoint(config) -> "v4"
                        checkpoint.hasCfmStepEmbedding() -> "v5dev"
                        checkpoint.weights.containsKey("cfm.estimator.proj_out.weight") ->
                            if (config?.get("version") == "v5turbo") "v5turbo" else "v5"
                        config?.get("gin_channels") == 1024L && config["upsample_initial_channel"] == 512L -> "v2Pro"
                        config?.get("gin_channels") == 1024L && config["upsample_initial_channel"] == 768L -> "v2ProPlus"
                        else -> null
                    }
                }
            }
        }.getOrNull()
    }

    internal fun identifyHeader(prefix: ByteArray): String? {
        requireUi(prefix.size >= 4 && prefix[2] == 3.toByte() && prefix[3] == 4.toByte()) {
            UiText("checkpoint_complete_required")
        }
        return when (prefix.copyOfRange(0, 2).toString(Charsets.US_ASCII)) {
            "04" -> "v4-lora"
            "05" -> "v2Pro"
            "06" -> "v2ProPlus"
            "07" -> "lora"
            "08" -> "v5turbo-lora"
            "PK" -> null
            else -> "unsupported"
        }
    }
}
