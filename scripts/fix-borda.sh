#!/bin/sh
AUTH_H1="X-API-Key: ${PORTAINER_API_KEY}"
B="${PORTAINER_BASE_URL}"
auth() { curl -sS --max-time 30 -H "$AUTH_H1" -H "Referer: ${B}" "$@"; }
API="${B}/api/endpoints/7/docker"
CID=$(cat "$RUNNER_TEMP/anexo-cid")

xrun() {
  cmd="$1"
  json=$(printf '%s' "$cmd" | python3 -c 'import json,sys; print(json.dumps({"AttachStdout":True,"AttachStderr":True,"Cmd":["sh","-c",sys.stdin.read()]}))')
  auth -H "Content-Type: application/json" -d "$json" "${API}/containers/${CID}/exec" > /tmp/x.json
  ex=$(python3 -c 'import json; print(json.load(open("/tmp/x.json")).get("Id",""))' 2>/dev/null)
  [ -z "$ex" ] && return 0
  curl -sS --max-time 90 -H "$AUTH_H1" -H "Referer: ${B}" -H "Content-Type: application/json" \
    -d '{"Detach":false,"Tty":false}' "${API}/exec/${ex}/start" | tr -d '\000' | tr -c '[:print:]\n' ' '
  echo
}

echo "== do anexo (rede do traefik)"
xrun 'wget -q -T 8 -O /dev/null http://13.140.233.23:8106/ && echo "ORIGEM ok do anexo" || echo "ORIGEM falhou do anexo"; wget -q -T 8 -O /dev/null http://172.20.0.1:8106/ && echo "gw:8106 ok" || echo "gw:8106 falhou"; ip -4 -o addr | awk "{print \$2, \$4}"'
echo "== host: placa, regras e o que escuta em 80/443"
xrun 'ip -4 -o addr | awk "{print \$2, \$4}"; echo "-- nft"; nft list ruleset 2>/dev/null | grep -nE "8106|dport (80|443)|DROP|REJECT|DNAT|accept" | head -40; echo "-- ss"; ss -ltnp 2>/dev/null | grep -E ":80 |:443 |:8106 " | head'
echo "== host: do proprio host, sem passar pelo filtro? (todas as interfaces)"
xrun 'for u in http://172.20.0.1:8106/ http://127.0.0.1:8106/ http://13.140.233.23:8106/; do wget -q -T 5 -O /dev/null "$u" && echo "$u ok" || echo "$u falhou"; done; cat /proc/sys/net/ipv4/conf/all/route_localnet'
echo "== origem responde a quem? (de prod4, de fora)"
curl -sS -m 10 -o /dev/null -w "  prod4: .23:8106 %{http_code} em %{time_total}s\n" http://13.140.233.23:8106/ || echo "  prod4: .23 falhou"