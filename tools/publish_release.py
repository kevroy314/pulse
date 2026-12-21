#!/usr/bin/env python3
"""Publish a release APK to the download page.

    publish_release.py <apk> <version_name> <version_code> [notes]

Copies the APK into the releases folder (default ~/.local/share/pulse/releases,
override with PULSE_RELEASES_DIR), records it in releases.json, refreshes
pulse-latest.apk, and rewrites index.html. serve_releases.py serves that folder.
"""
import hashlib
import html
import json
import os
import shutil
import sys
import time
from pathlib import Path

KEEP = 10

DIR = Path(os.environ.get("PULSE_RELEASES_DIR", Path.home() / ".local/share/pulse/releases"))


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def write_atomic(path: Path, text: str) -> None:
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_text(text)
    os.replace(tmp, path)


def render(releases: list[dict]) -> str:
    latest = releases[0] if releases else None
    rows = []
    for r in releases:
        when = time.strftime("%d %b %Y, %H:%M", time.localtime(r["published_at"] / 1000))
        notes = html.escape(r.get("notes") or "")
        rows.append(
            f"""<li><a href="{html.escape(r['file'])}">{html.escape(r['version_name'])}</a>
  <span class="m">build {r['version_code']} · {when} · {r['size'] / 1e6:.1f} MB</span>
  {f'<div class="n">{notes}</div>' if notes else ''}
  <div class="h">sha256 {r['sha256']}</div></li>"""
        )
    button = (
        f'<a class="btn" href="pulse-latest.apk">Download Pulse {html.escape(latest["version_name"])}</a>'
        if latest
        else "<p>No builds yet.</p>"
    )
    return f"""<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Pulse downloads</title>
<style>
 body {{ font: 16px/1.5 system-ui, sans-serif; background: #121014; color: #ede9f0; margin: 0; padding: 24px; max-width: 640px; }}
 h1 {{ font-weight: 600; margin: 0 0 4px; }}
 p {{ color: #9b95a3; }}
 .btn {{ display: block; text-align: center; background: #e5484d; color: #fff; text-decoration: none;
        padding: 16px; border-radius: 28px; font-size: 18px; margin: 24px 0; }}
 ol {{ padding-left: 20px; }}
 li {{ margin-bottom: 16px; }}
 li a {{ color: #ede9f0; font-weight: 600; }}
 .m, .h {{ color: #9b95a3; font-size: 13px; }}
 .h {{ font-family: ui-monospace, monospace; font-size: 11px; word-break: break-all; }}
 .n {{ font-size: 14px; }}
</style></head><body>
<h1>Pulse</h1>
<p>Heart rate from the phone camera and flashlight. No ads, no accounts, no network access.</p>
{button}
<p>Open the downloaded file to install. The first time, Android asks you to allow installs from
your browser. Updates install over the top and keep your history, as long as they are signed
with the same key.</p>
<h2>All versions</h2>
<ol>
{''.join(rows)}
</ol>
</body></html>
"""


def main() -> None:
    if len(sys.argv) < 4:
        sys.exit(__doc__)
    apk = Path(sys.argv[1])
    name, code = sys.argv[2], int(sys.argv[3])
    notes = sys.argv[4] if len(sys.argv) > 4 else ""

    DIR.mkdir(parents=True, exist_ok=True)
    filename = f"Pulse-{name}-{code}.apk"
    dest = DIR / filename
    shutil.copyfile(apk, dest)

    index = DIR / "releases.json"
    try:
        releases = json.loads(index.read_text())
    except (OSError, json.JSONDecodeError):
        releases = []

    entry = {
        "version_name": name,
        "version_code": code,
        "file": filename,
        "notes": notes,
        "sha256": sha256(dest),
        "size": dest.stat().st_size,
        "published_at": int(time.time() * 1000),
    }
    # Rebuilding the same version replaces its entry.
    releases = [r for r in releases if r.get("version_code") != code] + [entry]
    releases.sort(key=lambda r: r["version_code"], reverse=True)
    for stale in releases[KEEP:]:
        (DIR / stale["file"]).unlink(missing_ok=True)
    releases = releases[:KEEP]

    shutil.copyfile(DIR / releases[0]["file"], DIR / "pulse-latest.apk.tmp")
    os.replace(DIR / "pulse-latest.apk.tmp", DIR / "pulse-latest.apk")
    write_atomic(index, json.dumps(releases, indent=2) + "\n")
    write_atomic(DIR / "index.html", render(releases))
    print(f"Published {filename} to {DIR} ({len(releases)} version(s) listed)")


if __name__ == "__main__":
    main()
