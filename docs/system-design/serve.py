#!/usr/bin/env python3
"""
Local static + live-comment server for the FormCoach System Design web app.

Zero external dependencies (Python 3 stdlib only). Binds strictly to 127.0.0.1.
Persists review comment threads to a JSON file so both the reader (in-browser)
and an AI agent (reading/writing the JSON file directly) can conduct two-way
threaded reviews and track resolved items.

Usage:
    python3 docs/system-design/serve.py
    python3 docs/system-design/serve.py --port 8799 --comments-file /path/to/comments.json
"""

import argparse
import json
import os
import posixpath
import threading
import urllib.parse
import uuid
from datetime import datetime, timezone
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
LOCK = threading.Lock()
COMMENTS_PATH: Path = BASE_DIR / "comments.json"


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def load_comments() -> list:
    if not COMMENTS_PATH.exists():
        return []
    try:
        data = json.loads(COMMENTS_PATH.read_text(encoding="utf-8"))
        if isinstance(data, dict) and isinstance(data.get("comments"), list):
            return data["comments"]
        if isinstance(data, list):
            return data
    except (OSError, json.JSONDecodeError):
        return []
    return []


def save_comments(comments: list) -> None:
    COMMENTS_PATH.parent.mkdir(parents=True, exist_ok=True)
    payload = {
        "schemaVersion": 1,
        "updatedAt": utc_now_iso(),
        "comments": comments,
    }
    tmp = COMMENTS_PATH.with_suffix(COMMENTS_PATH.suffix + ".tmp")
    tmp.write_text(json.dumps(payload, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    os.replace(tmp, COMMENTS_PATH)


class DesignDocHandler(SimpleHTTPRequestHandler):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, directory=str(BASE_DIR), **kwargs)

    def log_message(self, format, *args):  # noqa: A002
        # Concise request logging
        super().log_message(format, *args)

    def end_headers(self):
        # Avoid stale static caching during iterative document updates
        self.send_header("Cache-Control", "no-store")
        super().end_headers()

    def _send_json(self, status: int, body: dict) -> None:
        raw = json.dumps(body, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def _read_json(self) -> dict:
        length = int(self.headers.get("Content-Length", "0") or "0")
        if length <= 0 or length > 1_000_000:
            return {}
        raw = self.rfile.read(length)
        return json.loads(raw.decode("utf-8"))

    def do_GET(self):
        parsed = urllib.parse.urlsplit(self.path)
        if parsed.path == "/api/comments":
            with LOCK:
                comments = load_comments()
            self._send_json(200, {
                "storage": "file",
                "commentsFile": COMMENTS_PATH.name,
                "comments": comments,
            })
            return
        # Prevent serving the default comments.json as an accidental static secret leak outside /api
        norm = posixpath.normpath(parsed.path)
        if norm == "/":
            self.path = "/index.html"
        super().do_GET()

    def do_POST(self):
        parsed = urllib.parse.urlsplit(self.path)
        path = parsed.path.rstrip("/")

        if path == "/api/comments":
            try:
                body = self._read_json()
            except json.JSONDecodeError:
                self._send_json(400, {"error": "Invalid JSON"})
                return
            text = (body.get("text") or "").strip()
            if not text:
                self._send_json(400, {"error": "Comment text is required"})
                return
            now = utc_now_iso()
            comment = {
                "id": "c-" + uuid.uuid4().hex[:8],
                "sectionId": (body.get("sectionId") or "sec-overview").strip(),
                "sectionTitle": (body.get("sectionTitle") or "Document").strip(),
                "quote": (body.get("quote") or "").strip()[:500],
                "contextBefore": (body.get("contextBefore") or "").strip()[-80:],
                "contextAfter": (body.get("contextAfter") or "").strip()[:80],
                "status": "open",
                "createdAt": now,
                "updatedAt": now,
                "messages": [
                    {
                        "id": "m-" + uuid.uuid4().hex[:8],
                        "author": (body.get("author") or "user").strip(),
                        "text": text,
                        "action": body.get("action") or None,
                        "createdAt": now,
                    }
                ],
            }
            with LOCK:
                comments = load_comments()
                comments.insert(0, comment)
                save_comments(comments)
            self._send_json(201, {"comment": comment})
            return

        if path.startswith("/api/comments/") and path.endswith("/replies"):
            cid = path[len("/api/comments/") : -len("/replies")].strip("/")
            try:
                body = self._read_json()
            except json.JSONDecodeError:
                self._send_json(400, {"error": "Invalid JSON"})
                return
            text = (body.get("text") or "").strip()
            if not text:
                self._send_json(400, {"error": "Reply text is required"})
                return
            now = utc_now_iso()
            reply = {
                "id": "m-" + uuid.uuid4().hex[:8],
                "author": (body.get("author") or "user").strip(),
                "text": text,
                "action": body.get("action") or None,
                "createdAt": now,
            }
            with LOCK:
                comments = load_comments()
                target = next((c for c in comments if c.get("id") == cid), None)
                if not target:
                    self._send_json(404, {"error": "Comment thread not found"})
                    return
                target.setdefault("messages", []).append(reply)
                target["updatedAt"] = now
                if body.get("status") in ("open", "resolved"):
                    target["status"] = body["status"]
                save_comments(comments)
            self._send_json(201, {"comment": target, "reply": reply})
            return

        self._send_json(404, {"error": "Not found"})

    def do_PATCH(self):
        parsed = urllib.parse.urlsplit(self.path)
        path = parsed.path.rstrip("/")
        if not path.startswith("/api/comments/"):
            self._send_json(404, {"error": "Not found"})
            return
        cid = path[len("/api/comments/") :].strip("/")
        try:
            body = self._read_json()
        except json.JSONDecodeError:
            self._send_json(400, {"error": "Invalid JSON"})
            return
        with LOCK:
            comments = load_comments()
            target = next((c for c in comments if c.get("id") == cid), None)
            if not target:
                self._send_json(404, {"error": "Comment thread not found"})
                return
            if body.get("status") in ("open", "resolved"):
                target["status"] = body["status"]
            target["updatedAt"] = utc_now_iso()
            save_comments(comments)
        self._send_json(200, {"comment": target})

    def do_DELETE(self):
        parsed = urllib.parse.urlsplit(self.path)
        path = parsed.path.rstrip("/")
        if not path.startswith("/api/comments/"):
            self._send_json(404, {"error": "Not found"})
            return
        cid = path[len("/api/comments/") :].strip("/")
        with LOCK:
            comments = load_comments()
            new_comments = [c for c in comments if c.get("id") != cid]
            if len(new_comments) == len(comments):
                self._send_json(404, {"error": "Comment thread not found"})
                return
            save_comments(new_comments)
        self._send_json(200, {"deleted": cid})


def main() -> None:
    global COMMENTS_PATH
    parser = argparse.ArgumentParser(description="Serve FormCoach System Design with live review comments.")
    parser.add_argument("--host", default="127.0.0.1", help="Bind host (default: 127.0.0.1)")
    parser.add_argument("--port", type=int, default=8799, help="Port (default: 8799)")
    parser.add_argument(
        "--comments-file",
        default=str(BASE_DIR / "comments.json"),
        help="Path to JSON file storing review comment threads",
    )
    args = parser.parse_args()
    COMMENTS_PATH = Path(args.comments_file).expanduser().resolve()
    server = ThreadingHTTPServer((args.host, args.port), DesignDocHandler)
    print(f"FormCoach System Design running at http://{args.host}:{args.port}/index.html")
    print(f"Comments synced to: {COMMENTS_PATH}")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
