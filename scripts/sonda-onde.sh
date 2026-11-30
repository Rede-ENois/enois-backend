#!/bin/sh
for u in http://13.140.233.23:8106/ http://13.140.233.23:8106/promovidos http://31.220.102.169:8106/; do
  curl -sS -m 12 -o /tmp/r -w "  $u -> %{http_code} em %{time_total}s, %{size_download} bytes\n" "$u" 2>&1 | tail -1
done
head -c 120 /tmp/r; echo
for p in 443 80 22 8106; do timeout 5 bash -c "echo > /dev/tcp/31.220.102.169/$p" 2>/dev/null && echo "  31.220.102.169:$p aberto" || echo "  31.220.102.169:$p fechado"; done
getent ahostsv4 enois.ia.br | head -2
