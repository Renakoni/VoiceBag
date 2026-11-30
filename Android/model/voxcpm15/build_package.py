"""Build the VoxCPM 1.5 bridge and model data for Voicebox Releases."""

import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile


ROOT = Path(__file__).resolve().parent
ANDROID = ROOT.parents[1]
ABI = "arm64-v8a"
RUNTIME_VERSION = 4
MODEL_VERSION = 1
RELEASES = "https://github.com/Renakoni/Voicebox/releases/download"
NATIVE_INPUTS = ("CMakeLists.txt", "audio_gpu.h", "cli.cpp", "packed_weights.h", "reference.h", "runner.cpp", "flow.h")


def run(*args):
    subprocess.run([str(arg).replace("\\", "/") for arg in args], check=True)


def replace(source, old, new):
    if source.count(old) != 1:
        raise ValueError(f"Review the VoxCPM Android source near {old}")
    return source.replace(old, new)


def adapt_runner(source):
    source = replace(source, '#include "flow.h"',
                     '#include "flow.h"\n#include "stream_pcm.h"\n#include <locale>\n#include <sstream>')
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
    for name in ("jni.cpp", "stream_pcm.h"):
        shutil.copyfile(ROOT / name, native / name)
    runner = (args.source / "native/runner.cpp").read_text(encoding="utf-8")
    (native / "runner.cpp").write_text(adapt_runner(runner), encoding="utf-8")
    flow = (args.source / "native/flow.h").read_text(encoding="utf-8")
    (native / "flow.h").write_text(adapt_flow(flow), encoding="utf-8")
    cmake_file = native / "CMakeLists.txt"
    config = cmake_file.read_text(encoding="utf-8")
    config = replace(config, 'target_link_libraries(vox-engine PUBLIC voxcpm_core ort dl)',
                     'target_link_libraries(vox-engine PUBLIC voxcpm_core dl)\n'
                     'target_compile_definitions(vox-engine PUBLIC ORT_API_MANUAL_INIT)')
    cmake_file.write_text(config + '\ntarget_include_directories(voxspeak PRIVATE "${CL_RUNTIME}/third_party" "${ORT_INCLUDE}")\n'
                         'set_target_properties(voxspeak PROPERTIES OUTPUT_NAME voicebox_voxcpm15)\n', encoding="utf-8")

    cmake = args.sdk / "cmake/3.22.1/bin"
    build = staging / "build"
    ndk = args.sdk / "ndk/28.2.13676358"
    run(cmake / "cmake.exe", "-S", native, "-B", build, "-G", "Ninja",
        f"-DCMAKE_MAKE_PROGRAM={cmake / 'ninja.exe'}",
        f"-DCMAKE_TOOLCHAIN_FILE={ndk / 'build/cmake/android.toolchain.cmake'}",
        f"-DVOX_SOURCE={args.source.parent / 'ref/VoxCPM.cpp'}", f"-DCL_RUNTIME={args.opencl}",
        f"-DORT_INCLUDE={args.ort_include}",
        "-DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16+i8mm", f"-DANDROID_ABI={ABI}",
        "-DANDROID_PLATFORM=android-30", "-DANDROID_STL=c++_static", "-DCMAKE_BUILD_TYPE=Release")
    run(cmake / "cmake.exe", "--build", build, "--parallel", "6", "--target", "voxspeak")
    library = build / "libvoicebox_voxcpm15.so"
    run(ndk / "toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-strip.exe", "--strip-unneeded", library)
    return library


def write_archive(archive, files):
    with zipfile.ZipFile(archive, "w") as package:
        for relative, path in sorted(files.items()):
            info = zipfile.ZipInfo(relative)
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


def build_htp_runtime(ming_package, output):
    """Reuse the released ORT/QNN binaries and notices for the Hexagon V75 route."""
    libraries = ("libonnxruntime-qnn.so", "libQnnHtp.so", "libQnnHtpPrepare.so",
                 "libQnnSystem.so", "libQnnHtpV75Stub.so", "libQnnHtpV75Skel.so")
    notices = ("Qualcomm-LICENSE.pdf", "Qualcomm-NOTICE.txt", "ONNXRuntime-LICENSE.txt", "ONNXRuntime-NOTICE.txt")
    entries = {}
    name = "voxcpm15-htp-runtime-v4-arm64-v8a.zip"
    with zipfile.ZipFile(ming_package) as source, zipfile.ZipFile(output / name, "w") as target:
        for entry in [*("qnn/" + lib for lib in libraries), *("licenses/" + notice for notice in notices)]:
            original = source.getinfo(entry)
            relative = entry.removeprefix("qnn/")
            info = zipfile.ZipInfo(relative)
            info.compress_type = zipfile.ZIP_DEFLATED
            with source.open(original) as reader, target.open(info, "w") as writer:
                shutil.copyfileobj(reader, writer, length=1024 * 1024)
            entries[relative] = original.file_size
    return dict(url=f"{RELEASES}/voxcpm15-runtime-v4/{name}", bytes=(output / name).stat().st_size, files=entries)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True, help="Validated voxcpm-android directory")
    parser.add_argument("--opencl", type=Path, help="ming-android/native OpenCL loader directory")
    parser.add_argument("--ort-include", type=Path, help="ONNX Runtime 1.27.0 session headers")
    parser.add_argument("--sdk", type=Path, default=os.environ.get("ANDROID_HOME"))
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--data-only", action="store_true")
    parser.add_argument("--ming-runtime", type=Path, help="Published ming-backend-v6-arm64-v8a.zip (ORT 1.27.0, QNN 2.42.0)")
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
        if args.ming_runtime is None:
            parser.error("--ming-runtime is required to build the V75 runtime component")
        models["qnn"] = build_htp_runtime(args.ming_runtime, output)
    if args.opencl is None or args.ort_include is None:
        parser.error("--opencl and --ort-include are required to build the bridge")
    args.opencl = args.opencl.resolve()
    args.ort_include = args.ort_include.resolve()
    name = f"voxcpm15-backend-v{RUNTIME_VERSION}-{ABI}.zip"
    manifest = {"id": "voxcpm15", "entry": "dev.renakoni.voicebox.model.voxcpm15.VoxEntry",
                "code": "tasks.jar", "abi": ABI, "contract": 1, "minAppVersionCode": 16}
    checkout = args.source.parent / "ref/VoxCPM.cpp"
    with tempfile.TemporaryDirectory(dir=output) as directory:
        temp = Path(directory)
        schedules = temp / "steps"
        run(sys.executable, ROOT / "export_schedules.py", "--source", args.source, "--output", schedules)
        library = build_native(args, temp)
        run(ANDROID / "gradlew.bat", "-p", ANDROID, ":model:voxcpm15:bundleReleaseAar")
        classes = ROOT / "build/intermediates/aar_main_jar/release/syncReleaseLibJars/classes.jar"
        tasks = temp / "tasks.jar"
        run(args.sdk / "build-tools/37.0.0/d8.bat", "--min-api", "31",
            "--lib", args.sdk / "platforms/android-37.0/android.jar", "--output", tasks, classes)
        catalog_path = temp / "models.json"
        catalog_path.write_text(json.dumps(models, indent=2) + "\n", encoding="utf-8")
        files = {
            library.name: library,
            "tasks.jar": tasks,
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
        catalog = dict(manifest, format=2, displayName="VoxCPM 1.5", version=RUNTIME_VERSION, minSdk=31,
                       parts=[{"url": f"{RELEASES}/voxcpm15-runtime-v{RUNTIME_VERSION}/{name}", "bytes": archive.stat().st_size}],
                       initialResourcePacks=[dict(id="basic", titleKey="voxcpm_basic_resources",
                                                  bytes=models["basic"]["bytes"], hexagonV75Bytes=models["htp"]["bytes"] + models["qnn"]["bytes"])],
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
