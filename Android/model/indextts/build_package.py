"""Build the arm64 IndexTTS-2.5 bridge, download catalog and VoiceBoxImports.

--source points at IndexTTS-2.5 with origin/, ref/audio.cpp and indextts-android.
Its .work/bridge directory contains mnn-sdk/include and libs/ with arm64 MNN and ORT.
Use --model-catalog with indextts-models.json to build just the bridge. For a model
release, first prepare .work/bridge/gpt.gguf and graphs/ with the export scripts.
The host installs the shared QNN libraries separately.
Supply --catalog to update the host asset before building the APK.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parent
ANDROID = ROOT.parents[1]
ABI = "arm64-v8a"
RELEASE = "https://github.com/Renakoni/VoiceBag/releases/download"
RUNTIME_TAG = "indextts-runtime-v2"
MODELS_TAG = "indextts-models-v2"
RUNTIME_LIBS = (
    "libc++_shared.so", "libMNN.so", "libMNN_CL.so", "libonnxruntime.so",
)
MODEL_NOTICES = ("BigVGAN-LICENSE.txt", "CAMPPlus-LICENSE.txt", "W2V-BERT-LICENSE.txt")
NOTICES = ("MNN-LICENSE.txt", "ONNXRuntime-LICENSE.txt", "ONNXRuntime-NOTICE.txt",
           "Qualcomm-LICENSE.pdf", "Qualcomm-NOTICE.txt")


def run(*args):
    subprocess.run([arg.as_posix() if isinstance(arg, Path) else str(arg) for arg in args], check=True)


def json_bytes(value):
    return (json.dumps(value, indent=2, ensure_ascii=False) + "\n").encode()


def digest(path):
    with path.open("rb") as data:
        return hashlib.file_digest(data, "sha256").hexdigest()


def zip_files(path, files):
    with ZipFile(path, "w") as archive:
        for name, source in sorted(files.items()):
            entry = ZipInfo(name)
            entry.compress_type = ZIP_DEFLATED
            with archive.open(entry, "w") as output, source.open("rb") as data:
                shutil.copyfileobj(data, output)


def stage(source, target):
    if target.exists() and target.samefile(source):
        return
    target.unlink(missing_ok=True)
    try:
        os.link(source, target)
    except OSError:
        shutil.copyfile(source, target)


def stage_models(source, imports, release):
    project = source / "indextts-android"
    work = project / ".work"
    mnn = source / "ref/IndexTTS-2.5-mnn"
    # Each upstream checkpoint contains one contiguous little-endian float32 matrix.
    emotions = work / "bridge/emotions.f32"
    with emotions.open("wb") as data:
        for name, width in (("feat1", 192), ("feat2", 1280)):
            with ZipFile(source / "origin" / f"{name}.pt") as checkpoint:
                values = checkpoint.read(f"{name}/data/0")
                if checkpoint.read(f"{name}/byteorder") != b"little" or len(values) != 73 * width * 4:
                    raise ValueError(f"Unexpected IndexTTS emotion matrix: {name}")
                data.write(values)

    tokenizer = "multilingual_zh_ja_yue_char_del.tiktoken"
    graphs = work / "bridge/graphs"
    groups = {
        "weights": {
            "gpt.gguf": work / "bridge/gpt.gguf",
            "emotions.f32": emotions,
            tokenizer: source / "origin" / tokenizer,
            "semantic_codec_decode_fp32.mnn": mnn / "semantic_codec_decode_fp32.mnn",
            "length_regulator_fp32.mnn": mnn / "length_regulator_fp32.mnn",
            "cfm_estimator_fp32.mnn": graphs / "cfm_estimator_fp32.mnn",
            "bigvgan_fused.onnx": graphs / "bigvgan_fused.onnx",
            "bigvgan.weights": graphs / "bigvgan.weights",
        },
        "htp": {
            **{p.name: p for stem in ("transformer", "wavenet") for p in sorted(graphs.glob(stem + "*.onnx"))
               if p.stem.removeprefix(stem).isdigit()},
            "transformer.weights": graphs / "transformer.weights",
            "wavenet.weights": graphs / "wavenet.weights",
            "bigvgan_fused184.onnx": graphs / "bigvgan_fused184.onnx",
        },
        "encoders": {name: mnn / name for name in ("campplus_fp32.mnn", "semantic_model_fp16.mnn", "emo_vec_fp16.mnn")},
    }
    packs = {}
    for group, paths in groups.items():
        files = {}
        for name, path in paths.items():
            if not 0 < path.stat().st_size < 2**31:
                raise ValueError(f"Invalid release asset size: {path}")
            asset = "indextts25-v2-" + name
            stage(path, imports / asset)
            stage(path, release / asset)
            files[name] = dict(url=f"{RELEASE}/{MODELS_TAG}/{asset}", bytes=path.stat().st_size, sha256=digest(path))
        packs[group] = files
    catalog = release / "indextts-models.json"
    catalog.write_bytes(json_bytes(dict(version="v2", packs=packs)))
    model_notices(source, release)
    return catalog


def model_notices(source, release):
    shutil.copyfile(source / "origin/LICENSE", release / "IndexTTS-LICENSE.txt")
    shutil.copyfile(ROOT / "NOTICE.txt", release / "IndexTTS-NOTICE.txt")
    for name in MODEL_NOTICES:
        shutil.copyfile(ROOT / "licenses" / name, release / name)
    (release / "model-sources.json").write_bytes(json_bytes({
        "model": "https://huggingface.co/IndexTeam/IndexTTS-2.5",
        "implementation": "https://github.com/index-tts/index-tts/tree/d9e41aac89fd00b3d71497fddb287b7f24613712",
        "mnn": "https://huggingface.co/yunfengwang/IndexTTS-2.5-mnn",
        "flow": "https://huggingface.co/yunfengwang/IndexTTS-2.5-onnx",
        "semanticEncoder": "https://huggingface.co/facebook/w2v-bert-2.0",
        "speakerEncoder": "https://huggingface.co/funasr/campplus",
        "vocoder": "https://huggingface.co/nvidia/bigvgan_v2_22khz_80band_256x",
    }))


def build_native(source, sdk, ort_include, variant, arch):
    audio = source / "ref/audio.cpp"
    work = source / "indextts-android/.work/bridge"
    tools = sdk / "cmake/3.22.1/bin"
    ndk = sdk / "ndk/28.2.13676358"
    build = ROOT / "build" / variant
    run(tools / "cmake.exe", "-S", ROOT / "native", "-B", build, "-G", "Ninja",
        f"-DCMAKE_MAKE_PROGRAM={tools.as_posix()}/ninja.exe",
        f"-DCMAKE_TOOLCHAIN_FILE={ndk.as_posix()}/build/cmake/android.toolchain.cmake",
        f"-DANDROID_ABI={ABI}", "-DANDROID_PLATFORM=android-30", "-DANDROID_STL=c++_shared",
        "-DCMAKE_BUILD_TYPE=Release", f"-DAUDIOCPP={audio.as_posix()}",
        f"-DMNN_INCLUDE={work.as_posix()}/mnn-sdk/include", f"-DORT_INCLUDE={ort_include.as_posix()}",
        f"-DRUNTIME={work.as_posix()}/libs", f"-DGGML_CPU_ARM_ARCH={arch}")
    run(tools / "cmake.exe", "--build", build, "--parallel", "6", "--target", "voicebox_indextts", "indextts_features")
    return build, ndk / "toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-strip.exe"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--ort-include", type=Path, required=True)
    parser.add_argument("--sdk", type=Path, default=os.environ.get("ANDROID_HOME"))
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--model-catalog", type=Path)
    parser.add_argument("--catalog", type=Path)
    args = parser.parse_args()
    source, output, sdk = args.source.resolve(), args.output.resolve(), args.sdk.resolve()
    imports = output / "VoiceBoxImports"
    runtime = output / "releases" / RUNTIME_TAG
    imports.mkdir(parents=True, exist_ok=True)
    runtime.mkdir(parents=True, exist_ok=True)
    catalog = args.model_catalog
    if catalog is None:
        models = output / "releases" / MODELS_TAG
        models.mkdir(parents=True, exist_ok=True)
        catalog = stage_models(source, imports, models)
    encoders = json.loads(catalog.read_bytes())["packs"]["encoders"]
    encoder_bytes = sum(file["bytes"] for file in encoders.values())
    audio = source / "ref/audio.cpp"
    libs = source / "indextts-android/.work/bridge/libs"
    build, strip = build_native(source, sdk, args.ort_include.resolve(), "portable", "")
    fp16, _ = build_native(source, sdk, args.ort_include.resolve(), "asimdhp", "armv8-a+fp16")
    run(ANDROID / "gradlew.bat", "-p", ANDROID, ":model:indextts:bundleReleaseAar")
    adapter = ROOT / "build/intermediates/aar_main_jar/release/syncReleaseLibJars/classes.jar"
    sources = [ROOT / "build.gradle.kts", ROOT / "build_package.py", ROOT / "export_gpt.py",
               ROOT / "export_graphs.py", ROOT / "prepare_graphs.py", ROOT / "NOTICE.txt"]
    for folder in ("src", "native", "patches", "licenses"):
        sources.extend(file for file in (ROOT / folder).rglob("*") if file.is_file())
    source_digest = hashlib.sha256()
    for path in sorted(sources):
        source_digest.update(path.relative_to(ROOT).as_posix().encode() + b"\0" + path.read_bytes().replace(b"\r\n", b"\n"))
    manifest = dict(contract=2, version=2, id="indextts", entry="dev.renakoni.voicebox.model.indextts.IndexEntry",
                    code="tasks.jar", abi=ABI, minAppVersionCode=19,
                    sourceCommit=subprocess.check_output(["git", "-C", audio, "rev-parse", "HEAD"], text=True).strip(),
                    adapterSourceSha256=source_digest.hexdigest())
    archive = runtime / f"indextts-backend-v2-{ABI}.zip"
    with TemporaryDirectory(dir=ROOT / "build") as temporary:
        temp = Path(temporary)
        run(sdk / "build-tools/37.0.0/d8.bat", "--min-api", "30",
            "--lib", sdk / "platforms/android-37.0/android.jar", "--output", temp, adapter)
        jar = temp / "tasks.jar"
        zip_files(jar, {"classes.dex": temp / "classes.dex"})
        (temp / "bridge.json").write_bytes(json_bytes(manifest))
        files = {"bridge.json": temp / "bridge.json", "tasks.jar": jar, "assets/models.json": catalog}
        files.update({name: libs / name for name in RUNTIME_LIBS})
        optimized = "fp16/libvoicebox_indextts.so"
        (temp / "fp16").mkdir()
        run(strip, "--strip-unneeded", fp16 / "libvoicebox_indextts.so", "-o", temp / optimized)
        files[optimized] = temp / optimized
        for name in ("libvoicebox_indextts.so", "libsoxr.so", "libindextts_features.so"):
            run(strip, "--strip-unneeded", build / name, "-o", temp / name)
            files[name] = temp / name
        files.update({f"licenses/{name}": libs / "licenses" / name for name in NOTICES})
        files.update({f"licenses/{name}": ROOT / "licenses" / name for name in MODEL_NOTICES})
        soxr = ANDROID / "core/src/main/cpp/third_party/soxr"
        files.update({
            "licenses/Android-NDK-NOTICE.txt": sdk / "ndk/28.2.13676358/NOTICE",
            "licenses/IndexTTS-LICENSE.txt": source / "origin/LICENSE",
            "licenses/IndexTTS-NOTICE.txt": ROOT / "NOTICE.txt",
            "licenses/audio.cpp-LICENSE.txt": audio / "LICENSE",
            "licenses/ggml-LICENSE.txt": audio / "external/ggml/LICENSE",
            "licenses/sentencepiece-LICENSE.txt": audio / "external/sentencepiece/LICENSE",
            "licenses/cJSON-LICENSE.txt": audio / "external/cJSON/LICENSE",
            "licenses/libyaml-LICENSE.txt": audio / "external/libyaml/License",
            "licenses/soxr-LICENSE.txt": soxr / "LICENCE",
            "licenses/soxr-LGPL.txt": soxr / "COPYING.LGPL",
            "licenses/Voicebox-LICENSE.txt": ANDROID.parent / "LICENSE",
        })
        zip_files(archive, files)
        sizes = {name: path.stat().st_size for name, path in sorted(files.items())}

    # Include the bridge contract, host helpers and the linked libsoxr sources.
    sources.append(ANDROID.parent / "LICENSE")
    for module in ("bridge-api", "core"):
        sources.extend(file for file in (ANDROID / module / "src/main").rglob("*") if file.is_file())
    source_files = {file.relative_to(ANDROID.parent).as_posix(): file for file in sources}
    source_files["Android/model/indextts/IndexTTS-LICENSE.txt"] = source / "origin/LICENSE"
    source_files["Android/model/indextts/audio.cpp-LICENSE.txt"] = audio / "LICENSE"
    zip_files(runtime / f"{RUNTIME_TAG}-sources.zip", source_files)
    stage(archive, imports / archive.name)
    revision = digest(archive)
    spec = dict(manifest, format=2, displayName="IndexTTS-2.5", revision=revision,
                parts=[dict(url=f"{RELEASE}/{RUNTIME_TAG}/{archive.name}", bytes=archive.stat().st_size, sha256=revision)],
                files=sizes, initialResourcePacks=[dict(id="encoders", titleKey="indextts_clone_encoders", bytes=encoder_bytes)])
    (runtime / "indextts-runtime.json").write_bytes(json_bytes(spec))
    if args.catalog:
        args.catalog.write_bytes(json_bytes(spec))
    print(f"Ready: {imports}")


if __name__ == "__main__":
    main()
