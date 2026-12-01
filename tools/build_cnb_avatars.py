"""Build missing community thumbnails in a checkout of CNB's downloads branch. Requires Pillow."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import io
import json
from pathlib import Path
import tempfile
from urllib.parse import unquote, urlsplit
from urllib.request import Request, urlopen

from PIL import Image


CATALOG = Path(__file__).resolve().parents[1] / "Android/app/src/main/assets/community-characters.json"
MAX_BYTES = 4 * 1024 * 1024


def build(root, url):
    source = urlsplit(url)
    target = (root / source.netloc / (unquote(source.path.lstrip("/")) + ".webp")).resolve()
    if source.scheme != "https" or source.query or source.fragment or not target.is_relative_to(root):
        raise ValueError(f"Unsupported avatar URL: {url}")
    if target.is_file():
        return
    with urlopen(Request(url, headers={"User-Agent": "VoiceBag-community-catalog"}), timeout=20) as response:
        data = response.read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES:
        raise ValueError(f"Avatar exceeds the app's size limit: {url}")
    target.parent.mkdir(parents=True, exist_ok=True)
    with Image.open(io.BytesIO(data)) as image:
        image.thumbnail((160, 160))
        with tempfile.NamedTemporaryFile(dir=target.parent, delete=False) as output:
            temp = Path(output.name)
        try:
            image.save(temp, "WEBP", quality=88)
            temp.replace(target)
        finally:
            temp.unlink(missing_ok=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="Local checkout of the downloads branch")
    root = (parser.parse_args().directory / "avatars").resolve()
    catalog = json.loads(CATALOG.read_text(encoding="utf-8"))
    urls = {item["avatar"] for repo in catalog.values() for item in repo.values() if item.get("avatar")}
    with ThreadPoolExecutor(max_workers=8) as pool:
        for _ in pool.map(lambda url: build(root, url), sorted(urls)):
            pass
