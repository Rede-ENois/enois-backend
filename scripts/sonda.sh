#!/bin/sh
AUTH_H1="X-API-Key: ${PORTAINER_API_KEY}"
B="${PORTAINER_BASE_URL}"
auth() { curl -sS --max-time 20 -H "$AUTH_H1" -H "Referer: ${B}" "$@"; }
API="${B}/api/endpoints/7/docker"
curl -sS --max-time 15 -k -o /dev/null -w "win: :443 direto %{http_code} %{time_total}s\n" "https://13.140.233.23/" -H "Host: enois.ia.br" || echo "win: .23:443 falhou"
auth "${API}/containers/enois-traefik/json" > /tmp/t.json
python3 -c 'import json; d=json.load(open("/tmp/t.json")); print("traefik", d["State"]["Status"], d["State"]["StartedAt"], "restarts=", d.get("RestartCount"), "pid=", d["State"]["Pid"])'
CID=$(python3 -c 'import json; print(json.load(open("/tmp/t.json"))["Id"])')
CMD='curl -sS -m 6 -k -o /dev/null -w "de dentro: %{http_code} %{time_total}\n" https://enois.ia.br/ || echo "de dentro: sem resposta"; for h in 172.17.0.1 172.18.0.1 172.19.0.1 172.20.0.1; do timeout 3 sh -c "echo > /dev/tcp/$h/8106" 2>/dev/null && echo "$h:8106 aberto" || echo "$h:8106 nada"; done'
json=$(printf '%s' "$CMD" | python3 -c 'import json,sys; print(json.dumps({"AttachStdout":True,"AttachStderr":True,"Cmd":["sh","-c",sys.stdin.read()]}))')
auth -H "Content-Type: application/json" -d "$json" "${API}/containers/${CID}/exec" > /tmp/x.json
ex=$(python3 -c 'import json; print(json.load(open("/tmp/x.json")).get("Id",""))')
curl -sS --max-time 60 -H "$AUTH_H1" -H "Referer: ${B}" -H "Content-Type: application/json" \
  -d '{"Detach":false,"Tty":false}' "${API}/exec/${ex}/start" \
  | tr -d '\000' | tr -c '[:print:]\n' ' ' | head -c 1500
echo