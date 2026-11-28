"""Install reviewed V4 ONNX exports and tensor layouts into the GPT bridge assets."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil

import onnx

from add_generation_controls import speed


def write_json(path, value):
    path.write_bytes((json.dumps(value, indent=2, ensure_ascii=False) + "\n").encode("utf-8"))


def pin(path):
    with path.open("rb") as stream:
        return {"bytes": path.stat().st_size, "sha256": hashlib.file_digest(stream, "sha256").hexdigest()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("exports", type=Path)
    args = parser.parse_args()
    module = Path(__file__).resolve().parents[1]
    assets = module / "src/main/assets"
    templates = assets / "checkpoint-v4"
    templates.mkdir(exist_ok=True)
    official = assets / "official-runtime"
    names = ("reference-audio", "condition", "static", "dit", "dit-compact", "dit-stem",
             "dit-body", "dit-head", "dit-htp", "time")
    for role in names:
        name = f"v4-{role}.onnx"
        shutil.copyfile(args.exports / name, templates / name)
    condition = templates / "v4-condition.onnx"
    graph = onnx.load(condition, load_external_data=False)
    speed(graph, v5=True)
    onnx.save(graph, condition)

    layout = json.loads((args.exports / "layout.json").read_text())["groups"]
    turbo = json.loads((assets / "checkpoint-v5turbo/manifest.json").read_text())
    manifest = {"schema_version": 1, "architecture": "v4",
                "groups": [g for g in turbo["groups"] if g["file"].startswith("t2s_")],
                "files": {k: v for k, v in turbo["files"].items() if k.startswith(("mobile-", "t2s_"))}}
    manifest["groups"].append(dict(file="v4_sovits_fp32.bin", precision="fp32",
                                  tensors=layout["v5_sovits_fp16.bin"]))
    for role in names:
        name = f"v4-{role}.onnx"
        manifest["files"][name] = pin(templates / name)["sha256"]
    write_json(templates / "manifest.json", manifest)

    vocoder = "v4-vocoder-subpixel.onnx"
    weights = "v4_vocoder_fp32.bin"
    shutil.copyfile(args.exports / vocoder, official / vocoder)
    graph_pin, weights_pin = pin(official / vocoder), pin(args.exports / weights)
    write_json(official / "v4-vocoder.json", dict(file=weights, precision="fp32",
        tensors=layout["v5_vocoder_fp32.bin"], graph_sha256=graph_pin["sha256"], weights_sha256=weights_pin["sha256"]))
    lock_path = official / "resources.lock.json"
    lock = json.loads(lock_path.read_text())
    for name, value in ((vocoder, graph_pin), (weights, weights_pin)):
        lock["outputs"][f"v4-vocoder/{name}"] = [value]
    # Keep the existing formatting and pins for the shared and V5 resources.
    contents = lock_path.read_text(encoding="utf-8").rstrip()
    if '"v4-vocoder/' not in contents:
        entries = ",\n".join(f'    "{k}": {json.dumps(v)}' for k, v in lock["outputs"].items() if k.startswith("v4-vocoder/"))
        lock_path.write_bytes((contents[:contents.rfind("  }")].rstrip() + ",\n" + entries + "\n  }\n}\n").encode())
    else:
        for key in (f"v4-vocoder/{vocoder}", f"v4-vocoder/{weights}"):
            lines = contents.splitlines()
            index = next(i for i, line in enumerate(lines) if line.lstrip().startswith(f'"{key}":'))
            suffix = "," if lines[index].endswith(",") else ""
            lines[index] = f'    "{key}": {json.dumps(lock["outputs"][key])}{suffix}'
            contents = "\n".join(lines)
        lock_path.write_bytes((contents+"\n").encode())

    audit_path = module / "bridge-assets.json"
    audit = json.loads(audit_path.read_text())
    for path in list(templates.iterdir()) + [official / vocoder, official / "v4-vocoder.json",
                                            lock_path, assets / "official-models.json"]:
        audit[path.relative_to(assets).as_posix()] = pin(path)["sha256"]
    write_json(audit_path, dict(sorted(audit.items())))


if __name__ == "__main__":
    main()
