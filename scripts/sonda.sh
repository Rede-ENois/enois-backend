#!/bin/sh
curl -sS --max-time 15 -o /dev/null -w "site %{http_code} em %{time_total}s\n" https://enois.ia.br/ || true
for t in 13.140.233.23:22 13.140.233.23:8106 31.220.102.169:22 31.220.102.169:8106 31.220.102.169:443; do
  timeout 6 bash -c "echo > /dev/tcp/${t%%:*}/${t##*:}" 2>/dev/null && echo "$t aberto" || echo "$t fechado/filtrado"
done
curl -sS --max-time 10 -k https://31.220.102.169:8106/ -o /tmp/a -w "edge 8106 tls? %{http_code}\n" || true
