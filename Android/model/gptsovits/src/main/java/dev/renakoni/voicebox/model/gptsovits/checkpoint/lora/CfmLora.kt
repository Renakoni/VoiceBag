package dev.renakoni.voicebox.model.gptsovits.checkpoint.lora

import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.core.i18n.requireUi
import dev.renakoni.voicebox.core.i18n.errorUi
import dev.renakoni.voicebox.model.gptsovits.checkpoint.TensorWriter
import dev.renakoni.voicebox.model.gptsovits.checkpoint.TorchCheckpoint
import dev.renakoni.voicebox.model.gptsovits.checkpoint.TorchTensor
import java.io.OutputStream

/** Upstream uses alpha = rank and adapts only CFM attention projections. */
internal class CfmLora(private val character: TorchCheckpoint, private val base: TorchCheckpoint) {
    private val overrides = linkedMapOf<String, String>()
    private val adapters = linkedMapOf<String, Pair<TorchTensor, TorchTensor>>()

    init {
        val rank = character.root["lora_rank"] as? Long
        requireUi(rank != null && rank in 1..1024) { UiText("lora_structure_unsupported") }
        val keys = character.weights.keys.filterIsInstance<String>()
        val adapterKey = Regex("cfm\\.base_model\\.model\\.(estimator\\.transformer_blocks\\.\\d+\\.attn\\.(?:to_q|to_k|to_v|to_out\\.0))\\.lora_([AB])\\.default\\.weight")
        for (key in keys) {
            if (".lora_" in key) {
                val match = adapterKey.matchEntire(key) ?: errorUi(UiText("lora_structure_unsupported"))
                if (match.groupValues[2] != "A") continue
                val a = character.tensor(key)
                val b = character.tensor(key.replace(".lora_A.", ".lora_B."))
                requireUi(a.shape.size == 2 && b.shape.size == 2 && a.shape[0] == rank && b.shape[1] == rank) {
                    UiText("lora_structure_unsupported")
                }
                adapters["cfm.${match.groupValues[1]}.weight"] = a to b
            } else {
                val normalized = normalize(key).replace(".base_layer.", ".")
                requireUi(overrides.put(normalized, key) == null) { UiText("lora_structure_unsupported") }
            }
        }
        requireUi(adapters.isNotEmpty() && keys.count { ".lora_" in it } == adapters.size * 2) {
            UiText("lora_structure_unsupported")
        }
    }

    fun validateTargets(keys: Set<String>) {
        requireUi(keys.containsAll(adapters.keys)) { UiText("lora_structure_unsupported") }
    }

    fun resolve(key: String): ImportTensor {
        val sourceKey = overrides[key]
        val checkpoint = if (sourceKey == null) base else character
        val tensor = checkpoint.tensor(sourceKey ?: key)
        val adapter = adapters[key]
        if (adapter != null) requireUi(tensor.shape == listOf(adapter.second.shape[0], adapter.first.shape[1])) {
            UiText("lora_structure_unsupported")
        }
        return ImportTensor(checkpoint, tensor, adapter?.let { LoraDelta(character, it.first, it.second) })
    }

    companion object {
        fun normalize(key: String) = key.replace("cfm.base_model.model.", "cfm.")
        fun present(checkpoint: TorchCheckpoint) = checkpoint.weights.keys.any { it is String && ".lora_" in it }
    }
}

internal data class LoraDelta(val checkpoint: TorchCheckpoint, val a: TorchTensor, val b: TorchTensor)

internal data class ImportTensor(val checkpoint: TorchCheckpoint, val tensor: TorchTensor, val delta: LoraDelta? = null) {
    fun write(writer: TensorWriter, output: OutputStream, roundToHalf: Boolean, checkCancelled: () -> Unit) {
        if (delta == null) {
            checkpoint.open(tensor).use { writer.write(it, output, tensor, roundToHalf, checkCancelled) }
            return
        }
        val columns = tensor.shape[1].toInt()
        val rows = tensor.shape[0].toInt()
        val rank = delta.a.shape[0].toInt()
        val a = delta.checkpoint.open(delta.a).use { writer.readFloats(it, delta.a.storage, delta.a.elements.toInt()) }
        val b = delta.checkpoint.open(delta.b).use { writer.readFloats(it, delta.b.storage, delta.b.elements.toInt()) }
        // Reuse the output rows and amortize JNI's adapter-array copies across a larger block.
        val rowsPerBlock = 128
        val values = FloatArray(minOf(rows, rowsPerBlock) * columns)
        checkpoint.open(tensor).use { input ->
            for (row in 0 until rows step rowsPerBlock) {
                checkCancelled()
                val count = minOf(rowsPerBlock, rows - row)
                writer.readFloats(input, tensor.storage, values, count * columns)
                LoraMatrix.merge(values, a, b, row, count, columns, rank)
                writer.writeFloats(values, count * columns, output, roundToHalf)
            }
        }
    }
}

internal object LoraMatrix {
    init { System.loadLibrary("native_decoder_loop") }
    external fun merge(values: FloatArray, a: FloatArray, b: FloatArray, row: Int, rows: Int, columns: Int, rank: Int)
}
