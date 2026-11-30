#!/bin/sh
echo "== eu: $(hostname) $(id -un)"
ip -4 -o addr 2>/dev/null | awk '{print "  ", $2, $4}'
echo "== placa com o IP publico (31.220.102.169)"
placa=$(ip -4 -o addr 2>/dev/null | awk '/31\.220\./ {print $2}')
echo "placa=${placa:-nenhuma}"
echo "== filtro netfilter do host (INPUT/PREROUTING/NAT)"
( nft list ruleset 2>/dev/null || iptables-save 2>/dev/null || cat /proc/net/ip_tables_names ) | grep -nE "8106|DROP|REJECT|31\.220|dport 443|dport 80| DNAT" | head -40
echo "== listen"
(ss -ltnp 2>/dev/null || netstat -ltnp 2>/dev/null) | grep -E ":80 |:443 |:8106 |:8080 " | head -10
echo "== dentro: para si mesmo por 127.0.0.1 e por 31.220.102.169"
for u in https://127.0.0.1/ https://127.0.0.1:443/ http://31.220.102.169:8106/ http://127.0.0.1:8106/; do
  wget -q -T 5 -O /dev/null --no-check-certificate "$u" && echo "$u ok" || echo "$u falhou"
done
echo "== de fora pelos vizinhos (COMO o cliente): prod4 nginx"
curl -sS -m 25 -o /dev/null -w "  prod4: enois.ia.br %{http_code} em %{time_total}s\n" https://enois.ia.br/ 2>&1 || echo "  prod4: sem resposta"
echo "== o site pelo DNS dele (quem responde 31.220.102.169)"
getent hosts enois.ia.br
