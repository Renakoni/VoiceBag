"""Check the host APK and independently built backend candidates. Uses only Python's standard library."""
import argparse
import hashlib
from io import BytesIO
import json
from pathlib import Path
import re
import runpy
import struct
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
ANDROID = ROOT / "Android"
MODEL_CLASSES = ("Ldev/renakoni/voicebox/model/", "Ldev/ming/local/", "Lai/onnxruntime/", "Lcom/qwen3/android/")
PARENT_CLASSES = ("Ldev/renakoni/voicebox/core/", "Ldev/renakoni/voicebox/bridge/", "Lkotlin/")
GPT_LIBS = {"libc++_shared.so", "libvoicebox_japanese.so", "libnative_decoder_loop.so",
            "libonnxruntime.so", "libonnxruntime4j_jni.so"}
MING_LIBS = {"libonnxruntime.so", "libming-synthesize.so", "libming-reference.so",
             "libming-ort.so", "libming-gpu-probe.so", "libming-mmla-neon.so", "libming-mmla-bf16.so",
             "libming-htp.so"}
MING_NOTICES = {"ONNXRuntime-LICENSE.txt", "ONNXRuntime-NOTICE.txt", "Khronos-OpenCL-LICENSE.txt", "Ming-THIRD-PARTY.txt",
                "Voicebox-LICENSE.txt", "pocketfft-LICENSE.txt"}
QWEN_LIBS = {"cpu/libqwen3_jni.so", "accelerated/libqwen3_jni.so", "accelerated/int8mm/libqwen3_jni.so",
             "libqwen3_cpu_features.so", "libqwen3_checkpoint.so"}
COSY_LIBS = {"libvoicebox_cosyvoice.so", "libMNN.so", "libMNN_CL.so", "libc++_shared.so",
             "libonnxruntime.so", "libcosyvoice_probe.so", "int8mm/libvoicebox_cosyvoice.so"}
COSY_NOTICES = {"ONNXRuntime-LICENSE.txt", "ONNXRuntime-NOTICE.txt",
                "cosyvoice.cpp-LICENSE.txt", "ggml-LICENSE.txt", "MNN-LICENSE.txt", "Voicebox-LICENSE.txt"}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def check_sources():
    dependencies = {"app": {"core"}, "core": {"bridge-api"}, "bridge-api": set(),
                    "model/gptsovits": {"core", "bridge-api"}, "model/ming": {"core", "bridge-api"},
                    "model/qwen3": {"core", "bridge-api"}, "model/voxcpm15": {"core", "bridge-api"},
                    "model/cosyvoice": {"core", "bridge-api"}, "model/omnivoice": {"core", "bridge-api"},
                    "model/indextts": {"core", "bridge-api"}}
    for name, allowed in dependencies.items():
        module = ANDROID / name
        gradle = (module / "build.gradle.kts").read_text(encoding="utf-8")
        projects = set(re.findall(r'project\(\s*":([^"]+)"\s*\)', gradle))
        require(not projects - allowed, f"{name} links disallowed projects: {projects - allowed}")
        if name.startswith("model/"):
            continue
        for path in (module / "src/main").rglob("*"):
            if path.suffix in {".kt", ".java"}:
                code = path.read_text(encoding="utf-8")
                require(not any(prefix[1:].replace("/", ".") in code for prefix in MODEL_CLASSES),
                        f"{path} references a backend implementation")


def dex_classes(data):
    # class_defs.class_idx -> type_ids.descriptor_idx -> string_ids.string_data_off.
    def u32(start):
        return struct.unpack_from("<I", data, start)[0]

    require(data.startswith(b"dex\n"), "Invalid DEX header")
    for i in range(u32(96)):
        type_id = u32(u32(100) + i * 32)
        string_id = u32(u32(68) + type_id * 4)
        start = u32(u32(60) + string_id * 4)
        while data[start] & 0x80:
            start += 1
        start += 1
        yield data[start:data.index(0, start)].decode("utf-8", errors="replace")


def definitions(archive):
    dex = [n for n in archive.namelist() if re.fullmatch(r"classes\d*\.dex", n)]
    require(dex, "Missing DEX")
    return {name for n in dex for name in dex_classes(archive.read(n))}


def verify_package(spec, data):
    backend = spec["id"]
    require(spec["format"] == 2 and spec["contract"] > 0 and spec["version"] and spec["displayName"],
            f"{backend}: invalid catalog")
    abi = spec["abi"]
    machine = {"arm64-v8a": 183, "x86_64": 62}[abi]
    with ZipFile(BytesIO(data)) as archive:
        sizes = {entry.filename: entry.file_size for entry in archive.infolist()}
        require(len(sizes) == len(archive.infolist()) and sizes == spec["files"], f"{backend}: file inventory differs")
        manifest = json.loads(archive.read("bridge.json"))
        require(str(manifest.get("version")) == str(spec["version"]), f"{backend}: embedded bridge version differs")
        keys = ("id", "contract", "entry", "code", "abi", "minAppVersionCode")
        require(all(manifest.get(key, 1) == spec.get(key, 1) for key in keys),
                f"{backend}: embedded bridge metadata differs")
        require(manifest.get("probeAcceleration", True) == spec.get("probeAcceleration", True),
                f"{backend}: embedded acceleration policy differs")
        dsp = set()
        if backend == "gptsovits":
            libs = GPT_LIBS
            audit = json.loads((ANDROID / "model/gptsovits/bridge-assets.json").read_bytes())
            assets = {"assets/" + path for path in audit}
        elif backend == "voxcpm15":
            require(abi == "arm64-v8a", "Expected VoxCPM ARM64 package")
            libs = {"libvoicebox_voxcpm15.so"}
            assets = {"assets/models.json", "licenses/GGML-LICENSE.txt", "licenses/VoxCPM.cpp-LICENSE.txt",
                      "licenses/VoxCPM.cpp-NOTICE.txt"} | {f"assets/steps/{n}.f32" for n in range(4, 31) if n != 10}
            if int(spec["version"]) >= 4:
                assets.update({"licenses/Khronos-OpenCL-LICENSE.txt", "licenses/ONNXRuntime-LICENSE.txt"})
            if int(spec["version"]) >= 5:
                assets.add("provider-probe.onnx")
            if int(spec["version"]) >= 6:
                libs.update({"int8mm/libvoicebox_voxcpm15.so", "libvox_cpu_features.so"})
        elif backend == "omnivoice":
            require(abi == "arm64-v8a", "Expected OmniVoice ARM64 package")
            libs = {"libvoicebox_omnivoice.so", "libc++_shared.so", "libQnnGpu.so"}
            assets = {"assets/models.json", "licenses/Android-NDK-NOTICE.txt", "licenses/ONNXRuntime-LICENSE.txt",
                      "licenses/Qualcomm-LICENSE.pdf", "licenses/Qualcomm-NOTICE.txt",
                      "licenses/Voicebox-LICENSE.txt"}
            packs = json.loads(archive.read("assets/models.json"))
            require(set(packs) == {"weights", "encoders"}, "Expected separate OmniVoice weights and cloning encoders")
        elif backend == "indextts":
            require(abi == "arm64-v8a" and spec["contract"] == 2, "Expected the IndexTTS ARM64 bridge contract")
            libs = {"libvoicebox_indextts.so", "fp16/libvoicebox_indextts.so", "libindextts_features.so",
                    "libMNN.so", "libMNN_CL.so", "libsoxr.so", "libonnxruntime.so", "libc++_shared.so"}
            notices = {"Android-NDK-NOTICE.txt", "MNN-LICENSE.txt", "ONNXRuntime-LICENSE.txt", "ONNXRuntime-NOTICE.txt",
                       "Qualcomm-LICENSE.pdf", "Qualcomm-NOTICE.txt", "IndexTTS-LICENSE.txt", "IndexTTS-NOTICE.txt",
                       "BigVGAN-LICENSE.txt", "CAMPPlus-LICENSE.txt", "W2V-BERT-LICENSE.txt",
                       "audio.cpp-LICENSE.txt", "ggml-LICENSE.txt", "sentencepiece-LICENSE.txt", "cJSON-LICENSE.txt",
                       "libyaml-LICENSE.txt", "soxr-LICENSE.txt", "soxr-LGPL.txt", "Voicebox-LICENSE.txt"}
            assets = {"assets/models.json"} | {f"licenses/{name}" for name in notices}
            packs = json.loads(archive.read("assets/models.json"))["packs"]
            require(set(packs) == {"weights", "htp", "encoders"}
                    and [part["id"] for part in spec.get("initialResourcePacks", [])] == ["encoders"],
                    "Unexpected IndexTTS resource layout")
            require(not any(name.endswith(".ctx.onnx") for name in packs["htp"]),
                    "IndexTTS device contexts must be generated on-device")
        elif backend == "cosyvoice":
            require(abi == "arm64-v8a", "Expected CosyVoice ARM64 package")
            libs = COSY_LIBS
            assets = {"assets/models.json", "assets/htp.json"} | {f"licenses/{name}" for name in COSY_NOTICES}
            check_catalog = runpy.run_path(str(ANDROID / "model/cosyvoice/build_package.py"))["check_model_catalog"]
            check_catalog(json.loads(archive.read("assets/models.json")), json.loads(archive.read("assets/htp.json")))
            require(not spec.get("optionalResourcePacks")
                    and [part["id"] for part in spec.get("initialResourcePacks", [])] == ["encoders"],
                    "CosyVoice Models requires the cloning encoders")
        elif backend == "qwen3":
            require(abi == "arm64-v8a", "Expected Qwen ARM64 package")
            libs = QWEN_LIBS
            dsp = {f"accelerated/libggml-htp-v{arch}.so" for arch in (73, 75, 79, 81, 85)}
            assets = {"assets/checkpoint-layout.json", "assets/checkpoint-metadata.bin"} | {
                f"licenses/{name}-LICENSE.txt" for name in ("qwentts", "ggml", "Qwen3-TTS", "VoiceBox")}
        else:
            require(abi == "arm64-v8a", "Expected Ming ARM64 package")
            libs = MING_LIBS
            assets = {"provider-probe.onnx"} | {f"licenses/{name}" for name in MING_NOTICES}
        expected = libs | assets | dsp | {"bridge.json", spec["code"]}
        require(set(sizes) == expected, f"{backend}: unexpected or missing payloads {set(sizes) ^ expected}")
        for name in libs:
            with archive.open(name) as library:
                elf = library.read(20)
            require(elf[:6] == b"\x7fELF\x02\x01" and struct.unpack_from("<H", elf, 18)[0] == machine,
                    f"{name}: wrong native ABI")
        with ZipFile(BytesIO(archive.read(spec["code"]))) as jar:
            require(all(re.fullmatch(r"classes\d*\.dex", name) for name in jar.namelist()),
                    f"{backend}: unexpected DEX JAR member")
            classes = definitions(jar)
        require("L" + spec["entry"].replace(".", "/") + ";" in classes, f"{backend}: missing entry")
        owned = {"ming": ("Ldev/renakoni/voicebox/model/ming/", "Ldev/ming/local/"),
                 "gptsovits": ("Ldev/renakoni/voicebox/model/gptsovits/", "Lai/onnxruntime/"),
                 "qwen3": ("Ldev/renakoni/voicebox/model/qwen3/", "Lcom/qwen3/android/"),
                 "voxcpm15": ("Ldev/renakoni/voicebox/model/voxcpm15/",),
                 "omnivoice": ("Ldev/renakoni/voicebox/model/omnivoice/",),
                 "cosyvoice": ("Ldev/renakoni/voicebox/model/cosyvoice/",),
                 "indextts": ("Ldev/renakoni/voicebox/model/indextts/",)}
        forbidden = PARENT_CLASSES + tuple(prefix for owner, prefixes in owned.items() if owner != backend for prefix in prefixes)
        require(not any(name.startswith(forbidden) for name in classes), f"{backend}: duplicate or foreign classes")
    return dict(abi=abi, bytes=len(data), classes=len(classes), assets=len(assets))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("apk", "gpt", "ming", "qwen3"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--voxcpm15", type=Path, help="VoxCPM bridge for APKs that offer VoxCPM 1.5")
    parser.add_argument("--omnivoice", type=Path, help="OmniVoice bridge for APKs that offer OmniVoice")
    parser.add_argument("--indextts", type=Path, help="IndexTTS bridge for APKs that offer IndexTTS-2.5")
    parser.add_argument("--cosyvoice", type=Path, help="CosyVoice bridge for APKs that offer CosyVoice3")
    parser.add_argument("--shared-runtime", type=Path, help="Published shared QNN archive")
    parser.add_argument("--mapping", type=Path, help="R8 mapping.txt from this APK's build")
    args = parser.parse_args()
    check_sources()
    with ZipFile(args.apk) as app:
        members = app.infolist()
        require(len(members) == len(set(app.namelist())), "APK contains duplicate paths")
        host = definitions(app)
        require(not any(name.startswith(MODEL_CLASSES) for name in host), "Host defines backend classes")
        if args.mapping:
            for line in args.mapping.read_text(encoding="utf-8").splitlines():
                if line.endswith(":") and " -> " in line:
                    original = "L" + line.split(" -> ", 1)[0].replace(".", "/") + ";"
                    require(not original.startswith(MODEL_CLASSES), "Host R8 mapped a backend class: " + original)
        native = {Path(n).name for n in app.namelist() if n.startswith("lib/")}
        require(not (native & ((GPT_LIBS - {"libc++_shared.so"}) | {Path(n).name for n in QWEN_LIBS})
                     or native & {Path(n).name for n in COSY_LIBS - {"libc++_shared.so"}}
                     or native & {"libvoicebox_indextts.so", "libindextts_features.so", "libsoxr.so"}
                     or native & {"libvoicebox_omnivoice.so", "libvoicebox_voxcpm15.so", "libvox_cpu_features.so", "libonnxruntime-qnn.so"}
                     or any(n.startswith(("libming-", "libggml-htp-", "libQnn")) for n in native)),
                "Host includes backend native code")
        require(not any(entry.filename.startswith("assets/backend-packages/") for entry in members),
                "Host bundles bridge packages")
        host_abis = {n.split("/")[1] for n in app.namelist() if n.startswith("lib/") and n.endswith(".so")}
        report = {"host_classes": len(host)}
        if "assets/shared-runtime.json" in app.namelist():
            shared = json.loads(app.read("assets/shared-runtime.json"))
            check_libraries = runpy.run_path(str(ANDROID / "model/build_shared_runtime.py"))["check_runtime_libraries"]
            check_libraries(shared["files"].keys())
            if args.shared_runtime is not None:
                require(args.shared_runtime.stat().st_size == shared["bytes"], "Shared runtime archive size differs")
                with ZipFile(args.shared_runtime) as distribution:
                    sizes = {entry.filename: entry.file_size for entry in distribution.infolist()}
                    require(len(sizes) == len(distribution.infolist()) and sizes == shared["files"],
                            "Shared runtime file inventory differs")
        weights = json.loads(app.read("assets/qwen3-models.json"))
        require(set(weights) == {"qwen-talker-0.6b-base-Q4_K_M.gguf", "qwen-tokenizer-12hz-F32.gguf"},
                "Qwen requires exactly the Q4 Talker and F32 codec")
        packages = {"gptsovits": args.gpt, "ming": args.ming, "qwen3": args.qwen3}
        if "assets/bridges/voxcpm15.json" in app.namelist():
            require(args.voxcpm15, "Pass --voxcpm15 for this APK")
            packages["voxcpm15"] = args.voxcpm15
        if "assets/bridges/cosyvoice.json" in app.namelist():
            require(args.cosyvoice, "Pass --cosyvoice for this APK")
            packages["cosyvoice"] = args.cosyvoice
        if "assets/bridges/omnivoice.json" in app.namelist():
            require(args.omnivoice, "Pass --omnivoice for this APK")
            packages["omnivoice"] = args.omnivoice
        if "assets/bridges/indextts.json" in app.namelist():
            require(args.indextts, "Pass --indextts for this APK")
            packages["indextts"] = args.indextts
        for backend, path in packages.items():
            spec = json.loads(app.read(f"assets/bridges/{backend}.json"))
            require(spec["id"] == backend, "Backend catalog misidentified")
            data = path.read_bytes()
            parts = spec["parts"]
            require(len(parts) == 1 and parts[0]["bytes"] == len(data), f"{backend}: catalog package size differs")
            if backend not in {"voxcpm15", "cosyvoice", "omnivoice", "indextts"}:
                require(hashlib.sha256(data).hexdigest() == parts[0]["sha256"], f"{backend}: catalog package checksum differs")
            url = parts[0]["url"]
            require(url.startswith("https://") and url.rsplit("/", 1)[-1] == path.name,
                    f"{backend}: catalog URL differs")
            require(host_abis == {spec["abi"]}, f"{backend}: APK and bridge ABIs differ")
            require(not any(Path(entry.filename).name == path.name or
                            (entry.file_size == len(data) and app.read(entry) == data) for entry in members),
                    f"{backend}: downloadable package is bundled in the APK")
            report[backend] = verify_package(spec, data)
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
