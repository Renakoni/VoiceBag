"""Package the application-wide ARM64 QNN distribution from a published Ming bridge."""

import argparse
import json
import re
import shutil
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo


VERSION = 1
RELEASE = f"https://github.com/Renakoni/VoiceBag/releases/download/voicebag-shared-runtime-v{VERSION}"
ARCHIVE = f"voicebag-qnn-runtime-v{VERSION}-arm64-v8a.zip"
REQUIRED = {"libonnxruntime-qnn.so", "libQnnHtp.so", "libQnnHtpPrepare.so", "libQnnSystem.so"}
LICENSES = {"licenses/Qualcomm-LICENSE.pdf", "licenses/Qualcomm-NOTICE.txt",
            "licenses/ONNXRuntime-LICENSE.txt", "licenses/ONNXRuntime-NOTICE.txt"}
DSP_ARCHITECTURES = (68, 69, 73, 75, 79, 81)


def check_runtime_libraries(libraries):
    stubs = {name for name in libraries if re.fullmatch(r"libQnnHtpV[0-9]+Stub\.so", name)}
    skels = {name for name in libraries if re.fullmatch(r"libQnnHtpV[0-9]+Skel\.so", name)}
    required_stubs = {f"libQnnHtpV{arch}Stub.so" for arch in DSP_ARCHITECTURES}
    if not REQUIRED <= libraries or not required_stubs <= stubs or {name.replace("Stub", "Skel") for name in stubs} != skels:
        raise ValueError("The shared runtime must contain the common libraries and all supported Stub/Skel pairs")


def build(bridge, output):
    output.mkdir(parents=True, exist_ok=True)
    path = output / ARCHIVE
    with ZipFile(bridge) as source:
        names = set(source.namelist())
        libraries = {name[4:]: name for name in names if name.startswith("qnn/") and name.endswith(".so")}
        check_runtime_libraries(libraries.keys())
        if not LICENSES <= names:
            raise ValueError("The source bridge is missing QNN or ONNX Runtime notices")
        files = {}
        with ZipFile(path, "w") as target:
            for name, member in sorted((libraries | {name: name for name in LICENSES}).items()):
                entry = ZipInfo(name)
                entry.compress_type = ZIP_DEFLATED
                entry.file_size = source.getinfo(member).file_size
                files[name] = entry.file_size
                with source.open(member) as reader, target.open(entry, "w") as writer:
                    shutil.copyfileobj(reader, writer, 1024 * 1024)
    return {"version": VERSION, "url": f"{RELEASE}/{ARCHIVE}", "bytes": path.stat().st_size, "files": files}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ming-bridge", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--catalog", type=Path)
    args = parser.parse_args()
    manifest = (json.dumps(build(args.ming_bridge, args.output), indent=2) + "\n").encode("utf-8")
    (args.output / "shared-runtime.json").write_bytes(manifest)
    if args.catalog is not None:
        args.catalog.write_bytes(manifest)


if __name__ == "__main__":
    main()
