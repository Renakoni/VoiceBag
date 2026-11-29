"""Export VoxCPM 1.5 HTP timestep embeddings without rebuilding the velocity graph."""

import argparse
from pathlib import Path
import sys

import numpy as np
from safetensors import safe_open
import torch


@torch.inference_mode()
def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True, help="Validated voxcpm-android directory")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    weights_dir = args.source.parent / "origin"
    sys.path.insert(0, str(args.source.parent / "VoxCPM/src"))
    from voxcpm.model.voxcpm import VoxCPMConfig
    from voxcpm.modules.locdit.local_dit import VoxCPMLocDiT

    config = VoxCPMConfig.model_validate_json((weights_dir / "config.json").read_text(encoding="utf-8"))
    cfg = config.lm_config.model_copy(deep=True)
    cfg.num_hidden_layers = config.dit_config.num_layers
    cfg.kv_channels = config.dit_config.kv_channels
    cfg.vocab_size = 0
    estimator = VoxCPMLocDiT(cfg).eval()
    prefix = "feat_decoder.estimator."
    with safe_open(str(weights_dir / "model.safetensors"), framework="pt") as weights:
        estimator.load_state_dict({
            key[len(prefix):]: weights.get_tensor(key) for key in weights.keys() if key.startswith(prefix)
        })
    estimator = estimator.cuda().bfloat16()
    args.output.mkdir(parents=True, exist_ok=True)
    for steps in range(4, 31):
        # Match the original CUDA BF16 schedule. CFG-Zero* skips its first evaluation.
        ts = torch.linspace(1, 0, steps + 1, device="cuda", dtype=torch.bfloat16)
        ts = ts + (torch.cos(torch.pi / 2 * ts) - 1 + ts)
        t, dt = ts[0], ts[0] - ts[1]
        times, deltas = [], []
        for step in range(1, steps + 1):
            if step > 1:
                t_in = t.expand(2)
                embedding = estimator.time_mlp(estimator.time_embeddings(t_in))
                embedding += estimator.delta_time_mlp(estimator.time_embeddings(t_in * 0))
                times.append(embedding[0].float().cpu().numpy())
                deltas.append(dt.item())
            t = t - dt
            if step < steps:
                dt = t - ts[step + 1]
        time_data = np.asarray(times, dtype="<f4").tobytes()
        delta_data = np.asarray(deltas, dtype="<f4").tobytes()
        if steps == 10:
            flow = args.source / "models/flow"
            if time_data != (flow / "time.f32").read_bytes() or delta_data != (flow / "dt.f32").read_bytes():
                raise ValueError("The generated 10-step schedule differs from the validated HTP model")
        else:
            (args.output / f"{steps}.f32").write_bytes(time_data + delta_data)


if __name__ == "__main__":
    main()
