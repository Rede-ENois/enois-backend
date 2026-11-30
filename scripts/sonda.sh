#!/bin/sh
curl -sS --max-time 20 -o /dev/null -w "win: enois.ia.br %{http_code} %{time_total}s\n" https://enois.ia.br/ || echo "win: enois.ia.br sem resposta"
curl -sS --max-time 15 -k -o /tmp/w -w "win: :443 %{http_code} %{time_total}s\n" https://13.140.233.23/ -H "Host: enois.ia.br" 2>/dev/null || echo "win: .23:443 falhou"
head -c 100 /tmp/w 2>/dev/null; echo
