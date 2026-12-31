#!/usr/bin/env python3
"""Testes do gateway HTTP do Node Runtime (ADR-022).

Sobe o processo real com certificado Ed25519 do nó, cache de borda de exemplo e TLS de
verdade; prova que só conteúdo público confirmado é servido, que nada fora do cache vaza e
que métodos/rotas não permitidos são recusados.
"""

import http.client
import json
import os
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import time

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
GATEWAY = os.path.join(ROOT, "deploy", "node-runtime", "node-gateway.py")

PASS = 0


def check(name, condition, detail=""):
    global PASS
    if condition:
        PASS += 1
        print("[PASS] %s" % name)
    else:
        print("[FAIL] %s %s" % (name, detail), file=sys.stderr)
        raise SystemExit(1)


def run(cmd, **kwargs):
    result = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, **kwargs)
    if result.returncode != 0:
        raise RuntimeError("%s falhou: %s" % (cmd, result.stderr))
    return result


def make_cert(directory):
    key = os.path.join(directory, "node.key")
    csr = os.path.join(directory, "node.csr")
    crt = os.path.join(directory, "node.crt")
    run(["openssl", "genpkey", "-algorithm", "ED25519", "-out", key])
    run(["openssl", "req", "-new", "-key", key, "-subj", "/CN=ENOIS-NODE-nd_gw", "-out", csr])
    run(["openssl", "x509", "-req", "-in", csr, "-signkey", key, "-days", "1", "-out", crt])
    return crt, key


def write_entry(edge, kind, content_id, body, version, confirmed=None):
    directory = os.path.join(edge, kind)
    os.makedirs(directory, exist_ok=True)
    with open(os.path.join(directory, content_id + ".json"), "w", encoding="utf-8") as handle:
        handle.write(body)
    with open(os.path.join(directory, content_id + ".version"), "w", encoding="utf-8") as handle:
        handle.write("%d\n" % version)
    if confirmed is not None:
        with open(os.path.join(directory, content_id + ".confirmed"), "w", encoding="utf-8") as handle:
            handle.write("%d\n" % confirmed)


def start_gateway(home, extra_env=None):
    env = os.environ.copy()
    env.update({
        "NODE_HOME": home,
        "NODE_GATEWAY_BIND": "127.0.0.1",
        "NODE_GATEWAY_PORT": "0",
        "NODE_GATEWAY_RATE_PER_SEC": "100",
        "NODE_GATEWAY_RATE_BURST": "200",
    })
    if extra_env:
        env.update(extra_env)
    process = subprocess.Popen([sys.executable, GATEWAY], env=env, stdout=subprocess.PIPE,
        stderr=subprocess.PIPE, text=True)
    line = process.stdout.readline().strip()
    if not line.startswith("[gateway] ouvindo https://127.0.0.1:"):
        stderr = process.stderr.read() if process.poll() is not None else ""
        process.kill()
        raise RuntimeError("gateway não anunciou a porta: %r %s" % (line, stderr))
    port = int(line.rsplit(":", 1)[1].split(" ", 1)[0])
    return process, port


def request(port, method, path, headers=None):
    context = ssl._create_unverified_context()
    connection = http.client.HTTPSConnection("127.0.0.1", port, context=context, timeout=5)
    connection.request(method, path, headers=headers or {})
    response = connection.getresponse()
    body = response.read()
    result = (response.status, dict(response.getheaders()), body)
    connection.close()
    return result


def main():
    tmp = tempfile.mkdtemp(prefix="enois-gateway-test-")
    try:
        crt, key = make_cert(tmp)
        home = os.path.join(tmp, "home")
        os.makedirs(os.path.join(home, "edge"), exist_ok=True)
        shutil.copy(crt, os.path.join(home, "node.crt"))
        shutil.copy(key, os.path.join(home, "node.key"))
        # arquivos que NUNCA podem ser alcançados por path traversal
        with open(os.path.join(home, "node.json"), "w", encoding="utf-8") as handle:
            handle.write('{"nodeId":"nd_gw"}')
        with open(os.path.join(home, "api-key"), "w", encoding="utf-8") as handle:
            handle.write("enk_segredo\n")

        edge = os.path.join(home, "edge")
        perfil = '{"username":"ana","bio":"publico"}'
        comunidade = '{"id":"cm_1","name":"Comunidade"}'
        write_entry(edge, "PROFILE", "ana", perfil, 3, confirmed=3)
        write_entry(edge, "COMMUNITY", "cm_1", comunidade, 2, confirmed=2)
        write_entry(edge, "PROFILE", "semconf", '{"username":"semconf"}', 7, confirmed=None)
        write_entry(edge, "PROFILE", "velho", '{"username":"velho"}', 5, confirmed=4)
        write_entry(edge, "FEED", "x", '{"feed":"privado"}', 1, confirmed=1)

        process, port = start_gateway(home)
        try:
            status, headers, body = request(port, "GET", "/gateway/health")
            check("health responde 200 sem sessao", status == 200 and json.loads(body)["status"] == "ok",
                "%s %s" % (status, body))
            status, headers, body = request(port, "HEAD", "/gateway/health")
            check("HEAD no health devolve 200 sem corpo", status == 200 and body == b"", "%s %r" % (status, body))

            status, headers, body = request(port, "GET", "/gateway/content/PROFILE/ana")
            check("perfil confirmado e servido", status == 200 and body.decode("utf-8") == perfil,
                "%s %s" % (status, body))
            check("content-type e cache publico", headers.get("Content-Type", "").startswith("application/json")
                and headers.get("Cache-Control") == "public, max-age=60", str(headers))
            check("etag e versao publicados", headers.get("ETag") == '"v3"' and headers.get("X-Content-Version") == "3"
                and headers.get("X-Content-Kind") == "PROFILE", str(headers))
            check("cabecalhos de segurança presentes", headers.get("X-Content-Type-Options") == "nosniff"
                and headers.get("Content-Security-Policy") == "default-src 'none'", str(headers))

            status, headers, body = request(port, "GET", "/gateway/content/COMMUNITY/cm_1")
            check("comunidade confirmada e servida", status == 200 and body.decode("utf-8") == comunidade,
                "%s %s" % (status, body))

            status, headers, body = request(port, "GET", "/gateway/content/PROFILE/ana", {"If-None-Match": '"v3"'})
            check("ETag igual devolve 304 sem corpo", status == 304 and body == b"", "%s %r" % (status, body))

            status, headers, body = request(port, "HEAD", "/gateway/content/PROFILE/ana")
            check("HEAD do conteudo mede sem corpo", status == 200 and body == b""
                and headers.get("Content-Length") == str(len(perfil.encode("utf-8"))), "%s %s" % (status, headers))

            for content_id, label in (("semconf", "sem confirmacao"), ("velho", "confirmacao de versao antiga")):
                status, headers, body = request(port, "GET", "/gateway/content/PROFILE/" + content_id)
                check("entrada %s devolve 404" % label, status == 404
                    and json.loads(body)["code"] == "CONTENT_NOT_CACHED", "%s %s" % (status, body))

            status, headers, body = request(port, "GET", "/gateway/content/PROFILE/naoexiste")
            check("entrada inexistente devolve 404", status == 404, "%s %s" % (status, body))

            status, headers, body = request(port, "GET", "/gateway/content/FEED/x")
            check("kind fora da allowlist nao e servido", status == 404, "%s %s" % (status, body))

            for path in ("/gateway/content/PROFILE/..%2F..%2Fnode.json",
                    "/gateway/content/PROFILE/%2e%2e%2fapi-key",
                    "/gateway/content/PROFILE/ana/extra",
                    "/gateway/content/PROFILE/ana?x=1",
                    "/gateway/content/PROFILE/" + "a" * 129):
                status, headers, body = request(port, "GET", path)
                check("caminho proibido recusado: %s" % path[:55], status in (400, 404)
                    and b"enk_segredo" not in body and b"nodeId" not in body, "%s %s" % (status, body))

            status, headers, body = request(port, "POST", "/gateway/content/PROFILE/ana")
            check("POST recusado com 405", status == 405 and headers.get("Allow") == "GET, HEAD",
                "%s %s" % (status, headers))
            status, headers, body = request(port, "DELETE", "/gateway/content/PROFILE/ana")
            check("DELETE recusado com 405", status == 405, "%s %s" % (status, headers))
            status, headers, body = request(port, "GET", "/outra-rota")
            check("rota fora do gateway devolve 404", status == 404, "%s %s" % (status, body))
        finally:
            process.terminate()
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill()

        # Rate limit: burst 1, taxa baixa; segunda chamada imediata recebe 429.
        process, port = start_gateway(home, {"NODE_GATEWAY_RATE_PER_SEC": "0.1", "NODE_GATEWAY_RATE_BURST": "1"})
        try:
            first, _, _ = request(port, "GET", "/gateway/health")
            second, _, body = request(port, "GET", "/gateway/health")
            check("rajada acima do limite recebe 429", first == 200 and second == 429
                and json.loads(body)["code"] == "GATEWAY_RATE_LIMITED", "%s %s %s" % (first, second, body))
        finally:
            process.terminate()
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill()

        # Sem certificado/chave não sobe (TLS obrigatório, fail-closed).
        sem_tls = os.path.join(tmp, "sem-tls")
        os.makedirs(sem_tls, exist_ok=True)
        env = os.environ.copy()
        env.update({"NODE_HOME": sem_tls, "NODE_GATEWAY_PORT": "0"})
        failed = subprocess.run([sys.executable, GATEWAY], env=env, stdout=subprocess.PIPE,
            stderr=subprocess.PIPE, text=True, timeout=10)
        check("sem certificado o gateway nao sobe", failed.returncode == 2 and "TLS obrigatorio" in failed.stderr,
            "%s %s" % (failed.returncode, failed.stderr))

        print("Todos os cenarios do gateway passaram (%d assercoes)." % PASS)
        return 0
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


if __name__ == "__main__":
    raise SystemExit(main())
