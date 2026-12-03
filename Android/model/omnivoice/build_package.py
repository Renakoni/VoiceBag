"""Build VoiceBag release assets from the prepared omnivoice-android port.

Pass --model-catalog to rebuild only the bridge using a published models catalog.
The public QNN/ORT distribution is installed by the host.
"""
import argparse
import hashlib
import json
import os
import shutil
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parent
ANDROID = ROOT.parents[1]
RELEASES = "https://github.com/Renakoni/VoiceBag/releases/download"
RUNTIME_VERSION = 5
MODEL_VERSION = 1
ABI = "arm64-v8a"


def run(*args):
    subprocess.run([str(arg).replace("\\", "/") for arg in args], check=True)


def write_json(path, value):
    path.write_bytes((json.dumps(value, indent=2) + "\n").encode())
    return path


def archive(path, files):
    with ZipFile(path, "w") as output:
        for name, file in sorted(files.items()):
            entry = ZipInfo(name)
            entry.compress_type = ZIP_DEFLATED
            entry.file_size = file.stat().st_size
            with output.open(entry, "w") as target, file.open("rb") as source:
                shutil.copyfileobj(source, target, 1024 * 1024)
    return {name: file.stat().st_size for name, file in sorted(files.items())}


def build_models(port, release, imports):
    models = port / "models"
    manifest = json.loads((models / "manifest.json").read_bytes())
    if (manifest["sample_rate"], manifest["steps"], manifest["codec"]) != (24000, 32, "float32"):
        raise ValueError("Expected the validated 32-step Android export with FP32 Higgs")
    files = {name: models / name for name in manifest["sha256"]}
    encoders = {f"codec/{name}_encoder.onnx": files.pop(f"codec/{name}_encoder.onnx")
                for name in ("acoustic", "semantic", "quantizer")}
    notices = {"licenses/Higgs-LICENSE.txt": port / "third_party/Higgs-LICENSE",
               "licenses/Llama3-LICENSE.txt": ROOT / "licenses/Llama3-LICENSE.txt",
               "licenses/NOTICE.txt": ROOT / "licenses/NOTICE.txt"}
    packs = {}
    for group, members in (("weights", files), ("encoders", encoders)):
        if group == "weights":
            members["licenses/OmniVoice-LICENSE.txt"] = port / "third_party/OmniVoice-LICENSE"
        path = release / f"omnivoice-{group}-v{MODEL_VERSION}.zip"
        sizes = archive(path, members | notices)
        stage_import(path, imports)
        packs[group] = dict(url=f"{RELEASES}/{release.name}/{path.name}", bytes=path.stat().st_size, files=sizes)
    for name, source in notices.items():
        shutil.copyfile(source, release / Path(name).name)
    shutil.copyfile(port / "third_party/OmniVoice-LICENSE", release / "OmniVoice-LICENSE.txt")
    write_json(release / "model-sources.json", {
        "backbone": "https://huggingface.co/k2-fsa/OmniVoice",
        "exportSource": "https://github.com/k2-fsa/OmniVoice/tree/4d5ed0f0621507e8aebd4560bde316549e85c553",
        "codec": "https://huggingface.co/bosonai/higgs-audio-v2-tokenizer",
    })
    return write_json(release / "omnivoice-models.json", packs)


def stage_import(file, imports):
    link = imports / file.name
    link.unlink(missing_ok=True)
    try:
        os.link(file, link)
    except OSError:
        shutil.copyfile(file, link)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--sdk", type=Path, default=os.environ.get("ANDROID_HOME"))
    parser.add_argument("--model-catalog", type=Path)
    parser.add_argument("--shared-runtime", type=Path, required=True, help="Published shared QNN runtime ZIP")
    parser.add_argument("--catalog", type=Path, help="Also update the bundled bridge catalog")
    args = parser.parse_args()
    port, sdk, out = args.source.resolve(), args.sdk.resolve(), args.output.resolve()
    imports = out / "VoiceBoxImports"
    imports.mkdir(parents=True, exist_ok=True)
    catalog = args.model_catalog
    if catalog is None:
        models = out / "releases" / f"omnivoice-models-v{MODEL_VERSION}"
        models.mkdir(parents=True, exist_ok=True)
        catalog = build_models(port, models, imports)
    runtime = out / "releases" / f"omnivoice-runtime-v{RUNTIME_VERSION}"
    runtime.mkdir(parents=True, exist_ok=True)
    ndk = sdk / "ndk/28.2.13676358"
    cmake = sdk / "cmake/3.22.1/bin"
    build = ROOT / "build/native"
    shared_catalog = json.loads((ANDROID / "app/src/main/assets/shared-runtime.json").read_bytes())
    with ZipFile(args.shared_runtime) as shared:
        members = shared.infolist()
        inventory = {member.filename: member.file_size for member in members}
        if inventory != shared_catalog["files"] or len(members) != len(inventory):
            raise ValueError("Shared QNN archive inventory differs from the host catalog")
        ort = Path(shared.extract("libonnxruntime-qnn.so", build / "shared"))
    run(cmake / "cmake.exe", "-S", ROOT / "native", "-B", build, "-G", "Ninja",
        f"-DCMAKE_MAKE_PROGRAM={cmake}/ninja.exe", f"-DCMAKE_TOOLCHAIN_FILE={ndk}/build/cmake/android.toolchain.cmake",
        f"-DANDROID_ABI={ABI}", "-DANDROID_PLATFORM=android-31", "-DANDROID_STL=c++_shared",
        "-DCMAKE_BUILD_TYPE=Release", f"-DOMNI_PORT={port}", f"-DOMNI_ORT_LIBRARY={ort}")
    run(cmake / "cmake.exe", "--build", build)
    run(ANDROID / "gradlew.bat", "-p", ANDROID, ":model:omnivoice:bundleReleaseAar")
    classes = ROOT / "build/intermediates/aar_main_jar/release/syncReleaseLibJars/classes.jar"
    manifest = dict(contract=1, id="omnivoice", entry="dev.renakoni.voicebox.model.omnivoice.OmniEntry",
                    code="tasks.jar", abi=ABI, minSdk=31, minAppVersionCode=18, probeAcceleration=False)
    path = runtime / f"omnivoice-backend-v{RUNTIME_VERSION}-{ABI}.zip"
    with TemporaryDirectory(dir=ROOT / "build") as tmp:
        tmp = Path(tmp)
        run(sdk / "build-tools/37.0.0/d8.bat", "--min-api", "31", "--lib", sdk / "platforms/android-37.0/android.jar",
            "--output", tmp, classes)
        archive(tmp / "tasks.jar", {"classes.dex": tmp / "classes.dex"})
        libs = port / "third_party/android" / ABI
        llvm = ndk / "toolchains/llvm/prebuilt/windows-x86_64"
        strip = llvm / "bin/llvm-strip.exe"
        run(strip, "--strip-unneeded", build / "libvoicebox_omnivoice.so", "-o", tmp / "libvoicebox_omnivoice.so")
        run(strip, "--strip-unneeded", llvm / "sysroot/usr/lib/aarch64-linux-android/libc++_shared.so",
            "-o", tmp / "libc++_shared.so")
        sizes = archive(path, {"libc++_shared.so": tmp / "libc++_shared.so",
            "licenses/Android-NDK-NOTICE.txt": port / "third_party/Android-NDK-NOTICE",
            "licenses/ONNXRuntime-LICENSE.txt": port / "third_party/onnxruntime/LICENSE",
            "bridge.json": write_json(tmp / "bridge.json", manifest),
            "tasks.jar": tmp / "tasks.jar", "assets/models.json": catalog,
            "libvoicebox_omnivoice.so": tmp / "libvoicebox_omnivoice.so", "libQnnGpu.so": libs / "libQnnGpu.so",
            "licenses/Qualcomm-LICENSE.pdf": port / "third_party/qnn/LICENSE.pdf",
            "licenses/Qualcomm-NOTICE.txt": port / "third_party/qnn/NOTICE.txt",
            "licenses/Voicebox-LICENSE.txt": ANDROID.parent / "LICENSE"})
    sources = [ROOT / "build_package.py", ROOT / "build.gradle.kts"]
    for folder in (ROOT / "src", ROOT / "native", ROOT / "licenses", ANDROID / "bridge-api/src", ANDROID / "core/src"):
        sources.extend(file for file in folder.rglob("*") if file.is_file())
    source_files = {file.relative_to(ANDROID.parent).as_posix(): file for file in sources + [ANDROID.parent / "LICENSE"]}
    source_files["Android/model/omnivoice/licenses/OmniVoice-LICENSE.txt"] = port / "third_party/OmniVoice-LICENSE"
    archive(runtime / f"{runtime.name}-sources.zip", source_files)
    stage_import(path, imports)
    with path.open("rb") as stream:
        revision = hashlib.file_digest(stream, "sha256").hexdigest()
    encoders = json.loads(catalog.read_bytes())["encoders"]
    result = dict(manifest, format=2, version=RUNTIME_VERSION, displayName="OmniVoice", revision=revision,
        parts=[dict(url=f"{RELEASES}/{runtime.name}/{path.name}", bytes=path.stat().st_size, sha256=revision)],
        files=sizes, initialResourcePacks=[dict(id="encoders", titleKey="omnivoice_clone_encoders", bytes=encoders["bytes"])])
    asset = write_json(runtime / "omnivoice-runtime.json", result)
    if args.catalog:
        shutil.copyfile(asset, args.catalog)
    print(imports)


if __name__ == "__main__":
    main()
