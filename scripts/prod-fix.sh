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
echo "== 1) politica de encaminhamento do kernel (rp_filter, rp, ip_forward)"
xrun 'chroot /host sh -c "for f in ip_forward all/rp_filter all/forwarding eth0/rp_filter; do echo \$f=\$(cat /proc/sys/net/ipv4/conf/\$f 2>/dev/null || cat /proc/sys/net/ipv4/\$f 2>/dev/null); done"'
echo "== 2) rotas para 13.140.233.23 e para fora"
xrun 'chroot /host sh -c "ip route get 13.140.233.23; ip route get 1.1.1.1"'
echo "== 3) TCP do host para .23 nas portas 8106 443 80 22 (sem ferramenta)"
xrun 'for p in 8106 443 80 22; do (wget -q -T 4 -S -O /dev/null http://13.140.233.23:$p/ 2>&1 | head -1); echo "  p=$p"; done'
echo "== 4) a borda por UDP/443 (HTTP3)"
xrun 'wget -q -T 8 --no-check-certificate -O /dev/null http://13.140.233.23:8106/ && echo ok || echo falhou'
