"""Petit serveur WebDAV pour les essais sur émulateur : un dossier de cet ordinateur, sans mot de passe ni chiffrement."""

import shutil
import sys
import threading
from email.utils import formatdate
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import quote, unquote, urlsplit
from xml.sax.saxutils import escape


def serve(root, port):
    """Sert [root] sur [port], dans un fil à part ; renvoie le journal des demandes."""
    root = Path(root).resolve()
    log = []

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def target(self, url=None):
            path = (root / unquote(urlsplit(url or self.path).path).strip("/")).resolve()
            return path if path == root or root in path.parents else root / "interdit"

        def answer(self, code, body=b"", kind="text/plain"):
            log.append(f"{self.command} {unquote(self.path)} {code}")
            self.send_response(code)
            self.send_header("Content-Type", kind)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def do_PROPFIND(self):
            self.rfile.read(int(self.headers.get("Content-Length", 0)))
            path = self.target()
            if not path.exists():
                return self.answer(404)
            found = [path] + (sorted(path.iterdir()) if path.is_dir() else [])
            parts = []
            for p in found:
                rel = "/" + "/".join(quote(x) for x in p.relative_to(root).parts)
                info = p.stat()
                kind = "<d:resourcetype><d:collection/></d:resourcetype>" if p.is_dir() else \
                    f"<d:resourcetype/><d:getcontentlength>{info.st_size}</d:getcontentlength>"
                parts.append(f"<d:response><d:href>{escape(rel)}</d:href><d:propstat><d:prop>{kind}<d:getlastmodified>"
                             f"{formatdate(info.st_mtime, usegmt=True)}</d:getlastmodified></d:prop></d:propstat></d:response>")
            body = f'<?xml version="1.0" encoding="utf-8"?><d:multistatus xmlns:d="DAV:">{"".join(parts)}</d:multistatus>'
            self.answer(207, body.encode(), "application/xml; charset=utf-8")

        def do_GET(self):
            path = self.target()
            self.answer(200, path.read_bytes()) if path.is_file() else self.answer(404)

        def do_PUT(self):
            body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
            path = self.target()
            if not path.parent.is_dir():
                return self.answer(409)
            path.write_bytes(body)
            self.answer(201)

        def do_MKCOL(self):
            path = self.target()
            if path.exists():
                return self.answer(405)
            path.mkdir()
            self.answer(201)

        def do_MOVE(self):
            source, target = self.target(), self.target(self.headers["Destination"])
            if target.exists() and self.headers.get("Overwrite") == "F":
                return self.answer(412)
            source.rename(target)
            self.answer(201)

        def do_DELETE(self):
            path = self.target()
            if not path.exists():
                return self.answer(404)
            shutil.rmtree(path) if path.is_dir() else path.unlink()
            self.answer(204)

        def log_message(self, *args):
            pass

    server = ThreadingHTTPServer(("0.0.0.0", port), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return log


if __name__ == "__main__":
    serve(sys.argv[1], int(sys.argv[2]))
    threading.Event().wait()
