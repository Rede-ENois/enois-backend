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
  curl -sS --max-time 120 -H "$AUTH_H1" -H "Referer: ${B}" -H "Content-Type: application/json" \
    -d '{"Detach":false,"Tty":false}' "${API}/exec/${ex}/start" | tr -d '\000' | tr -c '[:print:]\n' ' '
  echo
}
echo "== host do docker-prod3: placa, rotas, netfilter, escutas"
xrun 'chroot /host sh -c "ip -4 -o addr | awk \"{print \\\$2, \\\$4}\"; ip route | head -10; echo -- nft; nft list ruleset 2>/dev/null | grep -nE \"8106|13\\.140|dport (80|443)|DROP|REJECT|DNAT|MASQUERADE\" | head -30; echo -- iptables; iptables-save 2>/dev/null | grep -nE \"8106|13\\.140|DROP|REJECT|DNAT|MASQ\" | head -20; echo -- ss; ss -ltn | grep -E \":80 |:443 |:8106 \"; echo -- conntrack; conntrack -L 2>/dev/null | grep 13.140.233.23 | head -5; ls /proc/net/nf_conntrack 2>/dev/null"'
