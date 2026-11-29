"""Package the validated VoxCPM Android runtime and models for a local Voicebox install."""

import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile


ROOT = Path(__file__).resolve().parent
ANDROID = ROOT.parents[1]
ABI = "arm64-v8a"
VERSION = 1
LIBRARIES = ("libc++_shared.so", "libonnxruntime.so", "libQnnHtp.so", "libQnnHtpPrepare.so",
             "libQnnSystem.so", "libQnnHtpV75Stub.so", "libQnnHtpV75Skel.so")


def run(*args):
    subprocess.run([str(arg).replace("\\", "/") for arg in args], check=True)


def replace(source, old, new):
    if source.count(old) != 1:
        raise ValueError(f"Review the VoxCPM Android source near {old}")
    return source.replace(old, new)


def adapt_runner(source):
    source = replace(source, '#include "flow.h"', '#include "flow.h"\n#include "stream_pcm.h"')
    source = replace(source, '            if(serve) {\n                mode.clear();',
                     '            std::string stream_directory;\n            if(serve) {\n                mode.clear();')
    source = replace(source, '''                if(mode=="stream") {
                    pipe.open(dir+"/playback.fifo",std::ios::binary);
                    if(!pipe) throw std::runtime_error("Cannot open playback pipe");
                }''', '')
    source = replace(source, '                if(mode!="stream" && mode!="offline")',
                     '''                if(mode.compare(0,7,"stream ")==0) {
                    stream_directory=mode.substr(7);
                    mode="stream";
                }
                if(mode!="stream" && mode!="offline")''')
    source = replace(source, '            auto started=Clock::now();\n            const auto text=',
                     '''            auto started=Clock::now();
            // Clear request-local GGML graphs before prefill can change their tensor shapes.
            if(serve && trial>0) {
                runtime.reset_request_state();
                backend.reset_request_state();
            }
            const auto text=''')
    source = replace(source, '            size_t submitted=0;',
                     '            std::vector<double> flow_ms;\n            size_t submitted=0;')
    source = replace(source, 'const bool pipeline=audio_gpu && !std::getenv("VOX_AUDIO_SERIAL");',
                     'const bool pipeline=(audio_gpu && !std::getenv("VOX_AUDIO_SERIAL")) || !stream_directory.empty();')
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
    source = replace(source, '            const double audio=double(pcm.size())/44100;',
                     '''            const double audio=double(pcm.size())/44100;
            std::sort(flow_ms.begin(),flow_ms.end());
            const size_t middle=flow_ms.size()/2;
            const double median=(flow_ms[(flow_ms.size()-1)/2]+flow_ms[middle])/2;''')
    return replace(source, '                <<",\\"audio\\":"<<audio',
                   '                <<",\\"samples\\":"<<pcm.size()<<",\\"patches\\":"<<flow_ms.size()'
                   '<<",\\"flow_median_ms\\":"<<median\n                <<",\\"audio\\":"<<audio')


def build_native(args, staging):
    native = staging / "native"
    native.mkdir(parents=True, exist_ok=True)
    for name in ("CMakeLists.txt", "audio_gpu.h", "cli.cpp", "packed_weights.h", "reference.h"):
        shutil.copyfile(args.source / "native" / name, native / name)
    for name in ("jni.cpp", "stream_pcm.h"):
        shutil.copyfile(ROOT / name, native / name)
    runner = (args.source / "native/runner.cpp").read_text(encoding="utf-8")
    (native / "runner.cpp").write_text(adapt_runner(runner), encoding="utf-8")
    flow = (args.source / "native/flow.h").read_text(encoding="utf-8")
    flow = replace(flow, '{"backend_path","libQnnHtp.so"}',
                   '{"backend_path",std::getenv("VOX_QNN_BACKEND")}')
    (native / "flow.h").write_text(flow, encoding="utf-8")
    with (native / "CMakeLists.txt").open("a", encoding="utf-8") as file:
        file.write('\ntarget_include_directories(voxspeak PRIVATE "${CL_RUNTIME}/third_party")\n'
                   'set_target_properties(voxspeak PROPERTIES OUTPUT_NAME voicebox_voxcpm15)\n')

    cmake = args.sdk / "cmake/3.22.1/bin"
    build = staging / "build"
    ndk = args.sdk / "ndk/28.2.13676358"
    run(cmake / "cmake.exe", "-S", native, "-B", build, "-G", "Ninja",
        f"-DCMAKE_MAKE_PROGRAM={cmake / 'ninja.exe'}",
        f"-DCMAKE_TOOLCHAIN_FILE={ndk / 'build/cmake/android.toolchain.cmake'}",
        f"-DVOX_SOURCE={args.source.parent / 'ref/VoxCPM.cpp'}", f"-DCL_RUNTIME={args.opencl}",
        f"-DORT_INCLUDE={args.ort_include}", f"-DORT_LIBRARY={args.libraries / 'libonnxruntime.so'}",
        "-DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16+i8mm", f"-DANDROID_ABI={ABI}",
        "-DANDROID_PLATFORM=android-30", "-DANDROID_STL=c++_static", "-DCMAKE_BUILD_TYPE=Release")
    run(cmake / "cmake.exe", "--build", build, "--parallel", "6", "--target", "voxspeak")
    return build / "libvoicebox_voxcpm15.so"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True, help="Validated voxcpm-android directory")
    parser.add_argument("--opencl", type=Path, required=True, help="ming-android/native OpenCL loader directory")
    parser.add_argument("--ort-include", type=Path, required=True, help="ONNX Runtime 1.27.0 session headers")
    parser.add_argument("--sdk", type=Path, default=os.environ.get("ANDROID_HOME"))
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    args.source = args.source.resolve()
    args.opencl = args.opencl.resolve()
    args.ort_include = args.ort_include.resolve()
    args.libraries = args.source / f".work/apk/jniLibs/{ABI}"
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    name = f"voxcpm15-backend-v{VERSION}-{ABI}.zip"
    manifest = {"id": "voxcpm15", "entry": "dev.renakoni.voicebox.model.voxcpm15.VoxEntry",
                "code": "tasks.jar", "abi": ABI, "contract": 1, "minAppVersionCode": 16}
    models = args.source / "models"
    checkout = args.source.parent / "ref/VoxCPM.cpp"
    with tempfile.TemporaryDirectory(dir=output) as directory:
        temp = Path(directory)
        library = build_native(args, temp)
        run(ANDROID / "gradlew.bat", "-p", ANDROID, ":model:voxcpm15:bundleReleaseAar")
        classes = ROOT / "build/intermediates/aar_main_jar/release/syncReleaseLibJars/classes.jar"
        tasks = temp / "tasks.jar"
        run(args.sdk / "build-tools/37.0.0/d8.bat", "--min-api", "31",
            "--lib", args.sdk / "platforms/android-37.0/android.jar", "--output", tasks, classes)
        files = {path: args.libraries / path for path in LIBRARIES}
        files.update({
            library.name: library,
            "tasks.jar": tasks,
            "models/q8-vae-f16.gguf": models / "q8-vae-f16.gguf",
            "models/decoder.bin": models / "audio/decoder.bin",
            "models/audio.cl": args.source / "native/audio.cl",
            "models/prompt.f32": models / "default-voice/prompt.f32",
            "models/prompt_text.txt": models / "default-voice/prompt_text.txt",
            "licenses/VoxCPM.cpp-LICENSE.txt": checkout / "LICENSE",
            "licenses/VoxCPM.cpp-NOTICE.txt": checkout / "NOTICE",
            "licenses/GGML-LICENSE.txt": checkout / "third_party/ggml/LICENSE",
        })
        for path in ("velocity.onnx", "time.f32", "dt.f32"):
            files[f"models/flow/{path}"] = models / "flow" / path
        bridge = temp / "bridge.json"
        bridge.write_text(json.dumps(manifest) + "\n", encoding="utf-8")
        files["bridge.json"] = bridge
        archive = temp / name
        with zipfile.ZipFile(archive, "w") as package:
            for relative, path in files.items():
                package.write(path, relative)
        catalog = dict(manifest, format=2, displayName="VoxCPM 1.5", version=VERSION, minSdk=31, localOnly=True,
                       parts=[{"url": f"https://github.com/Renakoni/Voicebox/releases/download/voxcpm15-runtime-v{VERSION}/{name}",
                               "bytes": archive.stat().st_size}],
                       files={relative: path.stat().st_size for relative, path in files.items()})
        archive.replace(output / name)
        (output / "voxcpm15.json").write_text(json.dumps(catalog, indent=2) + "\n", encoding="utf-8")
    print(f"Stage {name} in VoiceBoxImports and build Voicebox with -PvoiceboxVoxcpmCatalog={output / 'voxcpm15.json'}")


if __name__ == "__main__":
    main()
