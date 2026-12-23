"""Export IndexTTS 2.5 Flow and BigVGAN for the Android bridge.

Run prepare_graphs.py first, then this exporter with ONNX and MNN 3.6.1.
All Hexagon files are portable ONNX sources. Only the target device builds contexts.
"""
import argparse
from pathlib import Path
import subprocess
import sys

import numpy as np
import onnx
from onnx import helper as h, numpy_helper as nh

BOUNDARY = "/Add_141_output_0"
BUCKETS = (256, 384, 512, 640, 768, 896, 1024, 1280, 1536, 2048)
WINDOWS = (128, 320, 512)


def const(g, name, values):
    g.initializer.append(nh.from_array(np.asarray(values), name))
    return name


def prune(g):
    needed = {v.name for v in g.output}
    nodes = []
    for node in reversed(g.node):
        if needed.intersection(node.output):
            needed.update(node.input)
            nodes.append(node)
    del g.node[:]
    g.node.extend(reversed(nodes))
    for items in (g.input, g.initializer):
        kept = [item for item in items if item.name in needed]
        del items[:]
        items.extend(kept)
    del g.value_info[:]


def positions(work):
    g = onnx.load(work / "body2048-q128/stage.onnx").graph
    return {t.name: nh.to_array(t).copy() for t in g.initializer if list(t.dims) == [1, 2048, 1, 32]}


def project_heads(g, packed):
    # Project real and imaginary RoPE channels directly. Permuting both Q and K
    # inside every head preserves their dot product and removes 52 strided gathers.
    tensors = {t.name: t for t in g.initializer}
    parents = {out: n for n in g.node for out in n.output}
    nodes = list(g.node)
    layers = [i for i, n in enumerate(nodes) if n.op_type == "Split" and len(n.output) == 3]
    if len(layers) != 13:
        raise ValueError("Unexpected U-DiT attention blocks")
    inserts = {}
    half = const(g, "rotary_shape", [2, 512, 8, 32])
    full = const(g, "value_shape", [2, 512, 8, 64])
    for layer, pos in enumerate(layers):
        x, weights = parents[nodes[pos].input[0]].input
        q, k, v = np.split(nh.to_array(tensors[weights]), 3, axis=1)
        dot = next(n for n in nodes[pos:] if n.op_type == "MatMul")
        softmax = next(n for n in nodes[pos:] if n.op_type == "Softmax")
        mix = next(n for n in nodes[pos:] if n.op_type == "MatMul" and n.input[0] == softmax.output[0])
        real = next(n for n in nodes[pos:] if n.op_type == "Sub")
        cos, sin = (parents[value].input[1] for value in real.input)
        block = inserts[pos] = []

        def op(kind, *inputs, **attrs):
            name = f"attn{layer}_{len(block)}_{kind}"
            block.append(h.make_node(kind, list(inputs), [name], name=name, **attrs))
            return name

        def rotate(a, b, order):
            a, b = op("Reshape", a, half), op("Reshape", b, half)
            r = op("Sub", op("Mul", a, cos), op("Mul", b, sin))
            i = op("Add", op("Mul", b, cos), op("Mul", a, sin))
            return op("Transpose", op("Concat", r, i, axis=-1), perm=order)

        # The first layer restores a factor of 16 after subtracting the row maximum.
        q = q / (128 if layer == 0 else 8)
        parts = [q[:, ::2], q[:, 1::2], k[:, ::2], k[:, 1::2], v]
        if packed:
            projected = op("MatMul", x, const(g, weights + ".packed", np.concatenate(parts, axis=1)))
            sizes = const(g, f"widths_{layer}", [256, 256, 256, 256, 512])
            outputs = [f"{projected}_{i}" for i in range(5)]
            block.append(h.make_node("Split", [projected, sizes], outputs, axis=-1, name=projected + "_split"))
        else:
            outputs = [op("MatMul", x, const(g, f"{weights}.{i}", part)) for i, part in enumerate(parts)]
        qr, qi, kr, ki, value = outputs
        dot.input[:] = [rotate(qr, qi, [0, 2, 1, 3]), rotate(kr, ki, [0, 2, 3, 1])]
        mix.input[1] = op("Transpose", op("Reshape", value, full), perm=[0, 2, 1, 3])
        if layer:
            mask = parents[softmax.input[0]]
            if mask.op_type != "Add" or parents[mask.input[0]].input[0] != dot.output[0]:
                raise ValueError("Unexpected scaled attention")
            mask.input[0] = dot.output[0]
    del g.node[:]
    g.node.extend(item for i, n in enumerate(nodes) for item in (*inserts.get(i, []), n))
    prune(g)


def resize(g, original, frames):
    # Only the batch/sequence dimensions of the exported reshapes are variable.
    for value in [*g.input, *g.output]:
        axis = {"x": 2, "prompt_x": 2, "cond": 1, "attention_bias": 3, BOUNDARY: 1, "v": 2}.get(value.name)
        if axis is not None:
            dim = value.type.tensor_type.shape.dim[axis]
            if frames:
                dim.dim_value = frames
            else:
                dim.dim_param = "frames"
    shapes = {n.input[1] for n in g.node if n.op_type in ("Reshape", "Tile")}
    for t in g.initializer:
        if t.name not in shapes:
            continue
        dims = nh.to_array(t).tolist()
        if len(dims) == 2 and dims[0] == original * 2:
            dims[0] = frames * 2 if frames else -1
        elif len(dims) >= 3 and dims[1] == original:
            dims[1] = frames or -1
        t.CopyFrom(nh.from_array(np.array(dims, np.int64), t.name))


def tail(work, frames):
    model = onnx.load(work / "dit256/wavenet/stage.onnx")
    g = model.graph
    weights = {t.name: t for t in g.initializer}
    aliases = {}
    for n in g.node:
        if n.op_type == "Mul" and n.input[1] in weights:
            mask = weights[n.input[1]]
            if list(mask.dims) == [1, 1, 256] and np.all(nh.to_array(mask) == 1):
                aliases[n.output[0]] = n.input[0]
        if n.op_type == "Add" and n.input[0] in weights:
            zero = weights[n.input[0]]
            if list(zero.dims) == [2, 512, 256] and not nh.to_array(zero).any():
                aliases[n.output[0]] = n.input[1]
        n.input[:] = [aliases.get(k, k) for k in n.input]
    prune(g)
    resize(g, 256, frames)
    return model


def set_positions(g, tables, frames):
    # The same sine and cosine tables serve all heads and all layers.
    aliases = {}
    by_name = {}
    for t in g.initializer:
        if list(t.dims) != [1, 512, 1, 32]:
            continue
        table = tables[t.name]
        name = "rope_cos" if table[0, 0, 0, 0] == 1 else "rope_sin"
        if not np.array_equal(nh.to_array(t), table[:, :512]) or not np.array_equal(by_name.setdefault(name, table), table):
            raise ValueError("Inconsistent rotary position table")
        aliases[t.name] = name
    for n in g.node:
        n.input[:] = [aliases.get(k, k) for k in n.input]
    for name, table in by_name.items():
        if frames:
            const(g, name, table[:, :frames])
        else:
            const(g, name + "_all", table)
    if frames:
        prune(g)


def dynamic_flow(model, work, tables):
    g = model.graph
    resize(g, 512, None)
    set_positions(g, tables, None)
    # OpenCL/CPU have no bucket padding. MNN can fuse the original RMSNorm.
    aliases = {"x": "x_full", "prompt_x": "prompt_full"}
    for node in g.node:
        if node.op_type == "Add" and node.input[1] == "attention_bias":
            aliases[node.output[0]] = node.input[0]
        if node.op_type == "Mul" and node.input[1] in ("rms_scale", "mean_scale"):
            aliases[node.output[0]] = node.input[0]
        if node.op_type == "Tile":
            node.input[1] = "rep"
        node.input[:] = [aliases.get(k, k) for k in node.input]
    for v in g.input:
        if v.name in ("x", "prompt_x"):
            dims = v.type.tensor_type.shape.dim
            dims[0].dim_value = 1
            dims[2].dim_param = "prefix" if v.name == "prompt_x" else "target"

    def op(kind, name, *args, **attrs):
        return h.make_node(kind, list(args), [name], name=name, **attrs)

    # Send only the nonzero part of each input. Both CFG branches use the same state.
    before = [
        op("Mul", "x_zero", "x", const(g, "zero", np.array([0], np.float32))),
        op("Mul", "prompt_zero", "prompt_x", "zero"),
        op("Concat", "x_state", "prompt_zero", "x", axis=2),
        op("Concat", "x_full", "x_state", "x_state", axis=0),
        op("Concat", "with_prefix", "prompt_x", "x_zero", axis=2),
        op("Mul", "without_prefix", "with_prefix", "zero"),
        op("Concat", "prompt_full", "with_prefix", "without_prefix", axis=0),
        op("Shape", "prompt_shape", "prompt_x"),
        op("Gather", "prefix_length", "prompt_shape", const(g, "time_axis", [2]), axis=0),
        op("Sub", "left", "prefix_length", const(g, "halo", [16])),
        op("Max", "offset", "left", const(g, "start", [0])),
        op("Shape", "len_shape", "x_full"),
        op("Gather", "length", "len_shape", "time_axis", axis=0),
        op("Concat", "rep", const(g, "one", [1]), "length", "one", axis=0),
        op("Slice", "rope_cos", "rope_cos_all", "start", "length", "one"),
        op("Slice", "rope_sin", "rope_sin_all", "start", "length", "one"),
    ]
    for i, n in enumerate(before):
        g.node.insert(i, n)
    # All attention queries retain full context. WaveNet only needs 16 frames of left context.
    g.node.append(op("Slice", "with_halo", BOUNDARY, "offset", const(g, "end", [2**31 - 1]), "one"))
    head = tail(work, None).graph
    rename = {"t": "t", BOUNDARY: "with_halo", "v": "v", "": ""}
    for t in head.initializer:
        t.name = "tail_" + t.name
    for n in head.node:
        n.name = "tail_" + n.name
        for items in (n.input, n.output):
            items[:] = [rename.get(k, "tail_" + k) for k in items]
    g.initializer.extend(head.initializer)
    g.node.extend(head.node)
    del g.output[:]
    g.output.extend(head.output)
    g.output[0].type.tensor_type.shape.dim[2].dim_param = "suffix"
    prune(g)
    onnx.checker.check_model(model)


def export_mnn(work, tables, output):
    model = onnx.load(work / "body512-stable/stage.onnx")
    project_heads(model.graph, packed=True)
    dynamic_flow(model, work, tables)
    path = output / "flow.onnx"
    onnx.save(model, path)
    del model
    subprocess.run([sys.executable, "-c", "import _tools,sys;_tools.mnnconvert(sys.argv)",
                    "-f", "ONNX", "--modelFile", path, "--MNNModel", output / "cfm_estimator_fp32.mnn",
                    "--bizCode", "indextts"], check=True)
    path.unlink()


def save_shared(output, group, graphs):
    # ORT resolves external initializers relative to each ONNX file. Store common
    # weights once, irrespective of the number of acoustic lengths or providers.
    location = group + ".weights"
    ranges = {}
    with (output / location).open("w+b") as data:
        for name, model in graphs:
            for tensor in model.graph.initializer:
                raw = tensor.raw_data
                if len(raw) < 4096:
                    continue
                key = tensor.name, tuple(tensor.dims), tensor.data_type
                if key in ranges:
                    offset = ranges[key]
                    data.seek(offset)
                    if data.read(len(raw)) != raw:
                        raise ValueError(f"Different parameters for {name}/{tensor.name}")
                else:
                    data.seek(0, 2)
                    offset = ranges[key] = data.tell()
                    data.write(raw)
                onnx.external_data_helper.set_external_data(tensor, location, offset=offset, length=len(raw))
                tensor.ClearField("raw_data")
            onnx.save(model, output / (name + ".onnx"))
            print(name, "shared bytes", data.seek(0, 2), flush=True)


def tile_attention(graph, frames, width):
    """Split only queries. Each softmax still normalizes over every key."""
    if width < 1 or frames % width:
        raise ValueError("Query tile must evenly divide the frame bucket")
    producer = {v: n for n in graph.node for v in n.output}
    axis = "query_tile_axis"
    graph.initializer.append(nh.from_array(np.array([2], np.int64), axis))
    for pos in range(0, frames + 1, width):
        graph.initializer.append(nh.from_array(np.array([pos], np.int64), f"query_pos_{pos}"))

    replace = {}
    for softmax in (n for n in graph.node if n.op_type == "Softmax"):
        # Recover both the ordinary score chain and the stabilized first layer,
        # which also subtracts the per-query maximum before softmax.
        local = {}

        def visit(value):
            if value in local:
                return True
            n = producer.get(value)
            if n is None:
                return False
            if n.op_type != "MatMul":
                if n.op_type not in {"Softmax", "Add", "Mul", "Sub", "ReduceMax"}:
                    return False
                # Visit both branches of the stabilized score calculation.
                parents = [visit(v) for v in n.input]
                if not any(parents):
                    return False
            local[n.output[0]] = n
            return True

        visit(softmax.output[0])
        qk, = (n for n in local.values() if n.op_type == "MatMul")
        mix, = (n for n in graph.node if softmax.output[0] in n.input)
        if mix.op_type != "MatMul" or mix.input[0] != softmax.output[0]:
            raise ValueError("Unrecognized attention output")
        nodes, outputs = [], []
        for pos in range(0, frames, width):
            query = f"{qk.output[0]}_query_{pos}"
            nodes.append(h.make_node("Slice", [qk.input[0], f"query_pos_{pos}", f"query_pos_{pos+width}", axis], [query]))
            remap = {qk.input[0]: query}
            for n in (*local.values(), mix):
                part = onnx.NodeProto()
                part.CopyFrom(n)
                part.name = f"{n.output[0]}_query_node_{pos}"
                part.input[:] = [remap.get(v, v) for v in n.input]
                out = n.output[0]
                remap[out] = f"{out}_part_{pos}"
                part.output[0] = remap[out]
                nodes.append(part)
            outputs.append(remap[mix.output[0]])
        nodes.append(h.make_node("Concat", outputs, [mix.output[0]], axis=2))
        replace[mix.name] = nodes
    if len(replace) != 13:
        raise ValueError("Expected 13 attention layers")
    nodes = [x for n in graph.node for x in replace.get(n.name, [n])]
    del graph.node[:]
    graph.node.extend(nodes)


def transformers(work, tables):
    for size in BUCKETS:
        model = onnx.load(work / "body512-stable/stage.onnx")
        g = model.graph
        project_heads(g, packed=False)
        resize(g, 512, size)
        set_positions(g, tables, size)
        if size >= 640:
            # Bound attention scratch space while retaining all keys in every query tile.
            width = {640: 320, 896: 224, 2048: 128}.get(size, 256)
            tile_attention(g, size, width)
            prune(g)
        yield f"transformer{size}", model


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", type=Path, required=True)
    args = parser.parse_args()
    project = args.source.resolve() / "indextts-android"
    work = project / ".work"
    output = work / "bridge/graphs"
    output.mkdir(parents=True, exist_ok=True)
    tables = positions(work)
    export_mnn(work, tables, output)
    save_shared(output, "transformer", transformers(work, tables))
    save_shared(output, "wavenet", ((f"wavenet{size}", tail(work, size)) for size in WINDOWS))
    vocoders = (("bigvgan_fused", "fused-dynamic"), ("bigvgan_fused184", "fused-184"))
    save_shared(output, "bigvgan", ((name, onnx.load(work / folder / "stage.onnx")) for name, folder in vocoders))


if __name__ == "__main__":
    main()
