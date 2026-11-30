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
  curl -sS --max-time 150 -H "$AUTH_H1" -H "Referer: ${B}" -H "Content-Type: application/json" \
    -d '{"Detach":false,"Tty":false}' "${API}/exec/${ex}/start" | tr -d '\000' | tr -c '[:print:]\n' ' '
  echo
}
echo "== quem e 172.20.0.1 (gw do prod3): MAC e vizinhos"
xrun 'chroot /host sh -c "ip neigh show 172.20.0.1; ip link show eth0 | head -1; cat /sys/class/net/eth0/address; cat /sys/class/net/eth0/mtu"'
echo "== comparar com outro vizinho que funciona (127.0.0.11 ->? e 1.1.1.1:443)"
xrun 'wget -q -T 5 -S -O /dev/null https://1.1.1.1/ 2>&1 | head -2; echo; wget -q -T 5 -S -O /dev/null http://google.com/ 2>&1 | head -2'
echo "== saida da prod4 para 31.220.102.169 (borda do site)"
curl -sS -m 10 -o /dev/null -w "  prod4 -> 31.220.102.169:443 %{http_code} %{time_total}s\n" -k https://31.220.102.169/ -H "Host: enois.ia.br" 2>&1 | tail -1
curl -sS -m 10 -o /dev/null -w "  prod4 -> 31.220.102.169:80 %{http_code} %{time_total}s\n" http://31.220.102.169/ -H "Host: enois.ia.br" 2>&1 | tail -1
