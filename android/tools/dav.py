# Kleiner WebDAV-Testserver, nur auf 127.0.0.1 (im Emulator 10.0.2.2): python dav.py <Ordner> <Logdatei> <Port>. Name und Passwort sind beliebig.
# Wie Dav.kt der Tests: ETag aus Inhalt und Zeit, If-Match, If-None-Match. Aus dem Ordner kommt keine Anfrage heraus.
import os, re, sys, shutil, zlib, time, urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
ROOT = os.path.realpath(sys.argv[1]); LOG = open(sys.argv[2], "a", encoding="utf-8", buffering=1)
def local(p):
    f = os.path.realpath(os.path.join(ROOT, re.sub(r"^/remote\.php/(dav/files/[^/]+|webdav)", "", urllib.parse.unquote(urllib.parse.urlparse(p).path)).strip("/")))
    if f != ROOT and not f.startswith(ROOT + os.sep): raise PermissionError(p)
    return f
def tag(f): return "%x-%x" % (zlib.crc32(open(f, "rb").read()), int(os.stat(f).st_mtime * 1000))
class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass
    def out(self, code, body=b"", etag=None, typ="application/octet-stream"):
        self.send_response(code)
        if etag: self.send_header("ETag", '"%s"' % etag)
        self.send_header("Content-Type", typ); self.send_header("Content-Length", str(len(body))); self.end_headers()
        if self.command != "HEAD": self.wfile.write(body)
        LOG.write("%s %s %s -> %d\n" % (time.strftime("%H:%M:%S"), self.command, urllib.parse.unquote(self.path)[-90:], code))
    def go(self):
        n = int(self.headers.get("Content-Length") or 0); body = self.rfile.read(n) if n else b""
        m = self.command
        # fremder Host: eine Webseite im Browser dieses PCs, deren Name auf 127.0.0.1 zeigt
        if (self.headers.get("Host") or "").rsplit(":", 1)[0] not in ("127.0.0.1", "localhost", "10.0.2.2"): return self.out(403)
        try: f = local(self.path); to = local(self.headers["Destination"]) if m == "MOVE" else None
        except PermissionError: return self.out(403)
        if f == ROOT and m in ("DELETE", "MOVE"): return self.out(403)
        old = tag(f) if os.path.isfile(f) else None
        want = (self.headers.get("If-Match") or "").strip('"') or None
        if not self.headers.get("Authorization"):
            self.send_response(401); self.send_header("WWW-Authenticate", 'Basic realm="test"'); self.send_header("Content-Length", "0"); self.end_headers(); return
        if m == "OPTIONS": return self.out(200)
        if m in ("GET", "HEAD"): return self.out(404) if old is None else self.out(200, open(f, "rb").read(), old)
        if m == "PUT":
            if want and want != old or old and self.headers.get("If-None-Match") == "*": return self.out(412)
            if not os.path.isdir(os.path.dirname(f)): return self.out(409)
            open(f, "wb").write(body); return self.out(201 if old is None else 204, etag=tag(f))
        if m == "DELETE":
            if not os.path.exists(f): return self.out(404)
            if want and want != old: return self.out(412)
            shutil.rmtree(f) if os.path.isdir(f) else os.remove(f); return self.out(204)
        if m == "MKCOL":
            if os.path.exists(f): return self.out(405)
            try: os.mkdir(f)
            except OSError: return self.out(409)
            return self.out(201)
        if m == "MOVE":
            if not os.path.exists(f): return self.out(404)
            if os.path.exists(to): return self.out(412)
            os.rename(f, to); return self.out(201)
        if m == "PROPFIND":
            if not os.path.exists(f): return self.out(404)
            base = urllib.parse.urlparse(self.path).path.rstrip("/")
            es = [(base + "/" if os.path.isdir(f) else base, f)] + ([(base + "/" + urllib.parse.quote(e) + ("/" if os.path.isdir(os.path.join(f, e)) else ""), os.path.join(f, e)) for e in sorted(os.listdir(f))] if os.path.isdir(f) and self.headers.get("Depth") == "1" else [])
            x = '<?xml version="1.0"?><d:multistatus xmlns:d="DAV:">'
            for h, e in es:
                x += "<d:response><d:href>%s</d:href><d:propstat><d:prop>" % h
                x += ('<d:getetag>"%s"</d:getetag><d:getcontentlength>%d</d:getcontentlength><d:getlastmodified>%s</d:getlastmodified><d:resourcetype/>' % (tag(e), os.path.getsize(e), time.strftime("%a, %d %b %Y %H:%M:%S GMT", time.gmtime(os.stat(e).st_mtime)))) if os.path.isfile(e) else "<d:resourcetype><d:collection/></d:resourcetype>"
                x += "</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
            return self.out(207, (x + "</d:multistatus>").encode(), typ="application/xml")
        self.out(405)
    do_GET = do_HEAD = do_PUT = do_DELETE = do_MKCOL = do_MOVE = do_PROPFIND = do_OPTIONS = go
ThreadingHTTPServer(("127.0.0.1", int(sys.argv[3])), H).serve_forever()
