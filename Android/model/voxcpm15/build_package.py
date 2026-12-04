"""Build the VoxCPM 1.5 bridge and model data for VoiceBag Releases."""

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile


ROOT = Path(__file__).resolve().parent
ANDROID = ROOT.parents[1]
ABI = "arm64-v8a"
RUNTIME_VERSION = 8
MODEL_VERSION = 1
RELEASES = "https://github.com/Renakoni/VoiceBag/releases/download"
NATIVE_INPUTS = ("CMakeLists.txt", "audio_gpu.h", "cli.cpp", "packed_weights.h", "reference.h", "runner.cpp", "flow.h")


def run(*args):
    subprocess.run([str(arg).replace("\\", "/") for arg in args], check=True)


def replace(source, old, new):
    if source.count(old) != 1:
        raise ValueError(f"Review the VoxCPM Android source near {old}")
    return source.replace(old, new)


def adapt_runner(source):
    # GGML treats a sequence of one patch as a 2D tensor. Use the matching LocEnc graph.
    source = replace(source, 'voice_embedding=runtime.benchmark_run_locenc_sequence_to_lm_projection(prompt,voice);',
                     '''voice_embedding=voice==1 ? runtime.benchmark_run_locenc_patch_to_lm_embed(prompt)
                                 : runtime.benchmark_run_locenc_sequence_to_lm_projection(prompt,voice);''')
    source = replace(source, '#include "flow.h"',
                     '#include "flow.h"\n#include "stream_pcm.h"\n#include "cpu_affinity.h"\n#include <locale>\n#include <sstream>')
    threads = source[source.index('        int threads=std::getenv("VOX_THREADS")'):source.index('        auto pool_cfg=')]
    source = replace(source, threads, '')
    threads = replace(threads, 'if(!sched_getaffinity(0,sizeof(allowed),&allowed)) threads=std::min(threads,int(CPU_COUNT(&allowed)));',
                     '''if(!sched_getaffinity(0,sizeof(allowed),&allowed)) {
            threads=std::min(threads,int(CPU_COUNT(&allowed)));
            prefer_performance_cores(allowed,threads);
        }''')
    start = source.index('        if(std::getenv("VOX_BIG_CORES"))')
    source = source[:start] + threads + source[source.index('        if(argc!=8)', start):]
    source = replace(source, '            if(serve) {\n                mode.clear();',
                     '''            std::string stream_directory;
            int sampling_steps=10;
            float cfg=2.0f;
            if(serve) {
                mode.clear();''')
    source = replace(source, '''                if(mode=="stream") {
                    pipe.open(dir+"/playback.fifo",std::ios::binary);
                    if(!pipe) throw std::runtime_error("Cannot open playback pipe");
                }''', '')
    source = replace(source, '        const auto prompt_text=prompt.empty()',
                     '        auto prompt_text=prompt.empty()')
    source = replace(source, '                if(mode!="stream" && mode!="offline")',
                     '''                if(mode=="enroll") {
                    runtime.reset_request_state();
                    backend.reset_request_state();
                    save_binary(dir+"/encoded-prompt.f32",
                                reference_features(vae,backend,read_binary<char>(dir+"/reference.wav")));
                    responses<<"ENROLLED"<<std::endl;
                    continue;
                }
                if(mode=="prompt") {
                    prompt=read_binary<float>(dir+"/prompt.f32");
                    if(prompt.empty() || prompt.size()%256) throw std::runtime_error("Invalid prompt cache");
                    prompt_text=read_text(dir+"/prompt_text.txt");
                    voice_embedding.clear();
                    responses<<"PROMPT"<<std::endl;
                    continue;
                }
                std::istringstream fields(mode);
                fields.imbue(std::locale::classic());
                if(!(fields>>mode>>sampling_steps>>cfg) ||
                   sampling_steps<4 || sampling_steps>30 || !(cfg>=1.0f && cfg<=3.0f))
                    throw std::runtime_error("Invalid VoxCPM synthesis parameters");
                if(mode=="stream" && !std::getline(fields>>std::ws,stream_directory))
                    throw std::runtime_error("Missing stream directory");
                if(mode!="stream" && mode!="offline")''')
    source = replace(source, '            auto started=Clock::now();\n            const auto text=',
                     '''            auto started=Clock::now();
            if(flow) flow->select_steps(sampling_steps,argv[2]);
            // Clear request-local GGML graphs before prefill can change their tensor shapes.
            if(serve && trial>0) {
                runtime.reset_request_state();
                backend.reset_request_state();
            }
            const auto text=''')
    source = replace(source, '            size_t submitted=0;',
                     '            std::vector<double> flow_ms;\n            size_t submitted=0;')
    source = replace(source, 'const bool pipeline=audio_gpu && !std::getenv("VOX_AUDIO_SERIAL");',
                     'const bool pipeline=serve || (audio_gpu && !std::getenv("VOX_AUDIO_SERIAL"));')
    source = replace(source, '                pending=std::async(std::launch::async,[&,prior,input=std::move(window)] {',
                     '''                const size_t fragment=submitted;
                auto decode_window=[&,prior,fragment,input=std::move(window)] {''')
    source = replace(source, '                    auto samples=audio_gpu->decode(input,prior);',
                     '                    auto samples=audio_gpu?audio_gpu->decode(input,prior):decode(vae,backend,input,prior);')
    source = replace(source, '                    if(pipe.is_open()) {',
                     '''                    if(!stream_directory.empty()) publish_pcm(stream_directory,fragment,samples);
                    if(pipe.is_open()) {''')
    source = replace(source, '                });\n                submitted=generated;',
                     '''                };
                if(audio_gpu) pending=std::async(std::launch::async,std::move(decode_window));
                else decode_window();
                submitted=generated;''')
    source = replace(source, '                    flow_seconds+=elapsed(start);',
                     '''                    const double flow_time=elapsed(start);
                    flow_seconds+=flow_time;
                    flow_ms.push_back(flow_time*1000);''')
    source = replace(source, '''patch=flow?flow->solve(std::move(z),cond,mu):runtime.benchmark_run_unified_cfm(z,mu,cond,10,2.0f);''',
                     '''patch=flow?flow->solve(std::move(z),cond,mu,cfg)
                              :runtime.benchmark_run_unified_cfm(z,mu,cond,sampling_steps,cfg);''')
    source = replace(source, '            const double audio=double(pcm.size())/44100;',
                     '''            const double audio=double(pcm.size())/44100;
            std::sort(flow_ms.begin(),flow_ms.end());
            const size_t middle=flow_ms.size()/2;
            const double median=(flow_ms[(flow_ms.size()-1)/2]+flow_ms[middle])/2;''')
    return replace(source, '                <<",\\"audio\\":"<<audio',
                   '                <<",\\"samples\\":"<<pcm.size()<<",\\"patches\\":"<<flow_ms.size()'
                   '<<",\\"flow_median_ms\\":"<<median\n'
                   '                <<",\\"sampling_steps\\":"<<sampling_steps<<",\\"cfg\\":"<<cfg\n'
                   '                <<",\\"audio\\":"<<audio')


def adapt_flow(source):
    source = replace(source, 'std::string(cache)+"."+std::to_string(getpid())+".onnx";',
                     'std::string(cache)+".pending.onnx";\n        std::filesystem::remove(tmp);')
    source = replace(source, '{"backend_path","libQnnHtp.so"}',
                     '{"backend_path",std::getenv("VOX_QNN_BACKEND")}')
    source = replace(source, '    std::vector<float> times, dt;',
                     '    std::vector<float> times, dt;\n    int active_steps=10;')
    source = replace(source, '    std::vector<float> solve(std::vector<float> x, const std::vector<float>& condition, const std::vector<float>& mu) {',
                     '''    void select_steps(int steps, const std::string& model_dir) {
        if(steps==active_steps) return;
        if(steps==10) {
            times=read_binary<float>(model_dir+"/time.f32");
            dt=read_binary<float>(model_dir+"/dt.f32");
            if(times.size()!=9*1024 || dt.size()!=9) throw std::runtime_error("Invalid 10-step schedule");
        } else {
            const char* schedules=std::getenv("VOX_FLOW_SCHEDULES");
            if(!schedules) throw std::runtime_error("Missing HTP schedules");
            const auto table=read_binary<float>(std::string(schedules)+"/"+std::to_string(steps)+".f32");
            const size_t time_size=(steps-1)*1024;
            if(table.size()!=time_size+steps-1) throw std::runtime_error("Invalid HTP schedule");
            times.assign(table.begin(),table.begin()+time_size);
            dt.assign(table.begin()+time_size,table.end());
        }
        active_steps=steps;
    }
    std::vector<float> solve(std::vector<float> x, const std::vector<float>& condition,
                             const std::vector<float>& mu, float cfg=2.0f) {''')
    return replace(source, '''            const float scale=dot/(magnitude+1e-8f);
            for(size_t i=0;i<256;++i)
                x[i]-=dt[s]*(2.0f*velocity[i]-scale*velocity[256+i]);''',
                   '''            const float scale=(cfg-1.0f)*(dot/(magnitude+1e-8f));
            for(size_t i=0;i<256;++i)
                x[i]-=dt[s]*(cfg*velocity[i]-scale*velocity[256+i]);''')


def build_native(args, staging):
    native = staging / "native"
    native.mkdir(parents=True, exist_ok=True)
    for name in NATIVE_INPUTS:
        shutil.copyfile(args.source / "native" / name, native / name)
    for name in ("jni.cpp", "stream_pcm.h", "cpu_affinity.h", "cpu_features.c"):
        shutil.copyfile(ROOT / name, native / name)
    shutil.copyfile(ROOT.parent / "ming/provider_probe.h", native / "provider_probe.h")
    runner = (args.source / "native/runner.cpp").read_text(encoding="utf-8")
    (native / "runner.cpp").write_text(adapt_runner(runner), encoding="utf-8")
    flow = (args.source / "native/flow.h").read_text(encoding="utf-8")
    (native / "flow.h").write_text(adapt_flow(flow), encoding="utf-8")
    packed = native / "packed_weights.h"
    packed.write_text(replace(packed.read_text(encoding="utf-8"), 'if(std::getenv("VOX_PLAIN_WEIGHTS"))',
                              'if(!ggml_cpu_has_matmul_int8() || std::getenv("VOX_PLAIN_WEIGHTS"))'), encoding="utf-8")
    cmake_file = native / "CMakeLists.txt"
    config = cmake_file.read_text(encoding="utf-8")
    config = replace(config, 'target_link_libraries(vox-engine PUBLIC voxcpm_core ort dl)',
                     'target_link_libraries(vox-engine PUBLIC voxcpm_core dl)\n'
                     'target_compile_definitions(vox-engine PUBLIC ORT_API_MANUAL_INIT)')
    cmake_file.write_text(config + '\ntarget_include_directories(voxspeak PRIVATE "${CMAKE_CURRENT_BINARY_DIR}" "${CL_RUNTIME}/third_party" "${ORT_INCLUDE}")\n'
                         'set_target_properties(voxspeak PROPERTIES OUTPUT_NAME voicebox_voxcpm15)\n'
                         'add_library(vox_cpu_features SHARED cpu_features.c)\n', encoding="utf-8")

    cmake = args.sdk / "cmake/3.22.1/bin"
    ndk = args.sdk / "ndk/28.2.13676358"
    files = {}
    for variant, arch in (("", "armv8-a"), ("int8mm/", "armv8-a+dotprod+fp16+i8mm")):
        build = staging / "build" / (variant or "baseline")
        run(cmake / "cmake.exe", "-S", native, "-B", build, "-G", "Ninja",
            f"-DCMAKE_MAKE_PROGRAM={cmake / 'ninja.exe'}",
            f"-DCMAKE_TOOLCHAIN_FILE={ndk / 'build/cmake/android.toolchain.cmake'}",
            f"-DVOX_SOURCE={args.source.parent / 'ref/VoxCPM.cpp'}", f"-DCL_RUNTIME={args.opencl}",
            f"-DORT_INCLUDE={args.ort_include}", f"-DGGML_CPU_ARM_ARCH={arch}", f"-DANDROID_ABI={ABI}",
            "-DANDROID_PLATFORM=android-30", "-DANDROID_STL=c++_static", "-DCMAKE_BUILD_TYPE=Release")
        targets = ["voxspeak"] if variant else ["voxspeak", "vox_cpu_features"]
        run(cmake / "cmake.exe", "--build", build, "--parallel", "6", "--target", *targets)
        files[variant + "libvoicebox_voxcpm15.so"] = build / "libvoicebox_voxcpm15.so"
        if not variant:
            files["libvox_cpu_features.so"] = build / "libvox_cpu_features.so"
    strip = ndk / "toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-strip.exe"
    run(strip, "--strip-unneeded", *files.values())
    return files


def write_archive(archive, files):
    with zipfile.ZipFile(archive, "w") as package:
        for relative, path in sorted(files.items()):
            info = zipfile.ZipInfo(relative)
            if relative.endswith(".so"):
                info.compress_type = zipfile.ZIP_DEFLATED
            info.file_size = path.stat().st_size
            with path.open("rb") as source, package.open(info, "w") as target:
                shutil.copyfileobj(source, target, length=1024 * 1024)


def build_model_data(source, output):
    models = source / "models"
    license_file = source.parent / "VoxCPM/LICENSE"
    packs = {
        "basic": {"decoder.bin": models / "audio/decoder.bin", "audio.cl": source / "native/audio.cl"},
        "htp": {path: models / "flow" / path for path in ("velocity.onnx", "time.f32", "dt.f32")},
        "official": {"q8-vae-f16.gguf": models / "q8-vae-f16.gguf", **{
            name: models / "default-voice" / name for name in ("prompt.f32", "prompt_text.txt")
        }},
    }
    catalog = {}
    for part, files in packs.items():
        files["VoxCPM-LICENSE.txt"] = license_file
        name = f"voxcpm15-{part}-v{MODEL_VERSION}.zip"
        archive = output / name
        entries = {relative: path.stat().st_size for relative, path in files.items()}
        # Stored entries with deterministic headers keep the generated catalog stable.
        write_archive(archive, files)
        catalog[part] = dict(url=f"{RELEASES}/voxcpm15-models-v{MODEL_VERSION}/{name}",
                             bytes=archive.stat().st_size, files=entries)
    return catalog


def htp_runtime(archive):
    release = re.fullmatch(r"voxcpm15-htp-runtime-(v[0-9]+)-arm64-v8a\.zip", archive.name)
    if not release:
        raise ValueError(f"Expected a released VoxCPM HTP runtime archive: {archive.name}")
    with zipfile.ZipFile(archive) as package:
        files = {info.filename: info.file_size for info in package.infolist()}
    return dict(url=f"{RELEASES}/voxcpm15-runtime-{release[1]}/{archive.name}", bytes=archive.stat().st_size, files=files)


def htp_variants(existing, ming_runtime, output):
    # Preserve the published companion. Each other DSP needs only its own pair and the same common libraries.
    common = [name for name in existing["files"] if not name.startswith("libQnnHtpV")]
    variants = {}
    with zipfile.ZipFile(ming_runtime) as source:
        for stub in sorted(source.namelist()):
            match = re.fullmatch(r"qnn/libQnnHtpV([0-9]+)Stub\.so", stub)
            if not match or stub.removeprefix("qnn/") in existing["files"]:
                continue
            arch = match[1]
            name = f"voxcpm15-htp-v{arch}-runtime-v{RUNTIME_VERSION}-{ABI}.zip"
            entries = {}
            with zipfile.ZipFile(output / name, "w", zipfile.ZIP_DEFLATED) as target:
                for relative in [*common, stub.removeprefix("qnn/"), stub.removeprefix("qnn/").replace("Stub", "Skel")]:
                    entry = source.getinfo(relative if relative.startswith("licenses/") else "qnn/" + relative)
                    if relative in common and entry.file_size != existing["files"][relative]:
                        raise ValueError(f"Mismatched shared QNN component: {relative}")
                    with source.open(entry) as reader, target.open(relative, "w") as writer:
                        shutil.copyfileobj(reader, writer, length=1024 * 1024)
                    entries[relative] = entry.file_size
            variants[arch] = dict(url=f"{RELEASES}/voxcpm15-runtime-v{RUNTIME_VERSION}/{name}",
                                  bytes=(output / name).stat().st_size, files=entries)
    return variants


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True, help="Validated voxcpm-android directory")
    parser.add_argument("--opencl", type=Path, help="ming-android/native OpenCL loader directory")
    parser.add_argument("--ort-include", type=Path, help="ONNX Runtime 1.27.0 session headers")
    parser.add_argument("--sdk", type=Path, default=os.environ.get("ANDROID_HOME"))
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--data-only", action="store_true")
    parser.add_argument("--qnn-runtime", type=Path, help="Published VoxCPM HTP runtime companion")
    parser.add_argument("--ming-runtime", type=Path, help="Ming v6 bridge containing the matching ORT/QNN distribution")
    parser.add_argument("--data-catalog", type=Path, help="Reuse a model catalog produced with --data-only")
    args = parser.parse_args()
    args.source = args.source.resolve()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    if args.data_catalog:
        models = json.loads(args.data_catalog.read_text(encoding="utf-8"))
    else:
        models = build_model_data(args.source, output)
        (output / "voxcpm15-models.json").write_text(json.dumps(models, indent=2) + "\n", encoding="utf-8")
    if args.data_only:
        return
    if "qnn" not in models:
        if args.qnn_runtime is None:
            parser.error("--qnn-runtime is required with a data catalog that omits the runtime companion")
        models["qnn"] = htp_runtime(args.qnn_runtime)
    qnn_files = models["qnn"]["files"]
    arches = [m[1] for name in qnn_files if (m := re.fullmatch(r"libQnnHtpV([0-9]+)Stub\.so", name))
              and f"libQnnHtpV{m[1]}Skel.so" in qnn_files]
    if not arches:
        raise ValueError("The QNN runtime has no matching Stub/Skel pair")
    if args.ming_runtime is not None:
        models["qnnVariants"] = htp_variants(models["qnn"], args.ming_runtime, output)
    elif not models.get("qnnVariants"):
        parser.error("--ming-runtime is required when the catalog omits the other QNN architectures")
    htp_bytes = {arch: models["htp"]["bytes"] + models["qnn"]["bytes"] for arch in arches}
    htp_bytes.update({arch: models["htp"]["bytes"] + part["bytes"] for arch, part in models["qnnVariants"].items()})
    if args.opencl is None or args.ort_include is None:
        parser.error("--opencl and --ort-include are required to build the bridge")
    args.opencl = args.opencl.resolve()
    args.ort_include = args.ort_include.resolve()
    name = f"voxcpm15-backend-v{RUNTIME_VERSION}-{ABI}.zip"
    manifest = {"id": "voxcpm15", "version": RUNTIME_VERSION, "entry": "dev.renakoni.voicebox.model.voxcpm15.VoxEntry",
                "code": "tasks.jar", "abi": ABI, "contract": 1, "minAppVersionCode": 18}
    checkout = args.source.parent / "ref/VoxCPM.cpp"
    with tempfile.TemporaryDirectory(dir=output) as directory:
        temp = Path(directory)
        schedules = temp / "steps"
        run(sys.executable, ROOT / "export_schedules.py", "--source", args.source, "--output", schedules)
        libraries = build_native(args, temp)
        run(ANDROID / "gradlew.bat", "-p", ANDROID, ":model:voxcpm15:bundleReleaseAar")
        classes = ROOT / "build/intermediates/aar_main_jar/release/syncReleaseLibJars/classes.jar"
        tasks = temp / "tasks.jar"
        run(args.sdk / "build-tools/37.0.0/d8.bat", "--min-api", "31",
            "--lib", args.sdk / "platforms/android-37.0/android.jar", "--output", tasks, classes)
        catalog_path = temp / "models.json"
        catalog_path.write_text(json.dumps(models, indent=2) + "\n", encoding="utf-8")
        files = {
            **libraries,
            "tasks.jar": tasks,
            "provider-probe.onnx": ROOT.parent / "gptsovits/src/main/assets/device-acceleration/probe.onnx",
            "assets/models.json": catalog_path,
            **{f"assets/steps/{path.name}": path for path in sorted(schedules.glob("*.f32"))},
            "licenses/VoxCPM.cpp-LICENSE.txt": checkout / "LICENSE",
            "licenses/VoxCPM.cpp-NOTICE.txt": checkout / "NOTICE",
            "licenses/GGML-LICENSE.txt": checkout / "third_party/ggml/LICENSE",
            "licenses/Khronos-OpenCL-LICENSE.txt": args.opencl / "third_party/CL/LICENSE",
            "licenses/ONNXRuntime-LICENSE.txt": args.ort_include.parents[3] / "LICENSE",
        }
        bridge = temp / "bridge.json"
        bridge.write_text(json.dumps(manifest) + "\n", encoding="utf-8")
        files["bridge.json"] = bridge
        archive = temp / name
        write_archive(archive, files)
        catalog = dict(manifest, format=2, displayName="VoxCPM 1.5", minSdk=31,
                       parts=[{"url": f"{RELEASES}/voxcpm15-runtime-v{RUNTIME_VERSION}/{name}", "bytes": archive.stat().st_size}],
                       initialResourcePacks=[dict(id="basic", titleKey="voxcpm_basic_resources",
                                                  bytes=models["basic"]["bytes"], hexagonBytes=htp_bytes)],
                       files={relative: path.stat().st_size for relative, path in files.items()})
        archive.replace(output / name)
        (output / "voxcpm15.json").write_text(json.dumps(catalog, indent=2) + "\n", encoding="utf-8")
        # The Android port and the OpenCL loader are local build inputs. Ship them alongside the bridge.
        sources = {f"voxcpm-android/native/{n}": args.source / "native" / n for n in NATIVE_INPUTS + ("audio.cl",)}
        sources["ming-android/native/cl_runtime.h"] = args.opencl / "cl_runtime.h"
        for header in (args.opencl / "third_party/CL").iterdir():
            if header.is_file():
                sources[f"ming-android/native/third_party/CL/{header.name}"] = header
        revisions = temp / "upstream.json"
        revisions.write_text(json.dumps({
            "ref/VoxCPM.cpp": "https://github.com/bluryar/VoxCPM.cpp/tree/e5b89534e379c79b923c9969b79c3858d140bedb",
            "VoxCPM": "https://github.com/OpenBMB/VoxCPM/tree/300e4260b509066151d623dc9c0aa922cf82232b",
            "origin": "https://huggingface.co/openbmb/VoxCPM1.5",
            "ort_headers": "com.microsoft.onnxruntime:onnxruntime-android-qnn:1.27.0",
        }, indent=2) + "\n", encoding="utf-8")
        sources["upstream.json"] = revisions
        sources["LICENSE"] = ANDROID.parent / "LICENSE"
        write_archive(output / f"voxcpm15-runtime-v{RUNTIME_VERSION}-sources.zip", sources)
    print(f"Created {name} and voxcpm15.json")


if __name__ == "__main__":
    main()
