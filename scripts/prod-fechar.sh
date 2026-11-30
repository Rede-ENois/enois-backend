#!/bin/sh
AUTH_H1="X-API-Key: ${PORTAINER_API_KEY}"
B="${PORTAINER_BASE_URL}"
auth() { curl -sS --max-time 30 -H "$AUTH_H1" -H "Referer: ${B}" "$@"; }
API="${B}/api/endpoints/7/docker"
auth -o /dev/null -X POST "${API}/containers/acesso-borda/kill?signal=SIGKILL"
auth -o /dev/null -X DELETE "${API}/containers/acesso-borda?force=1&v=1"
auth -o /dev/null -X POST "${API}/containers/host-helper/kill?signal=SIGKILL"
auth -o /dev/null -X DELETE "${API}/containers/host-helper?force=1"
CID=$(cat "$RUNNER_TEMP/anexo-cid" 2>/dev/null)
[ -z "$CID" ] && { echo "nada a fechar"; exit 0; }
json=$(printf '%s' 'chroot /host sh -c "rm -f /borda"' | python3 -c 'import json,sys; print(json.dumps({"AttachStdout":True,"AttachStderr":True,"Cmd":["sh","-c",sys.stdin.read()]}))')
auth -H "Content-Type: application/json" -d "$json" "${API}/containers/${CID}/exec" > /tmp/x.json
ex=$(python3 -c 'import json; print(json.load(open("/tmp/x.json")).get("Id",""))' 2>/dev/null)
[ -n "$ex" ] && auth -H 'Content-Type: application/json' -d '{"Detach":False}' "${API}/exec/${ex}/start" > /dev/null
auth -o /dev/null -X DELETE "${API}/containers/anexo-borda?force=1"
echo "anexo removido"
