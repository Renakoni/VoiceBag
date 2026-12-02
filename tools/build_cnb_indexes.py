"""Regenerate stable.json and bridges.json in a checkout of CNB's downloads branch.

Run after publishing mirror releases, with CNB_TOKEN set and GitHub CLI available.
Inspect and push both files together to publish the new indexes.
"""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import urllib.request


REPO = "Renakoni/VoiceBag"
CNB = f"https://cnb.cool/{REPO}/-"


def releases():
    page = 1
    while True:
        request = urllib.request.Request(
            f"https://api.cnb.cool/{REPO}/-/releases?page_size=100&page={page}",
            headers={"Accept": "application/json"},
        )
        request.add_unredirected_header("Authorization", "Bearer " + os.environ["CNB_TOKEN"])
        with urllib.request.urlopen(request, timeout=30) as response:
            batch = json.load(response)
        yield from (r for r in batch if not r["draft"] and not r["prerelease"])
        if len(batch) < 100:
            return
        page += 1


def text(url):
    with urllib.request.urlopen(url, timeout=30) as response:
        return response.read().decode("utf-8")


def android_apks(release):
    version = release["tag_name"].removeprefix("v")
    names = {f"VoiceBag-{version}-arm64.apk", f"Voicebox-{version}-arm64.apk"}
    return [asset for asset in release["assets"] if asset["name"] in names]


def stable(release):
    tag = release["tag_name"]
    props = dict(line.split("=", 1) for line in text(f"{CNB}/git/raw/{tag}/Android/gradle.properties").splitlines()
                 if line.startswith("voiceboxVersion"))
    version = props["voiceboxVersionName"]
    if tag != f"v{version}":
        raise ValueError(f"App version does not match {tag}")
    apk, = android_apks(release)
    sums = text(f"{CNB}/releases/download/{tag}/SHA256SUMS.txt")
    digest, = (line.split()[0] for line in sums.splitlines() if line.split() and line.split()[-1].lstrip("*") == apk["name"])
    upstream = json.loads(subprocess.check_output([
        "gh", "api", f"repos/{REPO}/releases/tags/{tag}", "-H", "Accept: application/vnd.github.full+json",
    ]))
    return {"tag": tag, "versionName": version, "versionCode": int(props["voiceboxVersionCode"]),
            "apk": {"name": apk["name"], "size": apk["size"], "url": apk["browser_download_url"], "sha256": digest},
            "notes": release["body"], "notesHtml": upstream["body_html"]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="Local checkout of the downloads branch")
    directory = parser.parse_args().directory
    published = list(releases())
    apps = (r for r in published if re.fullmatch(r"v\d+\.\d+\.\d+", r["tag_name"])
            and len(android_apks(r)) == 1 and any(a["name"] == "SHA256SUMS.txt" for a in r["assets"]))
    # CNB may give the repository-wide latest marker to a separately published bridge.
    app = max(apps, key=lambda r: (r["is_latest"], [int(n) for n in r["tag_name"][1:].split(".")]))
    bridges = []
    for release in published:
        tag = release["tag_name"]
        if re.fullmatch(r"[a-z0-9-]+-runtime-v\d+", tag):
            assets = [{key: a[key] for key in ("id", "name", "size", "browser_download_url")}
                      for a in release["assets"]]
            bridges.append({"tag_name": tag, "assets": assets})
    for name, data in (("stable.json", stable(app)), ("bridges.json", bridges)):
        (directory / name).write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
