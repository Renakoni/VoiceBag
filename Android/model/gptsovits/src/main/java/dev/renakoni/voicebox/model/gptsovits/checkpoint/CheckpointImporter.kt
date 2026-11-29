package dev.renakoni.voicebox.model.gptsovits.checkpoint

import dev.renakoni.voicebox.core.i18n.UiText
import dev.renakoni.voicebox.core.i18n.requireUi
import dev.renakoni.voicebox.core.i18n.errorUi

import dev.renakoni.voicebox.model.gptsovits.checkpoint.lora.CfmLora
import dev.renakoni.voicebox.model.gptsovits.checkpoint.lora.ImportTensor
import dev.renakoni.voicebox.bridge.ModelRef
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.UUID

/** Installs supported GPT-SoVITS checkpoints with the selected mobile graph template. */
class CheckpointImporter(
    private val filesRoot: File,
    private val openAsset: (String) -> InputStream,
) {
    data class Result(val characterId: String, val displayName: String, val architecture: String = "v2ProPlus")
    data class Reference(val audioFile: File, val text: String, val language: String = "auto")

    fun import(
        name: String,
        stageGpt: (File) -> File,
        stageSovits: (File) -> File,
        progress: (UiText) -> Unit = {},
        checkCancelled: () -> Unit = {},
        reference: Reference? = null,
        replace: ModelRef? = null,
        gptFilename: String = "",
        sovitsFilename: String = "",
        architectureHint: String? = null,
        newCharacterId: String? = null,
        prepareResources: (String) -> Unit = {},
        prepareLoraBase: (String) -> File = { errorUi(UiText("lora_base_required")) },
    ): Result {
        requireUi(name.isNotBlank() && name.length <= 80) { UiText("voice_name_length") }
        requireUi(newCharacterId == null || newCharacterId.matches(Regex("[a-zA-Z0-9_-]{1,80}"))) { UiText("voice_directory_invalid") }
        reference?.let {
            requireUi(it.text.isNotBlank()) { UiText("transcript_required") }
            requireUi(it.audioFile.isFile && it.audioFile.length() in 1..32L * 1024 * 1024) { UiText("reference_file_invalid") }
            requireUi(it.audioFile.extension.matches(Regex("[A-Za-z0-9]{1,8}"))) { UiText("reference_extension_missing") }
        }
        requireUi(filesRoot.isDirectory || filesRoot.mkdirs()) { UiText("model_directory_failed") }
        // All imports run on the service's single worker. A retry can reclaim an interrupted conversion.
        val knownTarget = replace ?: newCharacterId?.let { ModelRef("gptsovits", requireNotNull(architectureHint), it) }
        val target = knownTarget?.let { CharacterVoiceEditor(filesRoot).character(it.modelId, it.variant) }
        val staging = File(filesRoot, "$WORK/" + (knownTarget?.let { "${it.variant}/${it.modelId}" } ?: "new"))
        clearStage(staging, target)
        if (replace != null) requireUi(File(requireNotNull(target), "tts_models").isDirectory) { UiText("voice_model_missing") }
        require(staging.mkdirs())
        try {
            lateinit var architecture: String
            lateinit var manifest: JSONObject
            progress(UiText("reading_gpt"))
            val stagedGpt = File(staging, "source.ckpt")
            val gptFile = normalizeZipHeader(stageGpt(stagedGpt), stagedGpt)
            progress(UiText("reading_sovits"))
            val stagedSovits = File(staging, "source.pth")
            val sovitsFile = normalizeZipHeader(stageSovits(stagedSovits), stagedSovits)
            val characterId = replace?.modelId ?: newCharacterId ?: ("imported-" + UUID.randomUUID().toString())
            val character = File(staging, characterId).apply { mkdirs() }
            val models = File(character, "tts_models").apply { mkdirs() }
            TorchCheckpoint(gptFile).use { gpt ->
                TorchCheckpoint(sovitsFile).use { sovits ->
                    architecture = validateArchitecture(gpt, sovits)
                    knownTarget?.let { ref -> requireUi(ref.variant == architecture) {
                        UiText("checkpoint_structure_mismatch", ref.variant, architecture)
                    } }
                    progress(UiText("reading_architecture", architecture))
                    manifest = readManifest(architecture, openAsset)
                    val hasLora = CfmLora.present(sovits)
                    val base = if (hasLora) {
                        val checkpoint = prepareLoraBase(architecture)
                        progress(UiText("reading_architecture", architecture))
                        TorchCheckpoint(checkpoint)
                    } else null
                    base.use {
                        val lora = base?.let { CfmLora(sovits, it) }
                        val checkpoints = mapOf("gpt" to gpt, "sovits" to sovits)
                        val groups = manifest.getJSONArray("groups")
                        val sovitsKeys = mutableSetOf<String>()
                        var finalWeightBytes = 0L
                        // Validate the complete pair before producing any installed weight file.
                        val tensorsByGroup = List(groups.length()) { g ->
                            val group = groups.getJSONObject(g)
                            val entries = group.getJSONArray("tensors")
                            List(entries.length()) { i ->
                                checkCancelled()
                                val entry = entries.getJSONObject(i)
                                val source = entry.getString("checkpoint")
                                val key = entry.getString("key")
                                val checkpoint = checkpoints.getValue(source)
                                if (source == "sovits") sovitsKeys.add(key)
                                val resolved = if (source == "sovits" && lora != null) lora.resolve(key)
                                    else ImportTensor(checkpoint, checkpoint.tensor(key))
                                val tensor = resolved.tensor
                                val expected = entry.getJSONArray("shape").let { array -> List(array.length()) { array.getLong(it) } }
                                requireUi(tensor.shape == expected && tensor.elements == entry.getLong("elements")) {
                                    UiText("checkpoint_structure_mismatch", architecture, entry.getString("key"))
                                }
                                finalWeightBytes += tensor.elements * Float.SIZE_BYTES
                                resolved
                            }
                        }
                        lora?.validateTargets(sovitsKeys)
                        prepareResources(architecture)
                        requireUi(filesRoot.usableSpace >= finalWeightBytes) { UiText("checkpoint_storage_full") }
                        val writer = TensorWriter()
                        val progressKey = if (lora == null) "converting_weights" else "merging_lora_weights"
                        var writtenBytes = 0L
                        var lastPercent = 0
                        progress(UiText(progressKey, lastPercent, 100))
                        for (g in tensorsByGroup.indices) {
                            val group = groups.getJSONObject(g)
                            // The manifest describes the rounding precision; the graphs read FP32.
                            val roundToHalf = group.getString("precision") == "fp16"
                            val filename = weightFilename(group)
                            File(models, filename).outputStream().buffered(1024 * 1024).use { output ->
                                for (tensor in tensorsByGroup[g]) {
                                    checkCancelled()
                                    tensor.write(writer, output, roundToHalf, checkCancelled)
                                    writtenBytes += tensor.tensor.elements * Float.SIZE_BYTES
                                    val percent = (writtenBytes * 100 / finalWeightBytes).toInt()
                                    if (percent != lastPercent) {
                                        lastPercent = percent
                                        progress(UiText(progressKey, percent, 100))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            stagedGpt.delete()
            stagedSovits.delete()
            progress(UiText("installing_optimized_model"))
            val templates = manifest.getJSONObject("files")
            for (filename in templates.keys()) {
                checkCancelled()
                val template = if (architecture == "v4" && !filename.startsWith("v4-")) "v5turbo" else architecture
                openAsset("${assetDirectory(template)}/$filename").use { input ->
                    File(models, filename).outputStream().use { output -> input.copyTo(output, 64 * 1024) }
                }
            }
            File(character, "checkpoint-import.json").writeText(JSONObject().put("schema_version", 1)
                .put("architecture", architecture).put("display_name", name.trim())
                .put("gpt_filename", gptFilename).put("sovits_filename", sovitsFilename).toString(2))
            reference?.let {
                progress(UiText("saving_reference"))
                val audioDirectory = File(character, "prompt_wav").apply { mkdirs() }
                val filename = "reference.${it.audioFile.extension.lowercase()}"
                it.audioFile.copyTo(File(audioDirectory, filename))
                File(character, "prompt_wav.json").writeText(JSONObject().put("Normal",
                    JSONObject().put("wav", filename).put("text", it.text.trim()).put("language", it.language)).toString(2))
            }
            checkCancelled()
            val parent = File(filesRoot, "CharacterModels/$architecture").apply { mkdirs() }
            val destination = File(parent, characterId)
            if (destination.isDirectory && newCharacterId != null) {
                // Repair just the official model. Recordings and user-edited names live beside tts_models.
                val weights = File(destination, "tts_models")
                if (weights.isDirectory) CharacterVoiceEditor.replaceDirectory(models, weights)
                else Files.move(models.toPath(), weights.toPath())
            } else if (destination.isDirectory) CharacterVoiceEditor.replaceDirectory(character, destination)
            else Files.move(character.toPath(), destination.toPath())
            return Result(characterId, name.trim(), architecture)
        } finally {
            clearStage(staging, target)
        }
    }

    private fun normalizeZipHeader(source: File, staged: File): File {
        RandomAccessFile(source, "r").use { file ->
            requireUi(file.length() >= 4) { UiText("checkpoint_empty") }
            val first = file.readUnsignedByte(); val second = file.readUnsignedByte()
            requireUi(file.readUnsignedByte() == 3 && file.readUnsignedByte() == 4) { UiText("checkpoint_zip_required") }
            if (first == 80 && second == 75) return source
            // GPT-SoVITS may replace PK with a two-digit model-version marker.
            requireUi(first in 48..57 && second in 48..57) { UiText("checkpoint_format_unsupported") }
        }
        if (source != staged) source.copyTo(staged)
        RandomAccessFile(staged, "rw").use { it.write(byteArrayOf(80, 75)) }
        return staged
    }

    private fun validateArchitecture(gpt: TorchCheckpoint, sovits: TorchCheckpoint): String {
        fun config(checkpoint: TorchCheckpoint, key: String) =
            ((checkpoint.root["config"] as? Map<*, *>)?.get(key) as? Map<*, *>)
                ?: errorUi(UiText("checkpoint_config_missing"))
        val g = config(gpt, "model")
        val s = config(sovits, "model")
        val d = config(sovits, "data")
        val pro = s["upsample_initial_channel"] == 512L
        val expectedG = mapOf("vocab_size" to 1025L, "phoneme_vocab_size" to 732L, "embedding_dim" to 512L,
            "hidden_dim" to 512L, "head" to 16L, "linear_units" to 2048L, "n_layer" to 24L, "EOS" to 1024L)
        val lora = CfmLora.present(sovits)
        if (sovits.weights.containsKey("cfm.estimator.proj_out.weight") || lora) {
            // Fine-tuned V4 adapters omit the step embedding; it comes from the V4 base.
            val v4 = if (lora) s["version"] == "v4" else sovits.isV4Checkpoint(s)
            requireUi(expectedG.all { (k, v) -> g[k] == v } && s["semantic_frame_rate"] == "25hz" &&
                d["sampling_rate"] == 32000L && d["filter_length"] == 2048L && d["hop_length"] == 640L &&
                (v4 ||
                    (!sovits.hasCfmStepEmbedding() && s["version"] !in setOf("v3", "v4", "v5dev") &&
                        (!lora || s["version"] == "v5turbo")))) {
                UiText("v5_variant_unsupported")
            }
            return if (v4) "v4" else "v5turbo"
        }
        val expectedS = mapOf("inter_channels" to 192L, "hidden_channels" to 192L, "filter_channels" to 768L,
            "n_heads" to 2L, "n_layers" to 6L, "kernel_size" to 3L, "gin_channels" to 1024L,
            "upsample_initial_channel" to if (pro) 512L else 768L)
        requireUi(expectedG.all { (k, v) -> g[k] == v } && expectedS.all { (k, v) -> s[k] == v } &&
            s["semantic_frame_rate"] == "25hz" && s["resblock"] == "1" &&
            s["upsample_rates"] == listOf(10L, 8L, 2L, 2L, 2L) &&
            s["upsample_kernel_sizes"] == listOf(if (pro) 16L else 20L, 16L, 8L, 2L, 2L) &&
            s["resblock_kernel_sizes"] == listOf(3L, 7L, 11L) &&
            s["resblock_dilation_sizes"] == List(3) { listOf(1L, 3L, 5L) } &&
            d["sampling_rate"] == 32000L && d["filter_length"] == 2048L && d["hop_length"] == 640L) {
            UiText("v2_variant_unsupported")
        }
        return if (pro) "v2Pro" else "v2ProPlus"
    }

    companion object {
        private const val WORK = ".gpt-packages/checkpoints"

        internal fun recoverInterrupted(root: File) {
            val editor = CharacterVoiceEditor(root)
            for (variant in File(root, WORK).listFiles().orEmpty()) {
                if (variant.name == "new") clearStage(variant, null)
                else for (stage in variant.listFiles().orEmpty()) clearStage(stage, editor.character(stage.name, variant.name))
            }
        }

        private fun clearStage(stage: File, target: File?) {
            if (!stage.exists()) return
            if (target != null) {
                CharacterVoiceEditor.recoverReplacement(stage, target)
                CharacterVoiceEditor.recoverReplacement(File(stage, target.name), File(target, "tts_models"))
            }
            check(stage.deleteRecursively())
        }

        private fun assetDirectory(architecture: String) = "checkpoint-${architecture.lowercase()}"
        internal fun readManifest(architecture: String, openAsset: (String) -> InputStream) =
            openAsset("${assetDirectory(architecture)}/manifest.json").bufferedReader().use { JSONObject(it.readText()) }

        internal fun weightFilename(group: JSONObject) = group.getString("file").replace("_fp16.bin", "_fp32.bin")
        internal fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

internal class TensorWriter {
    private val source = ByteArray(512 * 1024)
    private val outputBytes = ByteArray(2 * source.size)
    private val inputFloats = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    private val outputFloats = ByteBuffer.wrap(outputBytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()

    fun readFloats(input: InputStream, storage: TorchStorage, count: Int) =
        FloatArray(count).also { readFloats(input, storage, it, count) }

    fun readFloats(input: InputStream, storage: TorchStorage, values: FloatArray, count: Int) {
        val width = storage.bytesPerElement
        val encoding = encoding(storage)
        var offset = 0
        while (offset < count) {
            val block = minOf(count - offset, source.size / width)
            readBlock(input, block * width)
            convert(block, encoding, false)
            outputFloats.position(0)
            outputFloats.get(values, offset, block)
            offset += block
        }
    }

    fun writeFloats(values: FloatArray, count: Int, output: OutputStream, roundToHalf: Boolean) {
        var offset = 0
        while (offset < count) {
            val block = minOf(count - offset, inputFloats.capacity())
            inputFloats.position(0)
            inputFloats.put(values, offset, block)
            convert(block, FLOAT32, roundToHalf)
            output.write(outputBytes, 0, block * Float.SIZE_BYTES)
            offset += block
        }
    }

    fun write(input: InputStream, output: OutputStream, tensor: TorchTensor, roundToHalf: Boolean, checkCancelled: () -> Unit) {
        val width = tensor.storage.bytesPerElement
        val encoding = encoding(tensor.storage)
        val needsRounding = roundToHalf && encoding != FLOAT16
        var remaining = tensor.elements
        while (remaining > 0) {
            checkCancelled()
            val count = minOf(remaining, (source.size / width).toLong()).toInt()
            readBlock(input, count * width)
            convert(count, encoding, needsRounding)
            output.write(outputBytes, 0, count * Float.SIZE_BYTES)
            remaining -= count
        }
    }

    private fun readBlock(input: InputStream, bytes: Int) {
        var read = 0
        while (read < bytes) {
            val n = input.read(source, read, bytes - read)
            requireUi(n > 0) { UiText("checkpoint_truncated") }
            read += n
        }
    }

    private fun convert(count: Int, encoding: Int, roundToHalf: Boolean) {
        val result = NativeWeightConversion.convert(source, outputBytes, count, encoding, roundToHalf)
        requireUi(result == 0) { UiText(if (result == 2) "checkpoint_fp16_range" else "checkpoint_nonfinite") }
    }

    private fun encoding(storage: TorchStorage) = when (storage.type) {
        "FloatStorage" -> FLOAT32
        "HalfStorage" -> FLOAT16
        "BFloat16Storage" -> BFLOAT16
        else -> errorUi(UiText("checkpoint_precision_unsupported", storage.type))
    }

    companion object {
        private const val FLOAT32 = 0
        private const val FLOAT16 = 1
        private const val BFLOAT16 = 2
    }
}

internal object NativeWeightConversion {
    init { System.loadLibrary("native_decoder_loop") }
    external fun convert(source: ByteArray, destination: ByteArray, count: Int, encoding: Int, roundToHalf: Boolean): Int
}
