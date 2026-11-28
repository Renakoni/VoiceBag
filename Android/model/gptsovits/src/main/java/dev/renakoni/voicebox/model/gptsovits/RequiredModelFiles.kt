package dev.renakoni.voicebox.model.gptsovits

import java.io.File

data class RequiredModelFiles(
    val variantName: String,
    val assetSubdirectory: String,
    val files: List<String>,
    val sessionModels: List<String>,
    val optionalSessionModels: List<String> = emptyList(),
    val derivedFiles: List<DerivedModelFile> = emptyList(),
    val storageVersion: Int = 3,
    val maxAuxiliaryReferenceCount: Int = 0,
) {

    fun sessionModelNames(modelDirectory: File): List<String> =
        sessionModels + optionalSessionModels.filter { File(modelDirectory, it).isFile }

    companion object {
        fun v2ProPlusCharacter(characterId: String): RequiredModelFiles = RequiredModelFiles(
            variantName = "${characterId.replaceFirstChar { it.uppercase() }} (V2ProPlus)",
            assetSubdirectory = "v2ProPlus/$characterId/tts_models",
            files = listOf(
                "prompt_encoder_fp32.bin",
                "t2s_encoder_fp32.bin",
                "t2s_shared_fp32.bin",
                "vits_fp32.bin",
            ),
            sessionModels = listOf(
                "t2s_encoder_fp32.onnx",
                "t2s_first_stage_decoder_fp32.onnx",
                "t2s_stage_decoder_fp32.onnx",
                "prompt_encoder_fp32.onnx",
                "vits_fp32.onnx",
            ),
            optionalSessionModels = listOf("prompt_encoder_multi_fp32.onnx"),
            // The graph reserves one slot for the primary reference.
            maxAuxiliaryReferenceCount = 7,
        )

        fun v2ProCharacter(characterId: String): RequiredModelFiles = v2ProPlusCharacter(characterId).copy(
            variantName = "${characterId.replaceFirstChar { it.uppercase() }} (V2Pro)",
            assetSubdirectory = "v2Pro/$characterId/tts_models",
        )

        fun v2Character(characterId: String): RequiredModelFiles = RequiredModelFiles(
            variantName = "${characterId.replaceFirstChar { it.uppercase() }} (V2)",
            assetSubdirectory = "v2/$characterId/tts_models",
            files = listOf(
                "t2s_encoder_fp32.bin",
                "t2s_shared_fp32.bin",
                "vits_fp32.bin",
            ),
            sessionModels = listOf(
                "t2s_encoder_fp32.onnx",
                "t2s_first_stage_decoder_fp32.onnx",
                "t2s_stage_decoder_fp32.onnx",
                "vits_fp32.onnx",
            ),
            derivedFiles = listOf(
                DerivedModelFile("t2s_shared_fp16.bin", "t2s_shared_fp32.bin"),
                DerivedModelFile("vits_fp16.bin", "vits_fp32.bin"),
            ),
        )

        fun v5TurboCharacter(characterId: String) = cfmCharacter(characterId, "v5turbo", "V5 Turbo", "v5")
        fun v4Character(characterId: String) = cfmCharacter(characterId, "v4", "V4", "v4")

        private fun cfmCharacter(characterId: String, variant: String, label: String, prefix: String) = RequiredModelFiles(
            variantName = "$characterId ($label)",
            assetSubdirectory = "$variant/$characterId/tts_models",
            files = listOf("t2s_encoder_fp32.bin", "t2s_shared_fp32.bin", "${prefix}_sovits_fp32.bin"),
            sessionModels = listOf("t2s_encoder_fp32.onnx", "t2s_first_stage_decoder_fp32.onnx", "t2s_stage_decoder_fp32.onnx",
                "$prefix-reference-audio.onnx", "$prefix-condition.onnx", "$prefix-static.onnx", "$prefix-dit.onnx"),
        )
    }
}
