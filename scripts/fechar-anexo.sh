#!/bin/sh
AUTH_H1="X-API-Key: ${PORTAINER_API_KEY}"
B="${PORTAINER_BASE_URL}"
auth() { curl -sS --max-time 30 -H "$AUTH_H1" -H "Referer: ${B}" "$@"; }
API="${B}/api/endpoints/7/docker"
CID=$(cat "$RUNNER_TEMP/anexo-cid" 2>/dev/null)
[ -z "$CID" ] && { echo "nada a fechar"; exit 0; }
auth -o /dev/null -X POST "${API}/containers/acesso-borda/kill?signal=SIGKILL"
auth -o /dev/null -X DELETE "${API}/containers/acesso-borda?force=1&v=1"
json=$(printf '%s' 'rm -f /host/borda' | python3 -c 'import json,sys; print(json.dumps({"Image":"alpine:3","WorkingDir":"/host","HostConfig":{"Binds":["/:/host"],"Privileged":True,"NetworkMode":"host"}}))')
auth -o /dev/null -H 'Content-Type: application/json' -X POST "${API}/containers/create?name=host-helper" -d "$json"
auth -o /dev/null -X POST "${API}/containers/host-helper/start"
sleep 2
HID=$(auth "${API}/containers/host-helper/json" | python3 -c 'import json,sys; print(json.load(sys.stdin)["Id"])')
xcmd=$(python3 -c "import json; print(json.dumps({'AttachStdout':True,'AttachStderr':True,'Cmd':['rm','-f','/host/borda']}))")
EX=$(auth -H 'Content-Type: application/json' -d "$xcmd" "${API}/containers/${HID}/exec" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("Id",""))')
auth -H 'Content-Type: application/json' -d '{"Detach":False}' "${API}/exec/${EX}/start" > /dev/null
auth -o /dev/null -X DELETE "${API}/containers/host-helper?force=1"
echo "anexo removido"
