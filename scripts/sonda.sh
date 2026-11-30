#!/bin/sh
AUTH_H1="X-API-Key: ${PORTAINER_API_KEY}"
B="${PORTAINER_BASE_URL}"
auth() { curl -sS --max-time 20 -H "$AUTH_H1" -H "Referer: ${B}" "$@"; }
API="${B}/api/endpoints/7/docker"

exec_no() {
  cid="$1"; cmd="$2"
  json=$(printf '%s' "$cmd" | python3 -c 'import json,sys; print(json.dumps({"AttachStdout":True,"AttachStderr":True,"Cmd":["sh","-c",sys.stdin.read()]}))')
  auth -H "Content-Type: application/json" -d "$json" "${API}/containers/${cid}/exec" > /tmp/x.json
  ex=$(python3 -c 'import json; print(json.load(open("/tmp/x.json")).get("Id",""))' 2>/dev/null)
  [ -z "$ex" ] && { echo "(sem exec)"; return; }
  curl -sS --max-time 90 -H "$AUTH_H1" -H "Referer: ${B}" -H "Content-Type: application/json" \
    -d '{"Detach":false,"Tty":false}' "${API}/exec/${ex}/start" \
    | tr -d '\000' | tr -c '[:print:]\n' ' ' | head -c "${3:-4000}"
  echo
}

echo "== porta 8106 no host do prod3, containers que publiquem 8106, redes"
for c in $(auth "${API}/containers/json?all=1" | python3 -c 'import json,sys; [print(x["Id"]) for x in json.load(sys.stdin)]'); do
  auth "${API}/containers/${c}/json" > /tmp/c.json
  python3 - <<'PY'
import json
c = json.load(open("/tmp/c.json"))
pm = c.get("HostConfig", {}).get("PortBindings")
nets = list((c.get("NetworkSettings") or {}).get("Networks", {}).keys())
print(c["Name"], c["Config"]["Image"], "portas=", pm, "redes=", nets, "ip172.20=", (c.get("NetworkSettings") or {}).get("Networks", {}).get("172.20.0.0/16", {}).get("IPAddress"))
PY
done
exit 0