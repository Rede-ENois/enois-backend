#!/bin/sh
# Abre o container "acesso-borda" dentro da rede do traefik (172.20.0.0/16 no docker-prod3),
# para o comando ver o ORIGEM (13.140.233.23) como se fosse do prprio docker do host, e um
# symlink com nome curto (/borda) no lugar do /longoooo para os caminhos do Portainer.
AUTH_H1="X-API-Key: ${PORTAINER_API_KEY}"
B="${PORTAINER_BASE_URL}"
auth() { curl -sS --max-time 30 -H "$AUTH_H1" -H "Referer: ${B}" "$@"; }
API="${B}/api/endpoints/7/docker"

auth -X POST "${API}/containers/acesso-borda/kill?signal=SIGKILL" > /dev/null 2>&1
auth -X DELETE "${API}/containers/acesso-borda?force=1&v=1" > /dev/null
auth -X POST "${API}/images/create?fromImage=alpine&tag=3" > /dev/null
json=$(python3 -c 'import json; print(json.dumps({"Image":"alpine:3","Entrypoint":["/bin/sh","-c"],"Cmd":["sleep 3600"],"WorkingDir":"/host","HostConfig":{"Binds":["/:/host"],"Privileged":True,"NetworkMode":"enois-traefik_default","RestartPolicy":{"Name":"no"}}}))')
echo "criar: $(auth -H 'Content-Type: application/json' -X POST "${API}/containers/create?name=acesso-borda" -d "$json")"
echo "start: $(auth -o /dev/null -w '%{http_code}' -X POST "${API}/containers/acesso-borda/start")"
CID=$(auth "${API}/containers/acesso-borda/json" | python3 -c 'import json,sys; print(json.load(sys.stdin)["Id"])')
PID=$(auth "${API}/containers/acesso-borda/json" | python3 -c 'import json,sys; print(json.load(sys.stdin)["State"]["Pid"])')
echo "container=$CID host_pid=$PID"
xjson=$(python3 -c 'import json,sys; print(json.dumps({"Image":"alpine:3","WorkingDir":"/host","HostConfig":{"Binds":["/:/host"],"Privileged":True,"NetworkMode":"host"}}))')
echo "helper host: $(auth -H 'Content-Type: application/json' -X POST "${API}/containers/create?name=host-helper" -d "$xjson")"
auth -o /dev/null -X POST "${API}/containers/host-helper/start"
sleep 2
HID=$(auth "${API}/containers/host-helper/json" | python3 -c 'import json,sys; print(json.load(sys.stdin)["Id"])')
xcmd=$(python3 -c "import json; print(json.dumps({'AttachStdout':True,'AttachStderr':True,'Cmd':['rm','-f','/host/borda']}))")
EX=$(auth -H 'Content-Type: application/json' -d "$xcmd" "${API}/containers/${HID}/exec" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("Id",""))')
auth -H 'Content-Type: application/json' -d '{"Detach":False}' "${API}/exec/${EX}/start" > /dev/null
auth -X DELETE "${API}/containers/host-helper?force=1" > /dev/null
xcmd=$(python3 -c "import json; print(json.dumps({'AttachStdout':True,'AttachStderr':True,'Cmd':['sh','-c','ln -s /borda /host/borda && rm -f /borda']}))")
EX=$(auth -H 'Content-Type: application/json' -d "$xcmd" "${API}/containers/${CID}/exec" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("Id",""))')
auth -H 'Content-Type: application/json' -d '{"Detach":False}' "${API}/exec/${EX}/start" | tr -d '\000'
printf '%s' "$CID" > "$RUNNER_TEMP/anexo-cid"
echo "anexo pronto"