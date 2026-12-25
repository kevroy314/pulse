#!/usr/bin/env python3
"""Serve the Pulse download page: a static folder with the right type for APKs.

    serve_releases.py [--port 8817] [--bind 127.0.0.1] [--dir ~/.local/share/pulse/releases]

Runs behind the home proxy, which makes it public (no sign-in). Read-only: GET and HEAD only.
"""
import argparse
import functools
import os
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


class Handler(SimpleHTTPRequestHandler):
    extensions_map = {
        **SimpleHTTPRequestHandler.extensions_map,
        ".apk": "application/vnd.android.package-archive",
        ".json": "application/json",
    }

    def end_headers(self):
        # The page and pulse-latest.apk change on every release; versioned APKs never do.
        path = self.path.split("?", 1)[0]
        if path.endswith("/") or path.endswith((".html", ".json", "pulse-latest.apk")):
            self.send_header("Cache-Control", "no-cache")
        if path.endswith(".apk"):
            name = "Pulse-latest.apk" if path.endswith("pulse-latest.apk") else os.path.basename(path)
            self.send_header("Content-Disposition", f'attachment; filename="{name}"')
        super().end_headers()

    def list_directory(self, path):
        self.send_error(404)
        return None


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=8817)
    ap.add_argument("--bind", default="127.0.0.1")
    ap.add_argument("--dir", default=str(Path.home() / ".local/share/pulse/releases"))
    args = ap.parse_args()
    Path(args.dir).mkdir(parents=True, exist_ok=True)
    handler = functools.partial(Handler, directory=args.dir)
    with ThreadingHTTPServer((args.bind, args.port), handler) as httpd:
        print(f"serving {args.dir} on http://{args.bind}:{args.port}/", flush=True)
        httpd.serve_forever()


if __name__ == "__main__":
    main()
