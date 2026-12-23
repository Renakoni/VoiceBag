"""Export only the tensors consumed by the IndexTTS-2.5 speech generator."""
import argparse
from pathlib import Path

import gguf
import numpy as np
import torch


def export(checkpoint: Path, output: Path):
    weights = torch.load(checkpoint, mmap=True, weights_only=True, map_location="cpu")
    writer = gguf.GGUFWriter(output, "index_tts2")
    for name, tensor in sorted(weights.items()):
        if not name.startswith(("gpt.h.", "gpt.ln_f.", "final_norm.", "lang_embedding.", "mel_embedding.",
                                "mel_head.", "mel_pos_embedding.", "spk_emb_proj.", "text_embedding.",
                                "text_pos_embedding.")):
            continue
        # Match the aligned GGML model. Keep speaker projection, norms and biases in F32.
        dtype = np.float16 if tensor.ndim == 2 and not name.startswith("spk_emb_proj.") else np.float32
        writer.add_tensor(name, tensor.numpy().astype(dtype, copy=False))
    writer.write_header_to_file()
    writer.write_kv_data_to_file()
    writer.write_tensors_to_file()
    writer.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkpoint", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    export(args.checkpoint, args.output)
