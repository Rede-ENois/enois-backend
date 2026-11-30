#!/bin/sh
AUTH_H1="X-API-Key: ${PORTAINER_API_KEY}"
B="${PORTAINER_BASE_URL}"
auth() { curl -sS --max-time 30 -H "$AUTH_H1" -H "Referer: ${B}" "$@"; }
API="${B}/api/endpoints/7/docker"
CID=$(cat "$RUNNER_TEMP/anexo-cid")
xrun() {
  json=$(printf '%s' "$1" | python3 -c 'import json,sys; print(json.dumps({"AttachStdout":True,"AttachStderr":True,"Cmd":["sh","-c",sys.stdin.read()]}))')
  auth -H "Content-Type: application/json" -d "$json" "${API}/containers/${CID}/exec" > /tmp/x.json
  ex=$(python3 -c 'import json; print(json.load(open("/tmp/x.json")).get("Id",""))' 2>/dev/null)
  [ -z "$ex" ] && return 0
  curl -sS --max-time 90 -H "$AUTH_H1" -H "Referer: ${B}" -H "Content-Type: application/json" \
    -d '{"Detach":false,"Tty":false}' "${API}/exec/${ex}/start" | tr -d '\000' | tr -c '[:print:]\n' ' '
  echo
}
echo "== de onde o traefik (172.20.0.2) chega na origem .23:8106?"
xrun 'for u in http://13.140.233.23:8106/ http://13.140.233.23:443/ http://172.20.0.1:8106/; do wget -S -T 6 -O /dev/null "$u" 2>&1 | grep -E "HTTP/|refused|timed|Connecting" | head -2; echo "-- $u"; done'
echo "== resolve 13.140.233.23 daqui"
xrun 'nslookup 13.140.233.23 2>/dev/null; nslookup vmi3689827.b7cloud.tech 2>/dev/null | tail -4'
echo "== prod4 direto na origem"
curl -sS -m 10 -o /dev/null -w "  prod4 .23:8106 %{http_code} %{time_total}s\n" http://13.140.233.23:8106/ || echo "prod4 falhou"
echo "== o site pelo DNS dele"
curl -sS -m 8 -o /dev/null -w "  enois.ia.br %{http_code}\n" https://enois.ia.br/ -H "Host: enois.ia.br" 2>&1 | tail -1
