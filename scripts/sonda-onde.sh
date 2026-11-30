#!/bin/sh
AUTH_H1="X-API-Key: ${PORTAINER_API_KEY}"
B="${PORTAINER_BASE_URL}"
auth() { curl -sS --max-time 20 -H "$AUTH_H1" -H "Referer: ${B}" "$@"; }
API="${B}/api/endpoints/7/docker"
auth "${API}/containers/enois-traefik/json" > /tmp/t.json
CID=$(python3 -c 'import json; print(json.load(open("/tmp/t.json"))["Id"])')
CMD='ls /var/log /logs /data 2>/dev/null; for f in /var/log/traefik.log /logs/traefik.log /data/traefik.log /var/log/access.log /logs/access.log; do [ -f $f ] && { echo "--- $f"; tail -25 $f; }; done; wget -q -T 6 -O /dev/null http://13.140.233.23:8106/ && echo ".23-ok-do-traefik" || echo ".23-FALHOU-do-traefik"'
json=$(printf '%s' "$CMD" | python3 -c 'import json,sys; print(json.dumps({"AttachStdout":True,"AttachStderr":True,"Cmd":["sh","-c",sys.stdin.read()]}))')
auth -H "Content-Type: application/json" -d "$json" "${API}/containers/${CID}/exec" > /tmp/x.json
ex=$(python3 -c 'import json; print(json.load(open("/tmp/x.json")).get("Id",""))')
echo "exec=$ex"
curl -sS --max-time 60 -H "$AUTH_H1" -H "Referer: ${B}" -H "Content-Type: application/json" -d '{"Detach":false,"Tty":false}' "${API}/exec/${ex}/start" | tr -d '\000' | tr -c '[:print:]\n' ' ' | head -c 5000
echo
