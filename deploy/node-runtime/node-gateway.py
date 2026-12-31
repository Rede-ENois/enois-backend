#!/usr/bin/env python3
"""Gateway HTTP dos servidores cooperativos (ADR-022).

Expõe APENAS conteúdo público já confirmado no cache de borda do nó (`$NODE_HOME/edge/`),
sobre TLS com o certificado do nó emitido pelo Control Plane. Não é proxy aberto: não lê
arquivo fora do cache, não interpreta sessão de usuário, não aceita escrita e não repassa
credencial. A autorização é a classe do conteúdo (allowlist PROFILE/COMMUNITY), que já é
igual para todo mundo e não depende de quem lê — o Control Plane continua dono de qualquer
decisão sobre usuário.
"""

import http.server
import json
import os
import re
import socketserver
import ssl
import stat
import sys
import threading
import time
import urllib.parse

NODE_HOME = os.environ.get("NODE_HOME", "/var/lib/enois-node")
BIND = os.environ.get("NODE_GATEWAY_BIND", "0.0.0.0")
PORT = int(os.environ.get("NODE_GATEWAY_PORT", "8443"))
TLS_CERT = os.environ.get("NODE_GATEWAY_TLS_CERT", os.path.join(NODE_HOME, "node.crt"))
TLS_KEY = os.environ.get("NODE_GATEWAY_TLS_KEY", os.path.join(NODE_HOME, "node.key"))
EDGE_DIR = os.path.join(NODE_HOME, "edge")
MAX_BODY_BYTES = 1024 * 1024
MAX_ID_LENGTH = 128
CONCURRENT_REQUESTS = int(os.environ.get("NODE_GATEWAY_CONCURRENCY", "32"))
REQUESTS_PER_SECOND = float(os.environ.get("NODE_GATEWAY_RATE_PER_SEC", "20"))
RATE_BURST = float(os.environ.get("NODE_GATEWAY_RATE_BURST", "40"))

ALLOWED_KINDS = {"PROFILE", "COMMUNITY"}
# Cabeçalho e diretório saem de constantes, nunca do texto recebido na URL.
KIND_HEADER = {"PROFILE": "PROFILE", "COMMUNITY": "COMMUNITY"}
KIND_DIR = {"PROFILE": "PROFILE", "COMMUNITY": "COMMUNITY"}
ID_PATTERN = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._@-]{0,127}$")
VERSION_PATTERN = re.compile(r"^[1-9][0-9]{0,18}$")


class RateLimiter:
    """Token bucket por IP de origem; memória limitada para não virar superfície de DoS."""

    def __init__(self, rate_per_second, burst):
        self.rate = max(0.1, rate_per_second)
        self.burst = max(1.0, burst)
        self.lock = threading.Lock()
        self.buckets = {}

    def allow(self, address):
        now = time.monotonic()
        with self.lock:
            if len(self.buckets) > 4096 and address not in self.buckets:
                self.buckets.clear()
            tokens, last = self.buckets.get(address, (self.burst, now))
            tokens = min(self.burst, tokens + (now - last) * self.rate)
            if tokens < 1.0:
                self.buckets[address] = (tokens, now)
                return False
            self.buckets[address] = (tokens - 1.0, now)
            return True


class GatewayServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True
    request_queue_size = 64

    def __init__(self, address, handler, ssl_context):
        self.ssl_context = ssl_context
        self.slots = threading.BoundedSemaphore(max(1, CONCURRENT_REQUESTS))
        super().__init__(address, handler)

    def process_request_thread(self, request, client_address):
        try:
            super().process_request_thread(request, client_address)
        finally:
            self.slots.release()

    def process_request(self, request, client_address):
        self.slots.acquire()
        try:
            request.settimeout(10)
            secure = self.ssl_context.wrap_socket(request, server_side=True)
            super().process_request(secure, client_address)
        except Exception:
            self.slots.release()
            try:
                request.close()
            except OSError:
                pass

    def handle_error(self, request, client_address):
        # Handshake/parse errors are expected from scanners; do not print request contents.
        pass


class GatewayHandler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "enois-gateway"
    sys_version = ""

    def log_message(self, format, *args):
        # Nunca loga cabeçalho nem query; só método, caminho e status.
        sys.stdout.write("[gateway] %s %s\n" % (self.command, self.path.split("?", 1)[0]))
        sys.stdout.flush()

    def do_GET(self):
        self._dispatch(head_only=False)

    def do_HEAD(self):
        self._dispatch(head_only=True)

    def do_POST(self):
        self._method_not_allowed()

    def do_PUT(self):
        self._method_not_allowed()

    def do_PATCH(self):
        self._method_not_allowed()

    def do_DELETE(self):
        self._method_not_allowed()

    def do_OPTIONS(self):
        self._method_not_allowed()

    def _dispatch(self, head_only):
        self.close_connection = True
        if not self.server.rate_limiter.allow(self.client_address[0]):
            self._json(429, {"code": "GATEWAY_RATE_LIMITED", "message": "Muitas requisicoes."}, head_only)
            return
        parsed = urllib.parse.urlsplit(self.path)
        if parsed.query:
            self._json(400, {"code": "GATEWAY_QUERY_NOT_ALLOWED", "message": "Query nao permitida."}, head_only)
            return
        raw_path = parsed.path
        if raw_path == "/gateway/health":
            self._json(200, {"status": "ok", "service": "enois-gateway"}, head_only)
            return
        prefix = "/gateway/content/"
        if not raw_path.startswith(prefix):
            self._json(404, {"code": "GATEWAY_NOT_FOUND", "message": "Rota nao encontrada."}, head_only)
            return
        parts = raw_path[len(prefix):].split("/")
        if len(parts) != 2:
            self._json(404, {"code": "GATEWAY_NOT_FOUND", "message": "Conteudo nao encontrado."}, head_only)
            return
        try:
            kind = urllib.parse.unquote(parts[0], errors="strict")
            content_id = urllib.parse.unquote(parts[1], errors="strict")
        except (UnicodeDecodeError, ValueError):
            self._json(400, {"code": "GATEWAY_PATH_INVALID", "message": "Caminho invalido."}, head_only)
            return
        if kind not in ALLOWED_KINDS or not valid_content_id(content_id):
            self._json(404, {"code": "CONTENT_NOT_FOUND", "message": "Conteudo nao encontrado."}, head_only)
            return
        safe_kind = KIND_HEADER[kind]
        entry = read_confirmed_entry(safe_kind, content_id)
        if entry is None:
            self._json(404, {"code": "CONTENT_NOT_CACHED", "message": "Conteudo nao disponivel neste no."},
                head_only)
            return
        version, body = entry
        etag = '"v%d"' % version
        if self.headers.get("If-None-Match", "").strip() == etag:
            self.send_response(304)
            self.send_header("ETag", etag)
            self.send_header("Cache-Control", "public, max-age=60")
            security_headers(self)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        self.send_response(200)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("ETag", etag)
        self.send_header("X-Content-Version", str(version))
        self.send_header("X-Content-Kind", safe_kind)
        self.send_header("Cache-Control", "public, max-age=60")
        security_headers(self)
        self.end_headers()
        if not head_only:
            self.wfile.write(body)

    def _method_not_allowed(self):
        self.send_response(405)
        self.send_header("Allow", "GET, HEAD")
        self.send_header("Content-Length", "0")
        security_headers(self)
        self.end_headers()

    def _json(self, status, payload, head_only):
        body = json.dumps(payload, separators=(",", ":")).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        security_headers(self)
        self.end_headers()
        if not head_only:
            self.wfile.write(body)


def security_headers(handler):
    handler.send_header("X-Content-Type-Options", "nosniff")
    handler.send_header("Content-Security-Policy", "default-src 'none'")
    handler.send_header("Referrer-Policy", "no-referrer")
    handler.send_header("Connection", "close")


def valid_content_id(content_id):
    if not content_id or len(content_id) > MAX_ID_LENGTH:
        return False
    if content_id in (".", "..") or ".." in content_id:
        return False
    return bool(ID_PATTERN.match(content_id))


def read_small_text(path):
    flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0)
    try:
        fd = os.open(path, flags)
    except OSError:
        return None
    try:
        info = os.fstat(fd)
        if not stat.S_ISREG(info.st_mode) or info.st_size > 32:
            return None
        return os.read(fd, 33).decode("ascii", errors="strict").strip()
    except (OSError, UnicodeDecodeError):
        return None
    finally:
        os.close(fd)


def read_confirmed_entry(kind, content_id):
    """Só serve entrada cuja confirmação do Control Plane bate com a versão guardada."""
    directory = os.path.join(EDGE_DIR, KIND_DIR[kind])
    # O caminho é montado a partir do nome lido do diretório (não do texto da URL): o id só
    # escolhe uma entrada existente e nunca vira segmento de caminho novo.
    try:
        names = os.listdir(directory)
    except OSError:
        return None
    suffix = ".json"
    expected = content_id + suffix
    matched = next((name for name in names if name == expected), None)
    if matched is None or not matched.endswith(suffix):
        return None
    base = os.path.join(directory, matched[: -len(suffix)])
    version = read_small_text(base + ".version")
    confirmed = read_small_text(base + ".confirmed")
    if not version or not confirmed or version != confirmed or not VERSION_PATTERN.match(version):
        return None
    flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0)
    try:
        fd = os.open(base + ".json", flags)
    except OSError:
        return None
    try:
        info = os.fstat(fd)
        if not stat.S_ISREG(info.st_mode) or info.st_size <= 0 or info.st_size > MAX_BODY_BYTES:
            return None
        body = os.read(fd, MAX_BODY_BYTES + 1)
    except OSError:
        return None
    finally:
        os.close(fd)
    if not body or len(body) > MAX_BODY_BYTES:
        return None
    return int(version), body


def main():
    if not os.path.isfile(TLS_CERT) or not os.path.isfile(TLS_KEY):
        sys.stderr.write("[gateway] TLS obrigatorio: sem certificado/chave do no, gateway nao sobe\n")
        return 2
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    try:
        context.load_cert_chain(certfile=TLS_CERT, keyfile=TLS_KEY)
    except (OSError, ssl.SSLError) as error:
        sys.stderr.write("[gateway] falha ao carregar TLS do no: %s\n" % error.__class__.__name__)
        return 2
    server = GatewayServer((BIND, PORT), GatewayHandler, context)
    server.rate_limiter = RateLimiter(REQUESTS_PER_SECOND, RATE_BURST)
    actual = server.server_address[1]
    sys.stdout.write("[gateway] ouvindo https://%s:%d (somente cache publico confirmado)\n" % (BIND, actual))
    sys.stdout.flush()
    try:
        server.serve_forever(poll_interval=0.5)
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
