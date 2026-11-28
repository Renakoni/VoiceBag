package dev.renakoni.voicebox.model.gptsovits.checkpoint

internal fun TorchCheckpoint.hasCfmStepEmbedding() =
    weights.containsKey("cfm.estimator.d_embed.time_mlp.0.weight")

internal fun TorchCheckpoint.isV4Checkpoint(config: Map<*, *>) =
    hasCfmStepEmbedding() && (config["version"] == "v4" ||
        (config["version"] == null && root["info"] == "pretrained_s2G_v4"))
