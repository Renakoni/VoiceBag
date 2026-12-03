"""Build the CosyVoice Bridge, Release assets and offline-installable VoiceBoxImports.

The prepared source must have its pinned .work C++ checkouts, MNN headers and
runtime libraries. Use --model-catalog for a runtime-only release or --models
to package the model data as well.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from tempfile import TemporaryDirectory
from urllib.parse import urlsplit
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo


ROOT = Path(__file__).resolve().parent
ANDROID = ROOT.parents[1]
ABI = "arm64-v8a"
RELEASE_BASE = "https://github.com/Renakoni/VoiceBag/releases/download"
RUNTIME_VERSION = 7
RUNTIME_TAG = f"cosyvoice-runtime-v{RUNTIME_VERSION}"
MODELS_TAG = "cosyvoice-models-v1"
COSY_REVISION = "81ce60cd682ff44b8ab4a9226c097b4aff64d1f6"
GGML_REVISION = "d9fe7bff3d2bf4d077e25c654486d02c321734aa"
RUNTIMES = (
    "libc++_shared.so", "libMNN.so", "libMNN_CL.so", "libonnxruntime.so",
)
MODELS = {
    "weights": (
        "model.gguf",
        "acoustic/flow-conditioner-offline.onnx", "acoustic/flow-conditioner-stream.onnx",
        "acoustic/flow.cfg-student-2step.batch1.fp16.mnn", "acoustic/flow.cfg-student-2step.batch1.fp16.mnn.weight",
        "acoustic/flow-noise.f32", "acoustic/hift-noise.f32", "acoustic/hift.onnx", "acoustic/hift-prefix.onnx",
        "acoustic/hift-post.onnx", "acoustic/hift-decoder-dynamic.onnx",
    ),
    "reference": ("reference.wav", "reference.txt", "prompt.gguf"),
    "encoders": ("speech_tokenizer_v3.onnx", "campplus.onnx"),
}
NOTICES = ("ONNXRuntime-LICENSE.txt", "ONNXRuntime-NOTICE.txt")


def run(*args):
    subprocess.run([Path(arg).as_posix() if isinstance(arg, Path) else str(arg) for arg in args], check=True)


def json_bytes(value):
    return (json.dumps(value, indent=2) + "\n").encode("utf-8")


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def zip_files(path, files):
    with ZipFile(path, "w") as archive:
        for name, source in sorted(files.items()):
            entry = ZipInfo(name)
            entry.compress_type = ZIP_DEFLATED
            entry.file_size = source.stat().st_size
            with archive.open(entry, "w") as output, source.open("rb") as data:
                shutil.copyfileobj(data, output)


def stage_file(source, target):
    if target.exists() and target.samefile(source):
        return
    target.unlink(missing_ok=True)
    try:
        os.link(source, target)
    except OSError:
        shutil.copyfile(source, target)


def release_directory(output, url):
    parsed = urlsplit(url)
    tag = parsed.path.rstrip("/").rsplit("/", 1)[-1]
    if parsed.scheme != "https" or not parsed.netloc or parsed.query or parsed.fragment or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]*", tag):
        raise ValueError(f"Expected an HTTPS Release asset base URL: {url}")
    return output / "releases" / tag


def tracked_sources(checkout, prefix):
    names = subprocess.check_output(["git", "-C", checkout, "ls-files", "-z"]).decode("utf-8").split("\0")
    return {f"{prefix}/{name}": checkout / name for name in names if name and (checkout / name).is_file()}


def stage_releases(args, imports, catalog, models, archive, htp_archive, model_catalog, sources):
    runtime = release_directory(args.output, args.release_url)
    runtime.mkdir(parents=True, exist_ok=True)

    shutil.copyfile(archive, runtime / archive.name)
    if htp_archive is not None:
        shutil.copyfile(htp_archive, runtime / htp_archive.name)
    shutil.copyfile(catalog, runtime / catalog.name)
    work = args.source / ".work"
    source_files = {f"Voicebox/Android/model/cosyvoice/{path.relative_to(ROOT).as_posix()}": path for path in sources}
    for module in ("bridge-api", "core"):
        root = ANDROID / module
        paths = [root / "build.gradle.kts", *(p for p in (root / "src/main").rglob("*") if p.is_file())]
        source_files.update({f"Voicebox/Android/{path.relative_to(ANDROID).as_posix()}": path for path in paths})
    source_files["Voicebox/LICENSE"] = ANDROID.parent / "LICENSE"
    source_files.update(tracked_sources(work / "cosyvoice.cpp", "cosyvoice.cpp"))
    source_files.update(tracked_sources(work / "cosyvoice.cpp/vendor/pcre2", "cosyvoice.cpp/vendor/pcre2"))
    source_files.update(tracked_sources(work / "ggml", "ggml"))
    zip_files(runtime / f"{runtime.name}-sources.zip", source_files)

    if args.models is None:
        print(f"Release assets: {runtime}")
        return
    data = release_directory(args.output, args.models_url)
    data.mkdir(parents=True, exist_ok=True)
    for pack in models["packs"].values():
        for asset in pack["files"].values():
            name = asset["url"].rsplit("/", 1)[-1]
            stage_file(imports / name, data / name)
    shutil.copyfile(model_catalog, data / model_catalog.name)
    shutil.copyfile(args.source.parent / "CosyVoice/LICENSE", data / "CosyVoice-LICENSE.txt")
    shutil.copyfile(args.source.parent / "ref/CosyVoice3-MNN/LICENSE", data / "CosyVoice3-MNN-LICENSE.txt")
    (data / "model-sources.json").write_bytes(json_bytes({
        "base": "https://huggingface.co/FunAudioLLM/Fun-CosyVoice3-0.5B-2512",
        "flow": "https://huggingface.co/VicenTrent/Cosy-Voice-MNN",
    }))
    print(f"Release assets: {runtime} and {data}")


def prepare_native(args):
    work = args.source / ".work"
    cosy = work / "cosyvoice.cpp"
    ggml = work / "ggml"
    runtime = work / "apk/jniLibs" / ABI
    for checkout, revision in ((cosy, COSY_REVISION), (ggml, GGML_REVISION)):
        head = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
        if head != revision:
            raise ValueError(f"Unexpected source revision in {checkout}: {head}")
    for patch in sorted((ROOT / "patches").glob("*.patch")):
        run("git", "-C", cosy, "apply", "--reverse", "--check", patch)

    ndk = args.sdk / "ndk/28.2.13676358"
    variants = {
        "libvoicebox_cosyvoice.so": ("native-baseline", "armv8-a"),
        "int8mm/libvoicebox_cosyvoice.so": ("native-int8mm", "armv8-a+dotprod+i8mm"),
    }
    libraries = {}
    for name, (folder, arch) in variants.items():
        native = ROOT / "build" / folder
        run(args.cmake, "-S", ROOT / "native", "-B", native, "-G", "Ninja",
            f"-DCMAKE_MAKE_PROGRAM={args.sdk.as_posix()}/cmake/3.22.1/bin/ninja.exe",
            f"-DCMAKE_TOOLCHAIN_FILE={ndk.as_posix()}/build/cmake/android.toolchain.cmake",
            f"-DANDROID_ABI={ABI}", "-DANDROID_PLATFORM=android-31", "-DANDROID_STL=c++_shared",
            "-DCMAKE_BUILD_TYPE=Release", f"-DGGML_CPU_ARM_ARCH={arch}", "-DGGML_OPENMP=OFF", "-DGGML_VULKAN=OFF",
            f"-DGGML_SOURCE_DIR={ggml.as_posix()}", f"-DCOSYVOICE_SOURCE_DIR={cosy.as_posix()}",
            f"-DCOSYVOICE_ORT_INCLUDE={args.ort_include.as_posix()}",
            f"-DCOSYVOICE_ORT_LIBRARY={runtime.as_posix()}/libonnxruntime.so",
            f"-DCOSYVOICE_MNN_INCLUDE={work.as_posix()}/mnn-sdk/include",
            f"-DCOSYVOICE_MNN_LIBRARY={runtime.as_posix()}/libMNN.so")
        run(args.cmake, "--build", native, "--parallel", "6", "--target", "voicebox_cosyvoice", "cosyvoice_probe")
        libraries[name] = native / "libvoicebox_cosyvoice.so"
    libraries["libcosyvoice_probe.so"] = ROOT / "build/native-baseline/libcosyvoice_probe.so"
    return libraries, runtime, ndk / "toolchains/llvm/prebuilt/windows-x86_64/bin"


def stage_models(args, imports):
    catalog = {}
    for group, paths in MODELS.items():
        files = {}
        for name in paths:
            source = args.models / name
            if not 0 < source.stat().st_size < 2**31:
                raise ValueError(f"Invalid size for a Release asset: {source}")
            staged = imports / ("cosyvoice3-v1-" + name.replace("/", "-"))
            stage_file(source, staged)
            files[name] = dict(url=f"{args.models_url.rstrip('/')}/{staged.name}",
                               bytes=source.stat().st_size, sha256=digest(source))
        revision = hashlib.sha256(json_bytes({name: info["sha256"] for name, info in files.items()})).hexdigest()
        catalog[group] = dict(revision=revision, files=files)
    return dict(packs=catalog)


def stage_htp(args, imports):
    archive = imports / f"cosyvoice-htp-decoder-v{RUNTIME_VERSION}.zip"
    files = {
        "hift-decoder-448.onnx": args.htp_decoder,
        "CosyVoice-LICENSE.txt": args.source.parent / "CosyVoice/LICENSE",
    }
    zip_files(archive, files)
    decoder = dict(url=f"{args.release_url.rstrip('/')}/{archive.name}", bytes=archive.stat().st_size,
                   files={name: path.stat().st_size for name, path in files.items()})
    catalog = args.output / "cosyvoice-htp.json"
    catalog.write_bytes(json_bytes(decoder))
    return archive, catalog


def check_model_catalog(models, htp):
    packs = models["packs"]
    if set(packs) != set(MODELS) or any(set(packs[group]["files"]) != set(paths) for group, paths in MODELS.items()):
        raise ValueError("The CosyVoice catalog must include every synthesis graph, reference file and encoder")
    if set(htp["files"]) != {"hift-decoder-448.onnx", "CosyVoice-LICENSE.txt"}:
        raise ValueError("The CosyVoice HTP archive must include the HiFT source graph and its license")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", required=True, type=Path, help="Prepared cosyvoice-android directory")
    parser.add_argument("--ort-include", required=True, type=Path)
    parser.add_argument("--licenses", required=True, type=Path, help="ONNX Runtime license directory")
    htp_input = parser.add_mutually_exclusive_group(required=True)
    htp_input.add_argument("--htp-decoder", type=Path, help="Static HiFT decoder ONNX source graph")
    htp_input.add_argument("--htp-catalog", type=Path, help="Published HiFT decoder catalog to reuse")
    model_input = parser.add_mutually_exclusive_group(required=True)
    model_input.add_argument("--models", type=Path, help="Model files to package")
    model_input.add_argument("--model-catalog", type=Path, help="Published model catalog to reuse")
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--catalog", type=Path)
    parser.add_argument("--cmake", default="cmake")
    parser.add_argument("--sdk", default=os.environ.get("ANDROID_HOME"), type=Path)
    parser.add_argument("--release-url", default=f"{RELEASE_BASE}/{RUNTIME_TAG}")
    parser.add_argument("--models-url", default=f"{RELEASE_BASE}/{MODELS_TAG}")
    args = parser.parse_args()
    for name in ("source", "ort_include", "licenses", "output", "sdk"):
        setattr(args, name, getattr(args, name).resolve())
    release_directory(args.output, args.release_url)
    if args.models is not None:
        args.models = args.models.resolve()
        release_directory(args.output, args.models_url)

    imports = args.output / "VoiceBoxImports"
    imports.mkdir(parents=True, exist_ok=True)
    model_catalog = args.output / "cosyvoice-models.json"
    if args.model_catalog is None:
        models = stage_models(args, imports)
    else:
        models = json.loads(args.model_catalog.read_bytes())
        models["packs"]["weights"]["files"].pop("acoustic/hift-decoder-448.htp.onnx", None)
    model_catalog.write_bytes(json_bytes(models))
    if args.htp_catalog is None:
        htp_archive, htp_catalog = stage_htp(args, imports)
    else:
        htp_archive, htp_catalog = None, args.htp_catalog
    check_model_catalog(models, json.loads(htp_catalog.read_bytes()))

    libraries, runtime, llvm = prepare_native(args)
    run(ANDROID / "gradlew.bat", "-p", ANDROID, ":model:cosyvoice:bundleReleaseAar")
    adapter = ROOT / "build/intermediates/aar_main_jar/release/syncReleaseLibJars/classes.jar"

    source_digest = hashlib.sha256()
    sources = [ROOT / "build.gradle.kts", ROOT / "build_package.py"]
    for location in ("src", "native", "patches"):
        sources.extend(path for path in (ROOT / location).rglob("*") if path.is_file())
    for path in sorted(sources):
        source_digest.update(path.relative_to(ROOT).as_posix().encode() + b"\0" + path.read_bytes().replace(b"\r\n", b"\n"))
    manifest = dict(contract=1, id="cosyvoice", entry="dev.renakoni.voicebox.model.cosyvoice.CosyEntry",
                    code="tasks.jar", abi=ABI, minAppVersionCode=18, minSdk=31, sourceCommit=COSY_REVISION,
                    adapterSourceSha256=source_digest.hexdigest(), ggmlSourceCommit=GGML_REVISION)
    archive = imports / f"cosyvoice-backend-v{RUNTIME_VERSION}-{ABI}.zip"
    with TemporaryDirectory(dir=ROOT / "build") as temporary:
        temp = Path(temporary)
        run(args.sdk / "build-tools/37.0.0/d8.bat", "--min-api", "30",
            "--lib", args.sdk / "platforms/android-37.0/android.jar", "--output", temp, adapter)
        jar = temp / "tasks.jar"
        zip_files(jar, {"classes.dex": temp / "classes.dex"})
        files = {name: temp / name for name in (*RUNTIMES, *libraries)}
        for name, target in files.items():
            source = libraries.get(name, runtime / name)
            target.parent.mkdir(parents=True, exist_ok=True)
            run(llvm / "llvm-strip.exe", "--strip-unneeded", source, "-o", target)
        (temp / "bridge.json").write_bytes(json_bytes(manifest))
        files.update({"bridge.json": temp / "bridge.json", "tasks.jar": jar,
                      "assets/models.json": model_catalog, "assets/htp.json": htp_catalog})
        files.update({f"licenses/{name}": args.licenses / name for name in NOTICES})
        work = args.source / ".work"
        files.update({"licenses/cosyvoice.cpp-LICENSE.txt": work / "cosyvoice.cpp/LICENSE",
                      "licenses/ggml-LICENSE.txt": work / "ggml/LICENSE",
                      "licenses/MNN-LICENSE.txt": work / "mnn-sdk/LICENSE.txt",
                      "licenses/Voicebox-LICENSE.txt": ANDROID.parent / "LICENSE"})
        zip_files(archive, files)
        sizes = {name: path.stat().st_size for name, path in sorted(files.items())}

    revision = digest(archive)
    encoder_bytes = sum(item["bytes"] for item in models["packs"]["encoders"]["files"].values())
    catalog = dict(manifest, format=2, displayName="Fun-CosyVoice3-0.5B", version=RUNTIME_VERSION, revision=revision,
                   parts=[dict(url=f"{args.release_url.rstrip('/')}/{archive.name}",
                               bytes=archive.stat().st_size, sha256=revision)], files=sizes,
                   initialResourcePacks=[dict(id="encoders", titleKey="cosyvoice_clone_encoders", bytes=encoder_bytes)])
    runtime_catalog = args.output / "cosyvoice-runtime.json"
    runtime_catalog.write_bytes(json_bytes(catalog))
    stage_releases(args, imports, runtime_catalog, models, archive, htp_archive, model_catalog, sources)
    if args.catalog:
        args.catalog.write_bytes(json_bytes(catalog))
    print(f"Ready: {imports}")


if __name__ == "__main__":
    main()
