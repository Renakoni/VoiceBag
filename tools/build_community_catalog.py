"""Audit ModelScope ZIPs and build the app's supported community voice catalog.

Only directory-level API queries are used: recursive listings are truncated by
ModelScope. Inspect ZIP central directories and weight headers through HTTP Range;
never download a complete model for cataloguing. Unknown or mixed packages fail
closed. The installed backend still validates tensor metadata during import.
"""
import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor, as_completed
from datetime import datetime, timezone
import io
import json
import re
from pathlib import Path
import struct
import time
import urllib.parse
import urllib.request
import zipfile
import zlib

REPOS = ("Kara251/kara-gsv-model", "aihobbyist/GPT-SoVITS_Model_Collection")
ARCHITECTURES = {b"04": "v4", b"05": "v2Pro", b"06": "v2ProPlus", b"08": "v5turbo"}
LORA_MARKERS = {b"04", b"08"}
AUDIO_EXTENSIONS = (".wav", ".ogg", ".mp3", ".flac", ".m4a")
LANGUAGES = {"中文": "zh", "英语": "en", "英文": "en", "日语": "ja", "日文": "ja",
             "韩语": "ko", "韩文": "ko", "粤语": "yue"}


def request(url, byte_range=None):
    headers = {"User-Agent": "Voicebox-Community-Catalog/1"}
    if byte_range:
        headers["Range"] = "bytes=" + byte_range
    for attempt in range(3):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=30) as response:
                if byte_range and response.status != 206:
                    raise ValueError("Server did not honor Range")
                limit = 4 * 1024 * 1024
                data = response.read(limit + 1)
                if len(data) > limit:
                    raise ValueError("Response exceeds metadata limit")
                return data
        except Exception:
            if attempt == 2:
                raise
            time.sleep(attempt + 1)


def url(repo, endpoint, **parameters):
    return f"https://modelscope.cn/api/v1/models/{repo}/repo{endpoint}?" + urllib.parse.urlencode(parameters)


def directory(repo, root, revision="master"):
    result = json.loads(request(url(repo, "/files", Revision=revision, Root=root, Recursive="false")))
    if not result.get("Success"):
        raise ValueError(result.get("Message", "Directory request failed"))
    return result["Data"]


def inventory(pool, repo):
    root = directory(repo, "")
    head = root["LatestCommitter"]["ShortId"]
    revision = next(item["Revision"] for item in root["Files"] if item.get("Revision", "").startswith(head))
    pending = set()
    files = []
    listing = directory(repo, "models", revision) if repo == REPOS[0] else root
    while True:
        for entry in listing["Files"]:
            if entry["Type"] == "tree":
                pending.add(pool.submit(directory, repo, entry["Path"], revision))
            elif entry["Path"].lower().endswith(".zip"):
                entry["Revision"] = revision
                files.append(entry)
        if not pending:
            break
        future = next(as_completed(pending))
        pending.remove(future)
        listing = future.result()
    return files


def inspect(repo, entry):
    result = dict(repository=repo, path=entry["Path"], revision=entry["Revision"],
                  bytes=entry["Size"])
    download = url(repo, "", Revision=result["revision"], FilePath=result["path"])
    try:
        tail = request(download, "-131072")
        try:
            archive = zipfile.ZipFile(io.BytesIO(tail))
        except zipfile.BadZipFile:
            tail = request(download, "-2097152")
            archive = zipfile.ZipFile(io.BytesIO(tail))
        with archive:
            names = [name.replace("\\", "/") for name in archive.namelist()]
            gpt_dirs = {name.rpartition("/")[0] for name in names if name.lower().endswith(".ckpt")}
            weights = [item for item, name in zip(archive.infolist(), names)
                       if name.lower().endswith(".pth") and name.rpartition("/")[0] in gpt_dirs]
            if not weights:
                return dict(result, status="missing-pair")
            headers = []
            for weight in weights:
                offset = weight.header_offset + entry["Size"] - len(tail)
                local = request(download, f"{offset}-{offset + 65535}")
                if local[:4] != b"PK\x03\x04":
                    raise ValueError("Invalid local ZIP header")
                name_size, extra_size = struct.unpack_from("<HH", local, 26)
                compressed = local[30 + name_size + extra_size:]
                if weight.compress_type == zipfile.ZIP_STORED:
                    prefix = compressed[:4]
                elif weight.compress_type == zipfile.ZIP_DEFLATED:
                    prefix = zlib.decompressobj(-15).decompress(compressed, 4)
                else:
                    raise ValueError("Unsupported ZIP compression")
                headers.append(prefix[:2] if prefix[2:4] == b"\x03\x04" else b"")
            variants = {ARCHITECTURES.get(header, "unknown") for header in headers}
            if len(variants) != 1 or "unknown" in variants:
                return dict(result, status="unknown")
            parts = result["path"].split("/")
            name = Path(parts[-1]).stem.removesuffix("_ZH").removesuffix("_EN").removesuffix("_JA").removesuffix("_KO")
            language = LANGUAGES.get(parts[1], "unknown")
            if repo == REPOS[0]:
                match = re.fullmatch(r"(.+)-(zh|ja|en|ko)_voice", name)
                if not match:
                    return dict(result, status="unknown")
                name, language = match.groups()
                name = name.replace("_", " ")
            return dict(result, status="supported", architecture=variants.pop(), weightType="lora" if headers[0] in LORA_MARKERS else "full",
                        name=name,
                        category=parts[0] if repo == REPOS[1] else "蔚蓝档案",
                        language=language,
                        audioCount=sum(name.lower().endswith(AUDIO_EXTENSIONS) for name in names))
    except Exception as error:
        return dict(result, status="error", error=str(error))


def azur_lane():
    repo = "Moear/AzurLane-GPT-SoVITS-v2ProPlus"
    revision = json.loads(request(f"https://huggingface.co/api/models/{repo}"))["sha"]
    files = json.loads(request(f"https://huggingface.co/api/models/{repo}/tree/{revision}?recursive=true"))
    sizes = {item["path"]: item["size"] for item in files if item["type"] == "file"}
    base = f"https://huggingface.co/{repo}/resolve/{revision}/"
    metadata = json.loads(request(base + "metadata/voices.json"))
    bundle = "neiroha-all-characters.zip"
    with zipfile.ZipFile(io.BytesIO(request(base + bundle, "-524288"))) as archive:
        references = set(archive.namelist())
    sovits = "all-characters/s2/azur-lane-all-v2proplus-20261119_e8_s12712.pth"
    if request(base + sovits, "0-3") != b"06\x03\x04":
        raise ValueError("Azur Lane SoVITS architecture changed")
    models = []
    for language, epoch in (("ja", 12), ("zh", 14)):
        gpt = f"all-characters/s1/azur-lane-all-v2proplus-20261119-e{epoch}.ckpt"
        models.append(dict(id=f"azurlane-{language}-{revision}", name=f"Azur Lane ({language})",
                           gpt=dict(path=gpt, bytes=sizes[gpt]), sovits=dict(path=sovits, bytes=sizes[sovits]),
                           references=dict(path=bundle, bytes=sizes[bundle])))
    by_language = dict(zip(("ja", "zh"), models))
    voices = []
    for voice in metadata["voices"]:
        language = voice["reference_language"]
        model = by_language[language]
        reference = voice["reference"]
        if reference["preset_path"] not in references or not reference["text"].strip():
            raise ValueError("Missing Azur Lane reference: " + voice["id"])
        names = sorted({voice[key] for key in ("name_zh", "name_ja", "name_en")
                        if voice.get(key) and voice[key] != voice["name"]})
        english_name = voice.get("name_en")
        voices.append(dict(repository=repo, revision=revision, path=reference["preset_path"],
                           bytes=sum(model[key]["bytes"] for key in ("gpt", "sovits", "references")),
                           name=voice["name"], category="碧蓝航线", language=language,
                           architecture="v2ProPlus", weightType="full", audioCount=1,
                           preset=dict(model=model["id"], transcript=reference["text"]),
                           **({"names": names} if names else {}),
                           **({"englishName": english_name} if english_name and english_name != voice["name"] else {})))
    return models, voices


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--report", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--workers", type=int, default=8)
    args = parser.parse_args()
    args.report.parent.mkdir(parents=True, exist_ok=True)
    previous = json.loads(args.report.read_text(encoding="utf-8")) if args.report.exists() else []
    cached = {(item["repository"], item["path"], item["revision"]): item for item in previous
              if item.get("inspection") == 2 and item["status"] != "error"}
    results = []
    with ThreadPoolExecutor(max_workers=args.workers) as pool:
        files = [(repo, entry) for repo in REPOS for entry in inventory(pool, repo)]
        print(f"Enumerated {len(files)} ZIPs", flush=True)
        pending = []
        for repo, entry in files:
            prior = cached.get((repo, entry["Path"], entry["Revision"]))
            if prior:
                if repo == REPOS[1] and prior["status"] == "supported":
                    prior["language"] = LANGUAGES.get(entry["Path"].split("/")[1], "unknown")
                results.append(prior)
            else:
                pending.append(pool.submit(inspect, repo, entry))
        for future in as_completed(pending):
            results.append(dict(future.result(), inspection=2))
            if len(results) % 50 == 0:
                args.report.write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")
                print(len(results), dict(Counter(item["status"] for item in results)), flush=True)
    results.sort(key=lambda item: (item["repository"], item["path"]))
    args.report.write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")
    summary = {repo: dict(Counter(item["status"] for item in results if item["repository"] == repo)) for repo in REPOS}
    print(json.dumps(summary, ensure_ascii=False), flush=True)
    if any(item["status"] == "error" for item in results):
        raise SystemExit("Some packages could not be inspected; rerun to retry before updating the catalog.")
    categories = {item["path"].split("/")[0] for item in results if item["repository"] == REPOS[1]} | {"碧蓝航线"}
    featured = ["蔚蓝档案", "原神"]
    catalog = dict(schema=1, checkedAt=datetime.now(timezone.utc).isoformat(), audit=summary,
                   categories=featured + sorted(categories.difference(featured)),
                   voices=[{k: v for k, v in item.items() if k not in {"status", "inspection"}}
                           for item in results if item["status"] == "supported"])
    catalog["sharedModels"], presets = azur_lane()
    catalog["voices"].extend(presets)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(catalog, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
