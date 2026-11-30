#!/bin/sh
# Anlise da BORDA de enois.ia.br: o enois-traefik roda no endpoint 7 (docker-prod3) e manda
# enois.ia.br para http://13.140.233.23:8106, que response 200 de fora mas timeout de dentro.
AUTH_H1="X-API-Key: ${PORTAINER_API_KEY}"
B="${PORTAINER_BASE_URL}"
auth() { curl -sS --max-time 30 -H "$AUTH_H1" -H "Referer: ${B}" "$@"; }
API="${B}/api/endpoints/7/docker"
auth -X DELETE "${API}/containers/anexo-borda?force=1&v=1" > /dev/null
auth -X POST "${API}/images/create?fromImage=alpine&tag=3" > /dev/null
json=$(python3 -c 'import json; print(json.dumps({"Image":"alpine:3","Entrypoint":["/bin/sh","-c"],"Cmd":["sleep 3600"],"WorkingDir":"/host","HostConfig":{"Binds":["/:/host"],"Privileged":True,"NetworkMode":"enois-traefik_default","RestartPolicy":{"Name":"no"}}}))')
auth -H 'Content-Type: application/json' -X POST "${API}/containers/create?name=anexo-borda" -d "$json" > /dev/null
auth -o /dev/null -X POST "${API}/containers/anexo-borda/start"
CID=$(auth "${API}/containers/anexo-borda/json" | python3 -c 'import json,sys; print(json.load(sys.stdin)["Id"])')
printf '%s' "$CID" > "$RUNNER_TEMP/anexo-cid"
echo "anexo=$CID"
