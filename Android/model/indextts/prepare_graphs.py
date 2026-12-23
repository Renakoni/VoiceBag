"""Prepare the intermediate graphs consumed by export_graphs.py.

Use the upstream index-tts Python environment with ONNX and ONNX Runtime.
--source contains index-tts/, ref/IndexTTS-2.5-onnx-yunfengwang/cfm_estimator/
and indextts-android/.work/model/hf_cache/bigvgan/ from model-sources.json.
Only graph shapes are needed, so the export does not use a voice recording.
"""
import argparse
from pathlib import Path
import sys
from tempfile import TemporaryDirectory

import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper
import onnxruntime as ort
import torch
from torch import nn
from torch.nn import functional as F

from export_graphs import BOUNDARY


def estimator(source, frames):
    model = onnx.load(source)
    shapes = {"x": (2, 80, frames), "prompt_x": (2, 80, frames), "t": (2,),
              "style": (2, 192), "cond": (2, frames, 512), "v": (2, 80, frames)}
    graph = model.graph
    for item in [*graph.input, *graph.output]:
        if item.name == "x_lens":
            graph.input.remove(item)
            graph.initializer.append(numpy_helper.from_array(np.array([frames], dtype=np.int64), item.name))
        else:
            for dim, value in zip(item.type.tensor_type.shape.dim, shapes[item.name]):
                dim.dim_value = value
    del graph.value_info[:]
    # Fold shapes with ORT before cutting the graph at the long skip connection.
    with TemporaryDirectory() as tmp:
        options = ort.SessionOptions()
        options.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_BASIC
        options.optimized_model_filepath = str(Path(tmp) / "stage.onnx")
        # This is offline constant folding. The target device selects its own execution provider.
        ort.InferenceSession(model.SerializeToString(), options, providers=["CPUExecutionProvider"])
        model = onnx.load(options.optimized_model_filepath)
    model.graph.value_info.append(helper.make_tensor_value_info(BOUNDARY, TensorProto.FLOAT, [2, frames, 512]))
    extractor = onnx.utils.Extractor(model)
    if frames == 256:
        return extractor.extract_model([BOUNDARY, "t"], ["v"])
    return extractor.extract_model([item.name for item in model.graph.input], [BOUNDARY])


def stabilize_ranges(graph):
    # Late residuals exceed 1700 on the official fixture. Square scaled values,
    # then restore the mean before adding the checkpoint's original epsilon.
    producer = {y: node for node in graph.node for y in node.output}
    before = {}
    after = {}
    for scalar, value in (("rms_scale", 1/32), ("mean_scale", 1024),
                          ("query_scale", 1/128), ("logit_scale", 16)):
        graph.initializer.append(numpy_helper.from_array(np.array(value, np.float32), scalar))
    late_norms = {f"/ReduceMean_{i}" for i in range(22, 27)}
    for node in graph.node:
        if node.name in late_norms:
            square = producer[node.input[0]]
            if square.op_type != "Mul" or square.input[0] != square.input[1]:
                raise ValueError("Missing the expected RMSNorm square")
            scaled = square.name + "_scaled"
            before[square.name] = [helper.make_node("Mul", [square.input[0], "rms_scale"], [scaled])]
            square.input[:] = [scaled, scaled]
            mean = node.output[0]
            node.output[0] = mean + "_scaled"
            after[node.name] = [helper.make_node("Mul", [node.output[0], "mean_scale"], [mean])]
        if node.name == "/Softmax":
            # Raw first-layer QK logits exceed 1e6. Shift scaled, masked logits
            # by their row maximum before restoring the trained 1/sqrt(64) scale.
            mask = producer[node.input[0]]
            scale = producer[mask.input[0]]
            matmul = producer[scale.input[0]]
            if (mask.op_type, scale.op_type, matmul.op_type) != ("Add", "Mul", "MatMul"):
                raise ValueError("Unexpected first attention score graph")
            q = matmul.input[0]
            before[matmul.name] = [helper.make_node("Mul", [q, "query_scale"], ["scaled_query"])]
            matmul.input[0] = "scaled_query"
            mask.input[0] = matmul.output[0]
            scores = mask.output[0]
            after[mask.name] = [helper.make_node("ReduceMax", [scores], ["score_max"], axes=[-1], keepdims=1),
                helper.make_node("Sub", [scores, "score_max"], ["shifted_scores"]),
                helper.make_node("Mul", ["shifted_scores", "logit_scale"], ["stable_logits"])]
            node.input[0] = "stable_logits"
    nodes = [x for node in graph.node for x in (*before.get(node.name, []), node, *after.get(node.name, []))]
    del graph.node[:]
    graph.node.extend(nodes)


def transformer(model):
    graph = model.graph
    frames = graph.input[0].type.tensor_type.shape.dim[-1].dim_value
    weights = {t.name: t for t in graph.initializer}
    producer = {y: n for n in graph.node for y in n.output}
    graph.input.append(helper.make_tensor_value_info("attention_bias", TensorProto.FLOAT, [1, 1, 1, frames]))
    masks = 0
    repeats = 0
    for node in graph.node:
        if node.op_type == "Where":
            mask, _, scores = node.input
            if numpy_helper.to_array(weights[mask]).any():
                raise ValueError("Expected full bidirectional attention")
            node.op_type = "Add"
            del node.input[:]
            node.input.extend([scores, "attention_bias"])
            masks += 1
        if node.op_type == "Reshape" and node.input[0] in producer:
            tile = producer[node.input[0]]
            if tile.op_type != "Tile" or not np.all(numpy_helper.to_array(weights[tile.input[1]]) == 1):
                continue
            # K/V have as many heads as Q in this checkpoint. The exporter's
            # repeat_kv introduces a fifth axis and immediately removes it.
            unsqueeze = producer[tile.input[0]]
            if unsqueeze.op_type != "Unsqueeze":
                raise ValueError("Unexpected repeated head layout")
            node.op_type = "Identity"
            del node.attribute[:]
            del node.input[:]
            node.input.append(unsqueeze.input[0])
            repeats += 1
    if (masks, repeats) != (13, 26):
        raise ValueError(f"Unexpected attention structure: {masks} masks, {repeats} head repetitions")
    stabilize_ranges(graph)
    return onnx.utils.Extractor(model).extract_model([v.name for v in graph.input], [BOUNDARY])


class SnakeFunction(torch.autograd.Function):
    @staticmethod
    def forward(ctx, x, alpha, inverse_beta, up, down):
        c = x.size(1)
        z = F.pad(x, (5, 5), mode="replicate")
        z = 2 * F.conv_transpose1d(z, up.reshape(1, 1, 12).expand(c, 1, 12), stride=2, groups=c)
        z = z[..., 15:-15]
        z = z + inverse_beta.reshape(1, c, 1) * torch.sin(z * alpha.reshape(1, c, 1)).square()
        return F.conv1d(F.pad(z, (5, 6), mode="replicate"), down.reshape(1, 1, 12).expand(c, 1, 12),
                        stride=2, groups=c)

    @staticmethod
    def symbolic(g, x, alpha, inverse_beta, up, down):
        return g.op("indextts::SnakeFIR", x, alpha, inverse_beta, up, down).setType(x.type())


class Snake(nn.Module):
    def __init__(self, layer):
        super().__init__()
        self.register_buffer("alpha", layer.act.alpha.exp())
        self.register_buffer("inverse_beta", (layer.act.beta.exp() + layer.act.no_div_by_zero).reciprocal())
        self.register_buffer("up", layer.upsample.filter.flatten())
        self.register_buffer("down", layer.downsample.lowpass.filter.flatten())

    def forward(self, x):
        return SnakeFunction.apply(x, self.alpha, self.inverse_beta, self.up, self.down)


@torch.inference_mode()
def export_vocoder(work):
    from indextts.s2mel.modules.bigvgan.bigvgan import BigVGAN
    model = BigVGAN.from_pretrained(str(work / "model/hf_cache/bigvgan"), use_cuda_kernel=False).eval()
    model.remove_weight_norm()
    for block in model.resblocks:
        block.activations = nn.ModuleList(Snake(a) for a in block.activations)
    model.activation_post = Snake(model.activation_post)
    dynamic = {"mel": {2: "frames"}, "wav": {2: "samples"}}
    for folder, frames, axes in (("fused-dynamic", 210, dynamic), ("fused-184", 184, None)):
        output = work / folder
        output.mkdir(parents=True, exist_ok=True)
        torch.onnx.export(model, torch.zeros(1, 80, frames), str(output / "stage.onnx"), opset_version=17,
                          input_names=["mel"], output_names=["wav"], custom_opsets={"indextts": 1},
                          dynamic_axes=axes, dynamo=False)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    source = parser.parse_args().source.resolve()
    sys.path.insert(0, str(source / "index-tts"))
    work = source / "indextts-android/.work"
    flow = next((source / "ref/IndexTTS-2.5-onnx-yunfengwang/cfm_estimator").glob("*.onnx"))
    for frames, folder in ((256, "dit256/wavenet"), (512, "body512-stable"), (2048, "body2048-q128")):
        output = work / folder
        output.mkdir(parents=True, exist_ok=True)
        model = estimator(flow, frames)
        if frames != 256:
            model = transformer(model)
        onnx.save(model, output / "stage.onnx")
        del model
    export_vocoder(work)


if __name__ == "__main__":
    main()
