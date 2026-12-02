"""Mirror published GitHub releases and their assets to the VoiceBag CNB repository."""

import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
from time import monotonic
from urllib.error import HTTPError
from urllib.parse import parse_qsl, quote, urlencode, urljoin, urlsplit
from urllib.request import Request, urlopen

from build_cnb_indexes import REPO

GITHUB_RELEASES = f"repos/{REPO}/releases"
CNB_API = "https://api.cnb.cool"
CNB_GIT = f"https://cnb.cool/{REPO}.git"
CNB_RELEASES = f"{CNB_API}/{REPO}/-/releases"
NEVER = datetime.min.replace(tzinfo=timezone.utc)
ASSET_MARKER = "\n\n<!-- voicebag-github-assets: "
UPLOAD_PROGRESS = re.compile(r"[# ]+([0-9]+(?:\.[0-9]+)?)%\s*$")
GIT_CNB = [
    "git", "-c", "credential.helper=",
    "-c", r"""credential.helper=!f() { if [ "$1" = get ]; then printf 'username=cnb\npassword=%s\n' "$CNB_TOKEN"; fi; }; f""",
]


def github(endpoint, *args):
    return json.loads(subprocess.check_output(["gh", "api", endpoint, *args]))


def timestamp(value):
    return datetime.fromisoformat(value.replace("Z", "+00:00")) if value else NEVER


def recent_tags():
    pages = github(f"{GITHUB_RELEASES}?per_page=100", "--paginate", "--slurp")
    since = datetime.now(timezone.utc) - timedelta(days=1)
    return [
        release["tag_name"]
        for page in pages for release in page
        if not release["draft"] and max(
            timestamp(release["published_at"]), timestamp(release.get("updated_at")),
            *(timestamp(asset.get("updated_at")) for asset in release["assets"]),
        ) >= since
    ]


def cnb(method, url, body=None, *, missing_ok=False, read_json=True):
    if not url.startswith(CNB_RELEASES + "/") and url != CNB_RELEASES:
        raise ValueError("Unexpected CNB release API URL")
    headers = {"Accept": "application/json", "Content-Type": "application/json"}
    request = Request(url, None if body is None else json.dumps(body).encode(), headers, method=method)
    request.add_unredirected_header("Authorization", "Bearer " + os.environ["CNB_TOKEN"])
    try:
        with urlopen(request, timeout=30) as response:
            return json.load(response) if read_json else None
    except HTTPError as error:
        if missing_ok and error.code == 404:
            return None
        raise RuntimeError(f"CNB release API {method} returned HTTP {error.code}") from None


def push_tag(tag):
    ref = f"refs/tags/{tag}"
    subprocess.run(["git", "check-ref-format", ref], check=True)
    local = subprocess.check_output(["git", "rev-parse", "--verify", f"{ref}^{{commit}}"], text=True).strip()
    remote = {
        name: revision for revision, name in (
            line.split() for line in subprocess.check_output(
                ["git", "ls-remote", CNB_GIT, ref, f"{ref}^{{}}"], text=True,
            ).splitlines()
        )
    }
    if ref not in remote:
        subprocess.run([*GIT_CNB, "push", CNB_GIT, f"{ref}:{ref}"], check=True)
    elif remote.get(f"{ref}^{{}}", remote[ref]) != local:
        raise RuntimeError(f"CNB tag {tag} points at a different commit")


def mirrored_asset_ids(body):
    _, marker, value = (body or "").rpartition(ASSET_MARKER)
    if marker and value.endswith(" -->"):
        try:
            return set(json.loads(value.removesuffix(" -->")))
        except (TypeError, ValueError):
            pass
    return None


def needs_upload(source, target, mirrored_ids):
    if target is None or source["size"] != target["size"] or target.get("expired_at"):
        return True
    if mirrored_ids is not None:
        return source["id"] not in mirrored_ids
    return timestamp(source.get("updated_at")) > timestamp(target.get("updated_at") or target.get("created_at"))


def put_asset(url, path, name, expected_size):
    # Curl reports progress on stderr. Only emit the numeric meter to keep signed URLs out of Actions logs.
    with subprocess.Popen([
        "curl", "--fail", "--progress-bar", "--retry", "3", "--retry-all-errors",
        "--connect-timeout", "30", "--speed-limit", "1024", "--speed-time", "120",
        "--output", os.devnull, "--write-out", "%{http_code} %{size_upload}",
        "--upload-file", str(path), url,
    ], stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, encoding="utf-8", errors="replace") as transfer:
        last_report = monotonic()
        for line in transfer.stderr:
            progress = UPLOAD_PROGRESS.fullmatch(line)
            if not progress:
                continue
            now = monotonic()
            if now - last_report >= 60:
                print(f"Uploading {name}: {progress[1]}%", flush=True)
                last_report = now
        result = transfer.stdout.read()
        if code := transfer.wait():
            raise RuntimeError(f"CNB upload failed for {name} (curl exit code {code})")
    status, uploaded = map(int, result.split())
    if not 200 <= status < 300:
        raise RuntimeError(f"CNB upload failed for {name} (HTTP {status})")
    if uploaded != expected_size:
        raise RuntimeError(f"Incomplete CNB asset {name} ({uploaded} of {expected_size} bytes uploaded)")


def upload_asset(release_url, source, target):
    name = source["name"]
    size = source["size"]
    print(f"Downloading {name} ({size} bytes) from GitHub", flush=True)
    with TemporaryDirectory() as temporary:
        path = Path(temporary) / "asset"
        with path.open("wb") as output:
            subprocess.run(
                ["gh", "api", f"{GITHUB_RELEASES}/assets/{source['id']}", "-H", "Accept: application/octet-stream"],
                stdout=output, check=True,
            )
        signed = cnb("POST", release_url + "/asset-upload-url", {
            "asset_name": name, "size": size, "overwrite": target is not None, "ttl": 0,
        })
        upload_url = signed["upload_url"]
        if urlsplit(upload_url).scheme != "https":
            raise ValueError("Expected an HTTPS CNB asset upload URL")
        print(f"Uploading {name} ({size} bytes) to CNB", flush=True)
        put_asset(upload_url, path, name, size)
        # CNB attaches the uploaded object to the release at confirmation.
        confirmation = urlsplit(urljoin(CNB_API, signed["verify_url"]))
        query = dict(parse_qsl(confirmation.query))
        query["ttl"] = 0
        cnb("POST", confirmation._replace(query=urlencode(query)).geturl(), {}, read_json=False)
    print(f"Mirrored {name} ({size} bytes)", flush=True)


def mirror(tag):
    encoded = quote(tag, safe="")
    source = github(f"{GITHUB_RELEASES}/tags/{encoded}")
    if source["draft"]:
        return
    push_tag(tag)
    desired = {
        "name": source["name"] or tag,
        "body": source["body"] or "",
        "prerelease": source["prerelease"],
        "draft": False,
        "make_latest": str(github(f"{GITHUB_RELEASES}/latest")["tag_name"] == tag).lower(),
    }
    target = cnb("GET", f"{CNB_RELEASES}/tags/{encoded}", missing_ok=True)
    if target is None:
        # Publish only when the initial asset set is ready for download.
        target = cnb("POST", CNB_RELEASES, desired | {"tag_name": tag, "draft": True, "make_latest": "false"})
    release_url = f"{CNB_RELEASES}/{target['id']}"
    assets = {asset["name"]: asset for asset in target.get("assets") or []}
    mirrored_ids = mirrored_asset_ids(target.get("body"))
    expected = [asset for asset in source["assets"] if asset["state"] == "uploaded"]
    payloads = []
    metadata = []
    for asset in expected:
        previous = assets.get(asset["name"])
        if not needs_upload(asset, previous, mirrored_ids):
            continue
        if asset["name"].lower().endswith(".json"):
            metadata.append((asset, previous))
        else:
            payloads.append((asset, previous))
    payloads.sort(key=lambda item: item[0]["size"], reverse=True)
    if payloads:
        with ThreadPoolExecutor(max_workers=3) as workers:
            uploads = [workers.submit(upload_asset, release_url, asset, previous) for asset, previous in payloads]
            for task in as_completed(uploads):
                task.result()
    for asset, previous in metadata:
        upload_asset(release_url, asset, previous)
    # A replacement can arrive on GitHub before an older upload finishes on CNB.
    desired["body"] += ASSET_MARKER + json.dumps(sorted(asset["id"] for asset in expected)) + " -->"
    current = target | {"make_latest": str(target["is_latest"]).lower()}
    if any(current.get(field) != value for field, value in desired.items()):
        cnb("PATCH", release_url, desired, read_json=False)
    print(f"Synced CNB release {tag}", flush=True)


def refresh_indexes():
    with TemporaryDirectory() as temporary:
        subprocess.run(["git", "clone", "--branch", "downloads", "--single-branch", "--depth", "1",
                        CNB_GIT, temporary], check=True)
        subprocess.run([sys.executable, str(Path(__file__).with_name("build_cnb_indexes.py")), temporary], check=True)
        if not subprocess.check_output(["git", "-C", temporary, "status", "--porcelain", "--",
                                        "stable.json", "bridges.json"]):
            return
        subprocess.run(["git", "-C", temporary, "add", "stable.json", "bridges.json"], check=True)
        subprocess.run([
            "git", "-C", temporary, "-c", "user.name=VoiceBag CI",
            "-c", "user.email=41898282+github-actions[bot]@users.noreply.github.com",
            "commit", "-m", "Refresh VoiceBag download indexes",
        ], check=True)
        subprocess.run([*GIT_CNB, "-C", temporary, "push", "origin", "HEAD:refs/heads/downloads"], check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("plan", "release", "indexes"))
    parser.add_argument("tag", nargs="?", default="")
    args = parser.parse_args()
    if args.action == "plan":
        print(json.dumps([args.tag] if args.tag else recent_tags()))
        return
    if not os.environ.get("CNB_TOKEN"):
        parser.exit(1, "Set the CNB_TOKEN repository secret with CNB code and release write access.\n")
    os.environ["GIT_TERMINAL_PROMPT"] = "0"
    os.environ["GCM_INTERACTIVE"] = "never"
    if args.action == "release":
        if not args.tag:
            parser.error("a release tag is required")
        mirror(args.tag)
    else:
        refresh_indexes()


if __name__ == "__main__":
    main()
