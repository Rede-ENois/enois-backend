#!/bin/sh
AUTH_H1="X-API-Key: ${PORTAINER_API_KEY}"
B="${PORTAINER_BASE_URL}"
auth() { curl -sS --max-time 20 -H "$AUTH_H1" -H "Referer: ${B}" "$@"; }
API="${B}/api/endpoints/7/docker"
CID=$(auth "${API}/containers/enois-traefik/json" | python3 -c 'import json,sys; print(json.load(sys.stdin)["Id"])' 2>/dev/null)
CMD='ip -4 -o addr 2>/dev/null || cat /proc/net/fib_trie | grep -B1 "32 host" | grep -o "[0-9.]*\\.[0-9]*" | sort -u; for h in 172.17.0.1 172.18.0.1 172.19.0.1 172.20.0.1; do wget -q -T 4 -O /dev/null http://$h:8106/ && echo "$h:8106 ok" || echo "$h:8106 falhou"; done; true'
json=$(printf '%s' "$CMD" | python3 -c 'import json,sys; print(json.dumps({"AttachStdout":True,"AttachStderr":True,"Cmd":["sh","-c",sys.stdin.read()]}))')
auth -H "Content-Type: application/json" -d "$json" "${API}/containers/${CID}/exec" > /tmp/x.json
ex=$(python3 -c 'import json; print(json.load(open("/tmp/x.json")).get("Id",""))')
echo "exec=${ex}"
curl -sS --max-time 60 -H "$AUTH_H1" -H "Referer: ${B}" -H "Content-Type: application/json" \
  -d '{"Detach":false,"Tty":false}' "${API}/exec/${ex}/start" \
  | tr -d '\000' | tr -c '[:print:]\n' ' ' | head -c 3000
echo