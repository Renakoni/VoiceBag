#!/usr/bin/env python3
"""Run the CosyVoice local HTTP API a few times and print RTF summaries.

Usage on a host with the phone attached:
    adb forward tcp:16580 tcp:16580
    python3 tools/benchmark_cosyvoice_api.py --backend WEBGPU --text "你好，很高兴见到你。" --runs 3
    python3 tools/benchmark_cosyvoice_api.py --backend CPU --text ... --runs 1

Enable "本地 API" (local API) in VoiceBag settings first (default port 16580).
The script only reads /status and calls /infer; it never uploads anything.
"""

import argparse
import json
import struct
import sys
import time
import urllib.parse
import urllib.request


def get_json(base, path, timeout=10):
    with urllib.request.urlopen(base + path, timeout=timeout) as response:
        return json.loads(response.read().decode())


def wav_duration(data):
    if data[:4] != b"RIFF":
        return None
    channels = struct.unpack("<H", data[22:24])[0]
    rate = struct.unpack("<I", data[24:28])[0]
    bits = struct.unpack("<H", data[34:36])[0]
    size = struct.unpack("<I", data[40:44])[0]
    return size / (rate * channels * bits / 8)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", default="http://127.0.0.1:16580")
    parser.add_argument("--backend", default="WEBGPU", choices=["WEBGPU", "CPU"])
    parser.add_argument("--text", required=True)
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--timeout", type=float, default=900)
    parser.add_argument("--model-id")
    parser.add_argument("--variant")
    parser.add_argument("--backend-id")
    parser.add_argument("--language")
    args = parser.parse_args()

    try:
        get_json(args.base, "/health")
    except Exception as error:  # noqa: BLE001
        print(f"local API is not reachable at {args.base}: {error}", file=sys.stderr)
        return 2

    results = []
    for index in range(args.runs):
        query = {"backend": args.backend, "text": args.text}
        for key, value in (("modelId", args.model_id), ("variant", args.variant),
                           ("backendId", args.backend_id), ("language", args.language)):
            if value:
                query[key] = value
        url = args.base + "/infer?" + urllib.parse.urlencode(query)
        started = time.time()
        try:
            with urllib.request.urlopen(url, timeout=args.timeout) as response:
                data = response.read()
        except Exception as error:  # noqa: BLE001
            print(json.dumps({"run": index + 1, "error": str(error)}, ensure_ascii=False))
            continue
        wall = time.time() - started
        audio = wav_duration(data)
        state = get_json(args.base, "/status")["state"]
        entry = {
            "run": index + 1,
            "backend": args.backend,
            "runtime": state.get("runtimeLabel"),
            "wallMs": round(wall * 1000),
            "audioSeconds": round(audio, 3) if audio else None,
            "wallRtf": round(wall / audio, 4) if audio else None,
            "reportedInferenceRtf": state.get("inferenceRtf"),
            "generationDurationMs": state.get("generationDurationMs"),
            "errorCode": state.get("errorCode"),
        }
        results.append(entry)
        print(json.dumps(entry, ensure_ascii=False), flush=True)

    ok = [entry["wallRtf"] for entry in results if entry.get("wallRtf")]
    if ok:
        print(json.dumps({"summary": {"runs": len(results), "success": len(ok),
                                       "minWallRtf": min(ok), "maxWallRtf": max(ok)}}))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
