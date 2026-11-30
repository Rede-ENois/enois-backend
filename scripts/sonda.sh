#!/bin/sh
AUTH_H1="X-API-Key: ${PORTAINER_API_KEY}"
B="${PORTAINER_BASE_URL}"
auth() { curl -sS --max-time 20 -H "$AUTH_H1" -H "Referer: ${B}" "$@"; }

exec_no() {
  api="$1"; cid="$2"; json="$3"; limite="$4"
  auth -H "Content-Type: application/json" -d "$json" "${api}/containers/${cid}/exec" > /tmp/x.json
  ex=$(python3 -c 'import json; print(json.load(open("/tmp/x.json")).get("Id",""))' 2>/dev/null)
  if [ -z "$ex" ]; then echo "(sem exec)"; return; fi
  curl -sS --max-time 60 -H "$AUTH_H1" -H "Referer: ${B}" -H "Content-Type: application/json" \
    -d '{"Detach":false,"Tty":false}' "${api}/exec/${ex}/start" \
    | tr -d '\000' | tr -c '[:print:]\n' ' ' | head -c "${limite:-3000}"
  echo
}

echo "== containers do endpoint 7"
auth "${B}/api/endpoints/7/docker/containers/json?all=1" > /tmp/e7.json
python3 -c 'import json
for c in json.load(open("/tmp/e7.json")):
    print(" ", c["Names"], c["Image"], c["State"], c.get("Ports"))' 2>/dev/null

API="${B}/api/endpoints/7/docker"
CID=$(auth "${API}/containers/enois-traefik/json" | python3 -c 'import json,sys; print(json.load(sys.stdin)["Id"])' 2>/dev/null)
echo "== traefik id=${CID}"
echo "== traefik log (80 linhas)"
exec_no "$API" "$CID" '{"AttachStdout":true,"AttachStderr":true,"Cmd":["sh","-c","tail -80 /var/log/traefik.log /logs/traefik.log /data/traefik.log 2>/dev/null; true"]}' 6000
echo "== traefik dynamic.yml"
exec_no "$API" "$CID" '{"AttachStdout":true,"AttachStderr":true,"Cmd":["sh","-c","cat /etc/traefik/dynamic/dynamic.yml 2>/dev/null; true"]}' 4000
echo "== traefik: alcance a .23:8106, node1 edge, wi-fi"
exec_no "$API" "$CID" '{"AttachStdout":true,"AttachStderr":true,"Cmd":["sh","-c","for u in http://13.140.233.23:8106/ http://31.220.102.169:8106/; do wget -q -T 6 -O /dev/null $u && echo \"$u ok\" || echo \"$u falhou\"; done; getent hosts 13.140.233.23; true"]}' 2000

echo "== node2: curl/wget?"
API2="${B}/api/endpoints/11/docker"
auth "${API2}/containers/json?all=1" > /tmp/e11.json
grep -o '"Names":\[[^]]*\]' /tmp/e11.json | head -30
for c in enois-prometheus enois-grafana; do
  ID2=$(auth "${API2}/containers/${c}/json" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("Id",""))' 2>/dev/null)
  [ -z "$ID2" ] && continue
  echo "-- $c"
  exec_no "$API2" "$ID2" '{"AttachStdout":true,"AttachStderr":true,"Cmd":["sh","-c","command -v curl wget; wget -q -T 6 -O /dev/null http://13.140.233.23:8106/ && echo .23-ok || echo .23-falhou; wget -q -T 6 -O /dev/null http://enois-prod-frontend:3000/ && echo node1-docker-ok || echo node1-docker-falhou; true"]}' 1000
done
echo fim