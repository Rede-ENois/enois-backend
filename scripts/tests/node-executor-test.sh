#!/usr/bin/env bash
# Testes do loop de execução do Node Runtime (node-runtime.sh).
# Mesmo padrão de node-runtime-test.sh: PATH isolado com symlinks + stubs, sem rede real.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
NODE_DIR="$ROOT/deploy/node-runtime"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

for tool in bash head sed grep dirname pwd mkdir stat chmod awk printf cat rm mktemp wc sha256sum tr \
            openssl sort paste base64 date mv df cut; do
  location="$(command -v "$tool")"
  ln -s "$location" "$TMP/$tool" 2>/dev/null || true
done

# ------------------------------------------------- chave e assinatura de config
# A config que o nó aceita tem de vir assinada por Ed25519, e o runtime confere contra o
# pino. Aqui a linha canônica é montada À MÃO (não chamando o parser do runtime): se os
# dois usassem o mesmo código, os dois errariam juntos e o teste não provaria nada.
KEYDIR="$TMP/keys"; mkdir -p "$KEYDIR"
openssl genpkey -algorithm Ed25519 -out "$KEYDIR/cp.pem" 2>/dev/null
openssl pkey -in "$KEYDIR/cp.pem" -pubout -outform DER -out "$KEYDIR/cp-pub.der" 2>/dev/null
CP_PUB="$(base64 -w0 "$KEYDIR/cp-pub.der")"

sign_config() {
  # sign_config <canonical>: assinatura base64 do Control Plane sobre a linha canônica.
  local msg="$KEYDIR/msg"
  printf '%s' "$1" > "$msg"
  openssl pkeyutl -sign -inkey "$KEYDIR/cp.pem" -rawin -in "$msg" -out "$KEYDIR/sig.bin" 2>/dev/null
  base64 -w0 "$KEYDIR/sig.bin"
}

sign_limits_config() {
  # sign_limits_config <configVersion> <profiles-json> <cpu> <mem> <disk> <bw> <tasks-json> [term] [ttl] [routes-json] [diskFree]:
  # assina os campos que o signer cobre, na ordem de SignedFields.canonical() — as rotas
  # entraram no formato 4 logo depois das tarefas, o ttlSeconds no formato 3 logo antes do
  # termo, e o disco livre medido no formato 5 DEPOIS do termo; o TAMANHO do volume no formato 6
  # DEPOIS do livre. Campo novo nunca desloca o último. O disco `ausente` (omitido) é DIFERENTE
  # de `0`: um é "não mediu", o outro "sem espaço".
  local cv="$1" profiles="$2" cpu="$3" mem="$4" disk="$5" bw="$6" tasks="$7" term="${8:-0}" ttl="${9:-300}" routes="${10:-[]}" free="${11:-ausente}" total="${12:-ausente}"
  sign_config "6|$cv|nd_exec1|$profiles|$cpu|$mem|$disk|$bw|$tasks|$routes|2026-11-12T12:00:00Z|$ttl|$term|$free|$total"
}

sign_kind_config() {
  # sign_kind_config <configVersion> <profiles-json> <tasks-json> <storageBandwidth-json> [term]:
  # formato 7 (brief §6) — a lista de banda por tipo entra no FIM, depois do tamanho do volume.
  # Os limites são os da config de réplica (1 CPU / 1024 MB / 20 GB / 8 Mbps), os mesmos que os
  # mocks abaixo servem: linha assinada e JSON têm de dizer o mesmo, ou a assinatura não confere.
  local cv="$1" profiles="$2" tasks="$3" kinds="$4" term="${5:-2}"
  local line="7|$cv|nd_exec1|$profiles|1|1024|20480|8|$tasks|[]|2026-11-12T12:00:00Z|300|$term|ausente|ausente|$kinds"
  sign_config "$line"
}

PASS=0
assert_eq() {
  local name="$1" expected="$2" actual="$3"
  if [[ "$expected" == "$actual" ]]; then
    PASS=$((PASS + 1)); printf '[PASS] %s\n' "$name"
  else
    printf '[FAIL] %s\n  esperado: <%s>\n  obtido: <%s>\n' "$name" "$expected" "$actual" >&2
    exit 1
  fi
}

assert_contains() {
  local name="$1" haystack="$2" needle="$3"
  if /bin/grep -Fq -- "$needle" <<<"$haystack"; then
    PASS=$((PASS + 1)); printf '[PASS] %s\n' "$name"
  else
    printf '[FAIL] %s — <%s> não encontrado:\n%s\n' "$name" "$needle" "$haystack" >&2
    exit 1
  fi
}

assert_not_contains() {
  local name="$1" haystack="$2" needle="$3"
  if /bin/grep -Fq -- "$needle" <<<"$haystack"; then
    printf '[FAIL] %s — <%s> não deveria estar:\n%s\n' "$name" "$needle" "$haystack" >&2
    exit 1
  fi
  PASS=$((PASS + 1)); printf '[PASS] %s\n' "$name"
}

NH="$TMP/node-home"
mkdir -p "$NH"; chmod 700 "$NH"
printf '%s\n' '{"nodeId":"nd_exec1","status":"ACTIVE"}' > "$NH/node.json"
printf 'enk_echoteste0123\n' > "$NH/api-key"; chmod 600 "$NH/api-key"
# Pino do install: é ESTA chave (X.509 base64) que assina as configs abaixo. O runtime
# verifica a assinatura contra ela, então as configs do harness têm de ser assinadas de
# verdade — antes eram `c2ln` (base64 de "sig") e passavam porque a verificação não existia.
printf '%s' "$CP_PUB" > "$NH/pinning-key"; chmod 600 "$NH/pinning-key"

CONFIG_SIGNED='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":3,"profiles":["NODE_WORKER"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":51200,"bandwidthMbps":100},"allowedTasks":["ASYNC_JOB"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 3 '["NODE_WORKER"]' 4 8192 51200 100 '["ASYNC_JOB"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
HEARTBEAT_OK='{"nodeId":"nd_exec1","status":"ACTIVE","profiles":["NODE_WORKER"],"serverTime":"now","mode":"NORMAL","acceptTasks":true}'
HEARTBEAT_DRAIN='{"nodeId":"nd_exec1","status":"ACTIVE","profiles":["NODE_WORKER"],"serverTime":"now","mode":"DEGRADED","acceptTasks":false}'
HEARTBEAT_PENDING='{"nodeId":"nd_exec1","status":"PENDING_APPROVAL","profiles":["NODE_WORKER"],"serverTime":"now","mode":"NORMAL","acceptTasks":false}'
TASK_ASSIGNED='{"tasks":[{"taskId":"tk_1","type":"ASYNC_JOB","attempt":2,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"idem-42","payload":"{\"job\":\"x\"}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}'
TASK_FORBIDDEN='{"tasks":[{"taskId":"tk_2","type":"MEDIA_TRANSCODE","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"idem-7","payload":"{}","dataClass":"PUBLIC_MEDIA"}],"mode":"NORMAL","serverTime":"now"}'

# curl dirigido por cenário: registra toda chamada e responde conforme $CENARIO.
: > "$TMP/curl-calls"
make_curl() {
  cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_SIGNED' ;;
  */network/tasks/next) printf '%s' '${TASK_NEXT_BODY:-$TASK_ASSIGNED}' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
  chmod +x "$TMP/curl"
}

# Um ciclo só: o loop infinito roda sob timeout curto do sleep stub.
make_command() {
  local name="$1" contents="$2"
  # `>` segue link simbólico: se o tool já foi ligado em $TMP, escrever no destino escreveria no
  # binário REAL do sistema. Remover o link primeiro garante que o stub é um arquivo novo aqui.
  rm -f "$TMP/$name"
  printf '%s\n' '#!/bin/bash' "$contents" > "$TMP/$name"
  chmod +x "$TMP/$name"
}
make_command sleep 'exit 0'  # sem espera: o teste controla quantos ciclos rodam

run_one_cycle() {
  local scenario_next="${1:-}" home="${2:-$NH}"
  : > "$TMP/curl-calls"
  TASK_NEXT_BODY="$scenario_next" make_curl
  # Um ciclo só: carrega o script até antes do loop infinito e chama cycle().
  CONTROL_PLANE_URL=https://cp.test NODE_HOME="$home" PATH="$TMP" NODE_POLL_SECONDS=1 \
    /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo cycle)" 2>&1 || true
}

results_posted() {
  /bin/grep -c 'network/tasks/.*/result' "$TMP/curl-calls" || true
}

# ------------------------------------------------- cenário 1: ciclo completo
out=$(run_one_cycle "$TASK_ASSIGNED")
assert_contains 'heartbeat feito com a identidade do nó' "$(cat "$TMP/curl-calls")" 'X-Node-Id: nd_exec1'
assert_contains 'config assinada consultada' "$(cat "$TMP/curl-calls")" '/network/nodes/me/config'
assert_contains 'poll da fila designada' "$(cat "$TMP/curl-calls")" '/network/tasks/next'
assert_contains 'tarefa autorizada vira DONE' "$out" 'DONE tk_1'
assert_eq 'resultado postado uma vez' '1' "$(results_posted)"
assert_contains 'resultado carrega a tentativa vigente' "$(cat "$TMP/curl-calls")" '"attempt":2'
# O #740 mudou o contrato do resultado: `output` vai como STRING JSON, não como objeto (o Control
# Plane recusava objeto). A asserção continuou procurando o objeto cru e ficou vermelha na qa — o
# harness acusava o código, quando era ela que descrevia o contrato antigo. A agulha agora é o
# formato que o runtime de fato posta: com o escape, prova que o eco é string e que leva a chave.
assert_contains 'output ecoa o idempotencyKey (prova de ciclo)' "$(cat "$TMP/curl-calls")" \
  '"output":"{\"echo\":\"idem-42\"}"'

# Memória em DUAS medidas (V381): `memoryMb` é USO, `memoryAvailableMb` o disponível. O runtime
# mandava só `MemAvailable` como `memoryMb` — e o Control Plane comparava com o teto cedido, então
# 7,9 GB livres de 8 GB declarados viravam "teto atingido". A prova no payload real do ciclo: os
# dois campos presentes e DISTINTOS, dos quais o uso é menor que o disponível numa máquina ociosa
# (o CI é). Swap e pressão só vão quando o kernel os expõe — aqui se exige o swap do `meminfo`.
HB_CALL=$(/bin/grep 'network/nodes/heartbeat' "$TMP/curl-calls" | head -n 1)
assert_contains 'heartbeat manda o uso de memória (memoryMb)' "$HB_CALL" '"memoryMb":'
assert_contains 'heartbeat manda o disponível separado (memoryAvailableMb)' "$HB_CALL" '"memoryAvailableMb":'
assert_contains 'heartbeat manda o swap em uso (swapUsedMb)' "$HB_CALL" '"swapUsedMb":'
# Uso e disponível são medidas opostas: o par com os dois iguais seria as duas colunas preenchidas
# com o mesmo número — o defeito de antes, agora em dois campos. O awk compara os pares do JSON.
PAR_IGUAL=$(printf '%s' "$HB_CALL" | /bin/grep -o '"memoryMb":[0-9]*,"memoryAvailableMb":[0-9]*' \
  | awk -F'[:,]' '$2 == $4 { print }')
assert_eq 'uso e disponível não são o mesmo número' '' "$PAR_IGUAL"

# O painel do nó exibe as linhas do runtime, e elas só chegam ao Control Plane pelo heartbeat (o nó
# não abre porta — brief §17). O primeiro ciclo não tem nada a mandar: a linha de aceite nasce da
# RESPOSTA do heartbeat. O segundo é o que prova o caminho — o buffer do ciclo anterior entra no
# corpo, escapado, e é esvaziado depois.
# Neste ponto "$TMP/curl-calls" ainda é o PRIMEIRO ciclo do nó novo — e o heartbeat dele não pode
# carregar linha nenhuma: a primeira mensagem só nasce da resposta desse heartbeat.
assert_not_contains 'primeiro heartbeat do no novo nao carrega linha antes de nascer' \
  "$(/bin/grep 'network/nodes/heartbeat' "$TMP/curl-calls" | head -n 1)" '"logs":'
out=$(run_one_cycle "$TASK_ASSIGNED")
hb_line=$(/bin/grep 'network/nodes/heartbeat' "$TMP/curl-calls" | head -n 1)
assert_contains 'heartbeat carrega as linhas do painel (logs)' "$hb_line" '"logs":['
assert_contains 'linha do painel tem nivel' "$hb_line" '"level":"INFO"'
assert_contains 'a decisao de aceite vira linha do painel' "$hb_line" 'aceito pela rede'
assert_contains 'linha do painel leva o instante' "$hb_line" '"at":"'
# O tráfego de rede (brief §8.2) vai no mesmo heartbeat: é a única saída do nó. O runtime mede
# /proc/net/dev do PRÓPRIO host (não dá para forjar num harness), então o que se prende aqui é a
# forma do contrato que o Control Plane já aceita (V345): os dois campos como inteiros em MiB.
assert_contains 'heartbeat leva o trafego de entrada em MiB' "$hb_line" '"bytesInMb":'
assert_contains 'heartbeat leva o trafego de saida em MiB' "$hb_line" '"bytesOutMb":'
assert_not_contains 'trafego medido nao e nulo nem negativo' \
  "$(/bin/grep -oE '"bytes(In|Out)Mb":-?[0-9]+' <<<"$hb_line")" '-'

# ------------------------------------------------- cenário 2: tarefa fora da config
out=$(run_one_cycle "$TASK_FORBIDDEN")
assert_contains 'tarefa fora da config assinada é recusada' "$out" 'recusada (fora da config assinada): MEDIA_TRANSCODE'
assert_contains 'recusa postada como FAILED TASK_NOT_ALLOWED' "$(cat "$TMP/curl-calls")" 'TASK_NOT_ALLOWED'
assert_eq 'resultado (da recusa) postado uma vez' '1' "$(results_posted)"

# ------------------------------------------------- cenário 3: drenar é não pedir
# Stub dedicado (sem run_one_cycle, que recriaria o stub padrão).
run_custom() {
  local home="${1:-$NH}"
  : > "$TMP/curl-calls"
  CONTROL_PLANE_URL=https://cp.test NODE_HOME="$home" PATH="$TMP" NODE_POLL_SECONDS=1 \
    /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo cycle)" 2>&1 || true
}

: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_DRAIN' ;;
  *) printf 'CHAMADA-INESPERADA %s' "\$url" >> "$TMP/curl-calls" ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom)
assert_contains 'modo DEGRADED drena: acceptTasks=false' "$out" 'acceptTasks=false'
assert_not_contains 'nó drenado não pede tarefa' "$(cat "$TMP/curl-calls")" '/network/tasks/next'
# O status do heartbeat tem de virar resposta legível: ACTIVE + sem despacho é "aprovado, mas
# a rede não despacha", que é diferente de "faltou aprovação". Antes da correção o log só dizia
# `modo=DEGRADED acceptTasks=false` e as duas causas ficavam indistinguíveis.
assert_contains 'nó ACTIVE sem despacho diz que está aprovado, não que falta aprovação' \
  "$out" 'aprovado, mas a rede não despacha agora — modo=DEGRADED'

# ------------------------------------------------- cenário 3b: nó pendente de aprovação
# O caso que motivou a correção: o nó existe, autentica e recebe 200, mas o admin ainda não
# aprovou. Sem o status no log, isso era um "acceptTasks=false" mudo a cada 15s.
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_PENDING' ;;
  *) printf 'CHAMADA-INESPERADA %s' "\$url" >> "$TMP/curl-calls" ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom)
assert_contains 'nó PENDING_APPROVAL diz que aguarda aprovação' "$out" 'aguardando aprovação — o nó existe e autentica, mas o admin ainda não aprovou'
assert_not_contains 'nó pendente não pede tarefa' "$(cat "$TMP/curl-calls")" '/network/tasks/next'

# ------------------------------------------------- cenário 3c: o aviso não repete a cada ciclo
# O loop roda a cada NODE_POLL_SECONDS. Repetir a mesma transição a cada volta enterra o que
# mudou. Duas chamadas de cycle com o MESMO estado têm de render uma linha; estado diferente
# tem de render outra. Sem o guarda, este laco contaria 2 (ou mais).
repeat_cycles() {
  local n="$1"
  : > "$TMP/curl-calls"
  cat > "$TMP/curl" <<MOCK
#!/bin/bash
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_PENDING' ;;
  *) exit 22 ;;
esac
MOCK
  chmod +x "$TMP/curl"
  CONTROL_PLANE_URL=https://cp.test NODE_HOME="$NH" PATH="$TMP" NODE_POLL_SECONDS=1 \
    /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo "cycle; cycle; cycle")" 2>&1 || true
}
out=$(repeat_cycles 3)
pending_lines=$(grep -c 'aguardando aprovação — o nó existe e autentica' <<<"$out" || true)
assert_eq 'transição repetida em 3 ciclos é anunciada UMA vez' '1' "$pending_lines"

# Estado diferente emite de novo: a linha de DEGRADED não pode ficar calada só porque já
# houve aviso (senão o operador perde a mudança de PENDING para aprovado-drenando).
cat > "$TMP/curl" <<MOCK
#!/bin/bash
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) /bin/cat "$TMP/hb-current" ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
printf '%s' "$HEARTBEAT_PENDING" > "$TMP/hb-current"
printf '%s' "$HEARTBEAT_DRAIN" > "$TMP/hb-next"
out=$(CONTROL_PLANE_URL=https://cp.test NODE_HOME="$NH" PATH="$TMP" NODE_POLL_SECONDS=1 \
  /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo "cycle; /usr/bin/cp '$TMP/hb-next' '$TMP/hb-current'; cycle")" 2>&1 || true)
assert_contains 'mudança de estado volta a anunciar' "$out" 'aguardando aprovação — o nó existe e autentica'
assert_contains 'e diz o estado novo' "$out" 'aprovado, mas a rede não despacha agora — modo=DEGRADED'

# ------------------------------------------------- cenário 4: config sem assinatura
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '{"nodeId":"nd_exec1","operable":true,"signed":false,"signature":null,"publicKey":null,"allowedTasks":["ASYNC_JOB"],"allowedRoutes":[]}' ;;
  *) printf 'CHAMADA-INESPERADA %s' "\$url" >> "$TMP/curl-calls" ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom)
assert_contains 'config não assinada é recusada por padrão' "$out" 'config sem assinatura'
assert_not_contains 'sem config válida não há poll' "$(cat "$TMP/curl-calls")" '/network/tasks/next'

# ------------------------------------------------- cenário 5: publicKey fora do pino
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '{"nodeId":"nd_exec1","operable":true,"signed":true,"signature":"x","algorithm":"Ed25519","publicKey":"OUTRA-CHAVE","allowedTasks":["ASYNC_JOB"],"allowedRoutes":[]}' ;;
  *) printf 'CHAMADA-INESPERADA %s' "\$url" >> "$TMP/curl-calls" ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom)
assert_contains 'config com publicKey divergente do pino é recusada' "$out" 'publicKey diferente do pino'
assert_not_contains 'sem config confiável não há poll' "$(cat "$TMP/curl-calls")" '/network/tasks/next'

# ------------------------------------------------- cenário 5b: assinatura que não confere com o pino
# O publicKey confere com o pino (a string foi copiada), mas a assinatura não é do pino:
# é exatamente o que um Control Plane comprometido ou um proxy no caminho entrega. Antes
# da verificação de Ed25519 isto PASSAVA — comparar só o campo provava que o atacante
# sabia copiar uma string.
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":11,"profiles":["NODE_WORKER"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":51200,"bandwidthMbps":100},"allowedTasks":["ASYNC_JOB"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"c2ln","algorithm":"Ed25519","publicKey":"$CP_PUB"}' ;;
  *) printf 'CHAMADA-INESPERADA %s' "\$url" >> "$TMP/curl-calls" ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom)
assert_contains 'assinatura que não é do pino é recusada' "$out" 'assinatura da config não confere com o pino'
assert_not_contains 'assinatura inválida não vira permissão de poll' "$(cat "$TMP/curl-calls")" '/network/tasks/next'

# ------------------------------------------------- cenário 5c: config adulterada depois de assinada
# A assinatura é VÁLIDA, mas sobre outra lista de permissões: quem mexeu no corpo trocou
# allowedTasks por um tipo que o Control Plane nunca autorizou. Se o nó conferisse só
# "existe assinatura", cederia a permissão injetada. Aqui ele reconstitui a linha
# canônica do corpo recebido e vê que a assinatura não é dela.
TAMPERED_SIG="$(sign_limits_config 12 '["NODE_WORKER"]' 4 8192 51200 100 '["ASYNC_JOB"]' 2)"
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":12,"profiles":["NODE_WORKER"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":51200,"bandwidthMbps":100},"allowedTasks":["ASYNC_JOB","MEDIA_TRANSCODE"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"$TAMPERED_SIG","algorithm":"Ed25519","publicKey":"$CP_PUB"}' ;;
  *) printf 'CHAMADA-INESPERADA %s' "\$url" >> "$TMP/curl-calls" ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom)
assert_contains 'permissão injetada no corpo invalida a assinatura' "$out" 'assinatura da config não confere com o pino'
assert_not_contains 'config adulterada não habilita execução' "$(cat "$TMP/curl-calls")" '/network/tasks/next'

# ------------------------------------------------- cenário 5d: termo menor que o último aceito
# O nó já aceitou o termo 5 e depois recebe uma config do termo 2 — assinada de verdade
# pela chave pinada. É a assinatura legítima de um Control Plane que foi deposto e voltou a
# responder: prova de autoria não basta, o termo não pode andar para trás (doc 06 §4, regra 2).
NH_TERM="$TMP/node-home-termo"; rm -rf "$NH_TERM"; mkdir -p "$NH_TERM"; chmod 700 "$NH_TERM"
printf '%s\n' '{"nodeId":"nd_exec1","status":"ACTIVE"}' > "$NH_TERM/node.json"
printf 'enk_echoteste0123\n' > "$NH_TERM/api-key"; chmod 600 "$NH_TERM/api-key"
printf '%s' "$CP_PUB" > "$NH_TERM/pinning-key"; chmod 600 "$NH_TERM/pinning-key"
printf '5\n' > "$NH_TERM/term"
CONFIG_TERM_BAIXO='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":9,"profiles":["NODE_WORKER"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":51200,"bandwidthMbps":100},"allowedTasks":["ASYNC_JOB"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 9 '["NODE_WORKER"]' 4 8192 51200 100 '["ASYNC_JOB"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_TERM_BAIXO' ;;
  *) printf 'CHAMADA-INESPERADA %s' "\$url" >> "$TMP/curl-calls" ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NH_TERM")
assert_contains 'config de termo menor é recusada como autoridade deposta' "$out" 'autoridade deposta, recusada'
assert_not_contains 'autoridade deposta não consegue poll' "$(cat "$TMP/curl-calls")" '/network/tasks/next'
assert_eq 'termo recusado não rebaixa o último aceito' '5' "$(head -n 1 "$NH_TERM/term")"

# ------------------------------------------------- cenário 5e: termo maior é aceito
# O mesmo nó, agora com uma config do termo 3 sobre o último aceito (1): assinatura confere e
# o termo sobe, então o ciclo segue e a tarefa roda. O registro local acompanha o termo novo.
printf '1\n' > "$NH_TERM/term"
CONFIG_TERM_ALTO='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":10,"profiles":["NODE_WORKER"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":51200,"bandwidthMbps":100},"allowedTasks":["ASYNC_JOB"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":3,"signed":true,"signature":"'"$(sign_limits_config 10 '["NODE_WORKER"]' 4 8192 51200 100 '["ASYNC_JOB"]' 3)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_TERM_ALTO' ;;
  */network/tasks/next) printf '%s' '$TASK_ASSIGNED' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"tk_1","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) printf 'CHAMADA-INESPERADA %s' "\$url" >> "$TMP/curl-calls" ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NH_TERM")
assert_contains 'config de termo maior é aceita e a tarefa roda' "$out" 'DONE tk_1'
assert_eq 'termo aceito sobe o registro local' '3' "$(head -n 1 "$NH_TERM/term")"

# ------------------------------------------------- cenário 5f: o termo aceito sobe no heartbeat
# Regra 5 do doc 06 §4: o Control Plane só descobre que este nó viu um mando MAIOR que o dele
# se o nó contar o termo. Quem pergunta é o heartbeat, então o termo vai no corpo dele — a
# config é resposta do servidor, não canal de subida. E nó sem termo aceito não manda o campo:
# mandar zero afirmaria "vi o termo zero", que não é a mesma coisa que não ter visto nada.
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  *) printf 'CHAMADA-INESPERADA %s' "\$url" >> "$TMP/curl-calls" ;;
esac
MOCK
chmod +x "$TMP/curl"
printf '4\n' > "$NH_TERM/term"
out=$(run_custom "$NH_TERM")
assert_contains 'heartbeat reporta o termo aceito' "$(cat "$TMP/curl-calls")" '"observedTerm":4'
rm -f "$NH_TERM/term"
out=$(run_custom "$NH_TERM")
assert_not_contains 'nó sem termo aceito não inventa termo no heartbeat' "$(cat "$TMP/curl-calls")" 'observedTerm'

# ------------------------------------------------- cenário 5g: o disco livre medido sobe no heartbeat
# O `declaredDiskMb` do enroll é o que o participante PROMETEU; o que existe de fato só o nó sabe.
# Um nó que perdeu disco continua sendo tratado como se tivesse tudo que prometeu enquanto o
# Control Plane não receber a medida.
out=$(run_custom "$NH_TERM")
assert_contains 'heartbeat manda o disco livre medido' "$(cat "$TMP/curl-calls")" '"diskFreeMb":'

# E não manda ZERO quando não conseguiu medir: nulo é "não reportado", zero é "sem espaço". O
# harness roda com um `df` stub que falha para provar que o campo simplesmente não sai.
make_command df 'exit 1'
out=$(run_custom "$NH_TERM")
assert_not_contains 'sem medida de disco, o campo não é inventado' "$(cat "$TMP/curl-calls")" '"diskFreeMb"'
make_command df 'printf "Filesystem 1024-blocks Used Available Capacity Mounted on\n/dev/root 100 50 50 50%% /\n"'
out=$(run_custom "$NH_TERM")
assert_contains 'df cmd disponível => disco livre medido' "$(cat "$TMP/curl-calls")" '"diskFreeMb":'

# ------------------------------------------------- cenário 5h: o TAMANHO do volume, ao lado do livre
# Brief do Storage §7: "espaço reservado pelo participante" é total - cedido. Sem o total no
# heartbeat, o Control Plane só sabe quanto sobra, e a reserva ("2 TB de disco, 500 GB
# reservados") é impossível de calcular. Os dois saem da MESMA linha do `df`.
# O mock é o do ciclo completo: o heartbeat já passou do cenário 5f, que só respondia a ele.
make_curl
make_command df 'printf "Filesystem 1024-blocks Used Available Capacity Mounted on\n/dev/root 2097152 1197152 900000 58%% /\n"'
out=$(run_custom "$NH_TERM")
assert_contains 'heartbeat manda o tamanho do volume medido' "$(cat "$TMP/curl-calls")" '"diskTotalMb":2097152'
assert_contains 'o tamanho vem da mesma linha do livre (não do declarado)' "$(cat "$TMP/curl-calls")" '"diskFreeMb":900000'

# Sem `df`, nenhum dos dois é inventado — nem o total virando 0, que diria "volume de tamanho zero".
make_command df 'exit 1'
out=$(run_custom "$NH_TERM")
assert_not_contains 'sem medida, o tamanho do volume não é inventado' "$(cat "$TMP/curl-calls")" '"diskTotalMb"'

# ---- uso do conteúdo (§7: "capacidade utilizada pelo Énóis")
# O nó conta o ESTADO DE CONTEÚDO (edge/ + replica/ + objects/), que é o que o teto assinado mede.
# É a conta que o painel compara com o declarado; o disco livre, que qualquer processo derruba, não
# serve para isso.
mkdir -p "$NH_TERM/objects" "$NH_TERM/edge/prof"
head -c 1048576 /dev/zero > "$NH_TERM/objects/aa.bin"
head -c 2097152 /dev/zero > "$NH_TERM/edge/prof/bb.json"
out=$(run_custom "$NH_TERM")
assert_contains 'heartbeat manda o uso do conteudo medido' "$(cat "$TMP/curl-calls")" '"usedMb":3'

# A credencial não entra na conta: node.json e api-key não são conteúdo, e um estouro de cache não
# pode derrubar o nó apagando a própria chave.
head -c 5242880 /dev/zero > "$NH_TERM/node.json"
out=$(run_custom "$NH_TERM")
assert_contains 'a credencial nao entra no uso do conteudo' "$(cat "$TMP/curl-calls")" '"usedMb":3'
printf '%s\n' '{"nodeId":"nd_exec1","status":"ACTIVE"}' > "$NH_TERM/node.json"
rm -rf "$NH_TERM/objects" "$NH_TERM/edge"
# O `df` volta a desligar-se: os cenários seguintes contam com ele fora do stub de medida.
make_command df 'exit 1'
rm -f "$TMP/df"

# ------------------------------------------------- cenário 6: credencial nunca em log
out=$(run_one_cycle "$TASK_ASSIGNED")
assert_not_contains 'executor não imprime a API key' "$out" 'enk_echoteste0123'

# ------------------------------------------------- cenário 7: sem pino, sem config confiável
# Nó enrolado antes do pinning existir (fluxo antigo): a recusa é explícita e não há poll.
rm -rf "$TMP/node-home-sempino"; mkdir -p "$TMP/node-home-sempino"; chmod 700 "$TMP/node-home-sempino"
printf '%s\n' '{"nodeId":"nd_exec1","status":"ACTIVE"}' > "$TMP/node-home-sempino/node.json"
printf 'enk_echoteste0123\n' > "$TMP/node-home-sempino/api-key"; chmod 600 "$TMP/node-home-sempino/api-key"
: > "$TMP/curl-calls"
out=$(run_one_cycle '' "$TMP/node-home-sempino")
assert_contains 'sem pino a config é recusada com instrução' "$out" 'sem pinning-key'
assert_not_contains 'sem pino não há poll' "$(cat "$TMP/curl-calls")" '/network/tasks/next'



# ------------------------------------------------- cenário 8: MEDIA_TRANSCODE executado de verdade
# O nó baixa a origem, roda a receita do Control Plane (MediaTranscodeSpec) e envia
# o resultado; declara o que o Control Plane MEDIU na resposta do PUT.
MP="$TMP/media-probe"; rm -rf "$MP"; mkdir -p "$MP"
printf '%s' 'FAKE-MP4-BYTES' > "$MP/out.bin"

TASK_MEDIA='{"tasks":[{"taskId":"tk_9","type":"MEDIA_TRANSCODE","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"media:abc","payload":"{\"mediaId\":\"md_1\",\"sourceKey\":\"u/md_1/file.mp4\",\"mimeType\":\"video/mp4\",\"sourceBytes\":1234,\"sourceSha256\":\"aa11\",\"resultKey\":\"md_1/file.transcoded.mp4\",\"resultBudgetBytes\":9999}","dataClass":"PUBLIC_MEDIA"}],"mode":"NORMAL","serverTime":"now"}'

CONFIG_MEDIA='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":4,"profiles":["NODE_MEDIA"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":51200,"bandwidthMbps":100},"allowedTasks":["MEDIA_TRANSCODE"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 4 '["NODE_MEDIA"]' 4 8192 51200 100 '["MEDIA_TRANSCODE"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'

# ffmpeg de prova: registra argv e escreve o "arquivo transcodificado".
make_command ffmpeg "printf '%s\n' \"\$*\" >> '$MP/ffmpeg-args'
out=\"\${@: -1}\"; out=\"\${out#file:}\"; printf '%s' 'FAKE-MP4-BYTES' > \"\$out\"; exit 0"

: > "$TMP/curl-calls"; : > "$MP/ffmpeg-args"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_MEDIA' ;;
  */network/tasks/next) printf '%s' '$TASK_MEDIA' ;;
  */network/media/md_1/source) printf '%s' 'SOURCE-BYTES' ;;
  */network/media/md_1/result) printf '%s' '{"status":"STORED","resultKey":"md_1/file.transcoded.mp4","resultBytes":13,"resultSha256":"bb22cc33"}' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom)
assert_contains 'transcode baixa a origem designada' "$(cat "$TMP/curl-calls")" '/network/media/md_1/source'
assert_contains 'transcode envia o resultado ao Control Plane' "$(cat "$TMP/curl-calls")" '/network/media/md_1/result'
assert_contains 'ffmpeg roda com o filtro de escala do Control Plane' "$(cat "$MP/ffmpeg-args")" "min(854,iw)"
assert_contains 'ffmpeg usa o encoder fixo (libx264, crf 28)' "$(cat "$MP/ffmpeg-args")" '-c:v libx264 -preset veryfast -crf 28'
assert_contains 'ffmpeg confina protocolo a arquivo local' "$(cat "$MP/ffmpeg-args")" '-protocol_whitelist file'
assert_contains 'mp4 pede moov na frente (faststart)' "$(cat "$MP/ffmpeg-args")" '-movflags +faststart'
assert_contains 'resultado declara as medidas do Control Plane' "$(cat "$TMP/curl-calls")" '\"resultSha256\":\"bb22cc33\"'
assert_contains 'resultado declara o tamanho medido' "$(cat "$TMP/curl-calls")" '\"resultBytes\":13'
assert_contains 'task é concluída' "$out" 'transcode DONE tk_9'
assert_eq 'um único resultado postado' '1' "$(results_posted)"

# O diretório de trabalho do nó não sobrevive ao ciclo.
assert_eq 'temporários do transcode apagados' '0' "$(find "$NH" -maxdepth 1 -name 'work-task-*' | wc -l | tr -d ' ')"

# ------------------------------------------------- cenário 8b: MEDIA_THUMBNAIL executado de verdade
# Mesmo contrato do transcode: baixa a origem designada, roda a receita do
# MediaThumbnailSpec (JPEG 320 px, primeiro quadro, demuxer fixo por mime) e envia o
# resultado; declara as medidas que o Control Plane devolveu ao medir o arquivo.
TASK_THUMB='{"tasks":[{"taskId":"tk_10","type":"MEDIA_THUMBNAIL","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"thumb:abc","payload":"{\"mediaId\":\"md_2\",\"sourceKey\":\"u/md_2/file.png\",\"mimeType\":\"image/png\",\"sourceBytes\":1234,\"sourceSha256\":\"aa11\",\"resultKey\":\"md_2/file.thumb.jpg\",\"resultBudgetBytes\":2097152}","dataClass":"PUBLIC_MEDIA"}],"mode":"NORMAL","serverTime":"now"}'

CONFIG_THUMB='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":5,"profiles":["NODE_MEDIA"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":51200,"bandwidthMbps":100},"allowedTasks":["MEDIA_THUMBNAIL"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 5 '["NODE_MEDIA"]' 4 8192 51200 100 '["MEDIA_THUMBNAIL"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'

: > "$TMP/curl-calls"; : > "$MP/ffmpeg-args"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_THUMB' ;;
  */network/tasks/next) printf '%s' '$TASK_THUMB' ;;
  */network/media/md_2/thumbnail/source) printf '%s' 'SOURCE-PNG' ;;
  */network/media/md_2/thumbnail/result) printf '%s' '{"status":"STORED","resultKey":"md_2/file.thumb.jpg","resultBytes":9,"resultSha256":"dd44ee55"}' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom)
assert_contains 'miniatura baixa a origem designada' "$(cat "$TMP/curl-calls")" '/network/media/md_2/thumbnail/source'
assert_contains 'miniatura envia o resultado ao Control Plane' "$(cat "$TMP/curl-calls")" '/network/media/md_2/thumbnail/result'
assert_contains 'miniatura usa demuxer fixo do tipo (png_pipe)' "$(cat "$MP/ffmpeg-args")" '-f png_pipe'
assert_contains 'miniatura usa o filtro de 320 px do Control Plane' "$(cat "$MP/ffmpeg-args")" "min(320,iw)"
assert_contains 'miniatura extrai um único quadro' "$(cat "$MP/ffmpeg-args")" '-frames:v 1'
assert_contains 'miniatura codifica JPEG fixo (mjpeg q 5)' "$(cat "$MP/ffmpeg-args")" '-c:v mjpeg -q:v 5'
assert_contains 'miniatura confina protocolo a arquivo local' "$(cat "$MP/ffmpeg-args")" '-protocol_whitelist file'
assert_contains 'miniatura usa muxer mjpeg' "$(cat "$MP/ffmpeg-args")" '-f mjpeg'
assert_contains 'resultado da miniatura declara as medidas do Control Plane' "$(cat "$TMP/curl-calls")" '\"resultSha256\":\"dd44ee55\"'
assert_contains 'resultado da miniatura declara o tamanho medido' "$(cat "$TMP/curl-calls")" '\"resultBytes\":9'
assert_contains 'miniatura é concluída' "$out" 'thumbnail DONE tk_10'
assert_eq 'um único resultado postado pela miniatura' '1' "$(results_posted)"
assert_eq 'temporários da miniatura apagados' '0' "$(find "$NH" -maxdepth 1 -name 'work-thumb-*' | wc -l | tr -d ' ')"

# ------------------------------------------------- cenário 8c: tipo autorizado sem executor falha explícito
# Antes o `*)` respondia DONE com eco do idempotencyKey para qualquer tipo — a tarefa
# parecia concluída sem efeito. Só ASYNC_JOB mantém o eco de ciclo de vida.
TASK_UNSUPPORTED='{"tasks":[{"taskId":"tk_11","type":"OBJECT_GET","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"get:abc","payload":"{}","dataClass":"INTERNAL"}],"mode":"NORMAL","serverTime":"now"}'
CONFIG_UNSUP='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":6,"profiles":["NODE_STORAGE"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":51200,"bandwidthMbps":100},"allowedTasks":["OBJECT_GET"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 6 '["NODE_STORAGE"]' 4 8192 51200 100 '["OBJECT_GET"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_UNSUP' ;;
  */network/tasks/next) printf '%s' '$TASK_UNSUPPORTED' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"FAILED","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom)
assert_contains 'tipo sem executor falha com código próprio' "$out" 'FAILED tk_11 (TASK_EXECUTOR_UNSUPPORTED)'
assert_contains 'resultado postado como FAILED TASK_EXECUTOR_UNSUPPORTED' "$(cat "$TMP/curl-calls")" '"code":"TASK_EXECUTOR_UNSUPPORTED"'
assert_not_contains 'tipo sem executor não posta DONE' "$(cat "$TMP/curl-calls")" '\"echo\"'
assert_eq 'um único resultado postado na falha explícita' '1' "$(results_posted)"
# O ciclo seguinte já lê a config nova e declara a capacidade honesta: OBJECT_GET não roda aqui.
out=$(run_custom)
assert_contains 'tipo sem executor não é declarado como capacidade' \
  "$(/bin/grep '/network/nodes/me/config' "$TMP/curl-calls" | head -n 1)" 'executorTaskTypes=[]'
# Limpa a janela de declaração para o cenário 9 (que espera a mudança de capacidade do ffmpeg).
rm -f "$NH/executor-capabilities.json"

# O cenário 9 reaproveita o stub do transcode (CONFIG_MEDIA/TASK_MEDIA), que os cenários
# 8b/8c substituíram: restaura o stub padrão de mídia antes de removê-lo.
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_MEDIA' ;;
  */network/tasks/next) printf '%s' '$TASK_MEDIA' ;;
  */network/media/md_1/source) printf '%s' 'SOURCE-BYTES' ;;
  */network/media/md_1/result) printf '%s' '{"status":"STORED","resultKey":"md_1/file.transcoded.mp4","resultBytes":13,"resultSha256":"bb22cc33"}' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"

# ------------------------------------------------- cenário 9: sem ffmpeg, recusa explícita
rm -f "$TMP/ffmpeg"
: > "$TMP/curl-calls"
out=$(run_custom)
assert_contains 'sem ffmpeg a tarefa falha com código próprio' "$(cat "$TMP/curl-calls")" 'TASK_EXECUTOR_MISSING'
assert_not_contains 'sem ffmpeg não baixa a origem' "$(cat "$TMP/curl-calls")" '/network/media/md_1/source'

# ------------------------------------------------- cenário 9.1: a máquina sem executor DECLARA isso
# A permissão assinada autoriza MEDIA_TRANSCODE (o perfil é NODE_MEDIA), e a máquina pode não ter o
# ffmpeg. Sem a declaração, o Control Plane designa, o nó tenta, falta o binário e a tarefa gasta uma
# tentativa — uma por ciclo. A declaração vai JUNTO do GET da config (não há segundo canal): o que
# esta máquina consegue executar dos tipos que a config autoriza.
declare_line() { /bin/grep '/network/nodes/me/config' "$TMP/curl-calls" | /bin/grep 'executorTaskTypes' | head -n 1 || true; }
# Lista VAZIA é o caso honesto: o único tipo autorizado não roda aqui, e a declaração vai com `[]` —
# não com a lista autorizada. O ciclo 9, logo antes, rodou sem ffmpeg.
assert_contains 'sem ffmpeg a declaração sai com a lista vazia' "$(declare_line)" 'executorTaskTypes=[]'
assert_not_contains 'sem ffmpeg o tipo ausente não é declarado' "$(declare_line)" 'MEDIA_TRANSCODE'
# A assinatura da config de prova é genuína: o nó a lê e guarda. Sem isto, um bloco seguinte cuja config
# o nó recusa por assinatura pareceria "declarou sobre a config anterior" e o teste passaria por engano.
assert_contains 'a config de prova é aceita pelo nó (assinatura confere)' "$(grep -o '"allowedTasks":\[[^]]*\]' "$NH/config.json")" '"MEDIA_TRANSCODE"'
# Com o ffmpeg de volta, o MESMO pedido declara o tipo: a declaração é a capacidade de agora.
make_command ffmpeg 'exit 0'
out=$(run_custom)
# `-E` porque a linha do registro é longa: sem ele o sed corta em 79 caracteres e o nome do tipo
# (no fim do pedido) nem aparece. A captura é o valor do campo até o fim do argumento.
declare_body=$(sed -nE 's/.*executorTaskTypes=(\[[^]]*\]).*/\1/p' <<<"$(declare_line)" | tail -1)
assert_eq 'com ffmpeg de volta o pedido declara o tipo' "$declare_body" '["MEDIA_TRANSCODE"]'
# O intervalo: declaração igual à que o Control Plane já recebeu e instante recente não se repetem.
assert_eq 'a declaração aceita fica com instante e corpo' \
  "$(sed -n '2,$p' "$NH/executor-capabilities.json")" "$declare_body"
out=$(run_custom)
assert_not_contains 'lista igual dentro da janela: nenhuma declaração repetida' "$(declare_line)" 'executorTaskTypes'
# Instante vencido: a mesma lista é declarada de novo (a janela é o que pausa, não a igualdade).
printf '1\n%s\n' "$declare_body" > "$NH/executor-capabilities.json"
out=$(run_custom)
# O recorte pelos tipos AUTORIZADOS: a permissão do perfil não é a declaração. O perfil continua
# NODE_MEDIA, que libera MEDIA_TRANSCODE, e a máquina tem o ffmpeg — mas a lista autorizada que o nó lê
# é VAZIA e não sobra tarefa a declarar. O "declara pelo perfil" diria `["MEDIA_TRANSCODE"]` aqui.
#
# A lista vazia é a que o Control Plane manda para um nó fora de operação
# (`NetworkConfigService.allowedTasks`); aqui ela é posta no cache, que é o que a declaração lê no
# início do ciclo. O cache da config assinada do cenário volta logo depois.
python3 - "$NH" <<'PY'
import io, sys, os
nh = sys.argv[1]
anterior = io.open(os.path.join(nh, "config.json"), encoding="utf-8").read()
io.open(os.path.join(nh, "config.json"), "w", encoding="utf-8").write(
    anterior.replace('"allowedTasks":["MEDIA_TRANSCODE"]', '"allowedTasks":[]'))
PY
printf '1\n["MEDIA_TRANSCODE"]\n' > "$NH/executor-capabilities.json"
out=$(run_custom)
assert_contains 'a config que não autoriza nada faz a declaração ficar vazia' "$(declare_line)" 'executorTaskTypes=[]'
CONFIG_MEDIA='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":4,"profiles":["NODE_MEDIA"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":51200,"bandwidthMbps":100},"allowedTasks":["MEDIA_TRANSCODE"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 4 '["NODE_MEDIA"]' 4 8192 51200 100 '["MEDIA_TRANSCODE"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
CONFIG_MEDIA='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":4,"profiles":["NODE_MEDIA"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":51200,"bandwidthMbps":100},"allowedTasks":["MEDIA_TRANSCODE"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'$(sign_limits_config 4 '["NODE_MEDIA"]' 4 8192 51200 100 '["MEDIA_TRANSCODE"]' 2 300 ausente)'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
# A perda do executor NÃO espera a janela: a lista mudou, e o Control Plane tem de saber antes de
# designar mais trabalho que esta máquina não faz. O instante do release é recente: o que força a saída
# é a lista ter mudado, não a janela.
rm -f "$TMP/ffmpeg"
printf '%s\n["MEDIA_TRANSCODE"]\n' "$(date +%s)" > "$NH/executor-capabilities.json"
out=$(run_custom)
assert_contains 'a perda do executor muda a declaração na hora' "$(declare_line)" 'executorTaskTypes=[]'
make_command ffmpeg 'exit 0'
# Queda de transporte não conta como publicado: a declaração sai e não chega, o arquivo fica com o
# instante antigo, e o ciclo seguinte declara de novo sem esperar a janela.
printf '1\n["MEDIA_TRANSCODE"]\n' > "$NH/executor-capabilities.json"
rm -f "$TMP/ffmpeg"
# A chamada que FALHA é a que interessa aqui: o stub que só registra depois de responder não deixa
# rastro da tentativa, e "não chegou" e "não tentou" ficariam iguais. Este stub registra antes.
cp "$TMP/curl" "$TMP/curl-bom"
cat > "$TMP/curl-queda" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) exit 7 ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl-queda"
mv "$TMP/curl-queda" "$TMP/curl"
out=$(run_custom)
assert_contains 'a declaração de agora saiu' "$(declare_line)" 'executorTaskTypes=[]'
assert_eq 'sem resposta o instante não é dado como publicado' '1' "$(head -n 1 "$NH/executor-capabilities.json")"
assert_contains 'nem o corpo publicado muda' "$(sed -n '2,$p' "$NH/executor-capabilities.json")" 'MEDIA_TRANSCODE'
mv "$TMP/curl-bom" "$TMP/curl"
out=$(run_custom)
assert_contains 'o pedido que não chegou é refeito antes da janela' "$(declare_line)" 'executorTaskTypes=[]'
make_command ffmpeg 'exit 0'


# ------------------------------------------------- cenário 10: READ_QUERY (réplica de leitura)
# O nó percorre o catálogo por cursor, lê o corpo de cada item, guarda e confirma
# com versão+hash. Item já em dia (version conhecida) volta changed=false e não é
# rebaixado — nem reenviado.
NR="$TMP/node-replica"; rm -rf "$NR"; mkdir -p "$NR"; chmod 700 "$NR"
cp "$NH/node.json" "$NR/node.json"; cp "$NH/api-key" "$NR/api-key"
cp "$NH/pinning-key" "$NR/pinning-key"

CONFIG_REPLICA='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":5,"profiles":["NODE_READ_REPLICA"],"limits":{"cpuCores":2,"memoryMb":4096,"diskMb":20480,"bandwidthMbps":50},"allowedTasks":["READ_QUERY"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 5 '["NODE_READ_REPLICA"]' 2 4096 20480 50 '["READ_QUERY"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
TASK_REPLICA='{"tasks":[{"taskId":"tk_r1","type":"READ_QUERY","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"replica:PROFILE","payload":"{\"kind\":\"PROFILE\"}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}'

# Duas páginas: a primeira tem 2 perfis (um já em dia), a segunda fecha o catálogo.
# O stub de conteúdo responde changed=false quando a query traz version=igual.
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_REPLICA' ;;
  */network/tasks/next) printf '%s' '$TASK_REPLICA' ;;
  */network/replica/PROFILE\?limit=100)
    printf '%s' '{"kind":"PROFILE","items":["ana","bia"],"hasMore":true,"nextAfterAt":"2026-11-10T10:00:00Z","nextAfterId":"u2"}' ;;
  */network/replica/PROFILE*afterAt=*)
    printf '%s' '{"kind":"PROFILE","items":["caio"],"hasMore":false,"nextAfterAt":"2026-11-11T10:00:00Z","nextAfterId":"u3"}' ;;
  */network/content/PROFILE/ana)
    printf '%s' '{"kind":"PROFILE","contentId":"ana","version":3,"contentHash":"h-ana","changed":true,"body":"{\\"username\\":\\"ana\\"}"}'
    [[ "\$*" == *"-w"* ]] && printf '\n200' ;;
  */network/content/PROFILE/bia)
    printf '%s' '{"kind":"PROFILE","contentId":"bia","version":4,"contentHash":"h-bia","changed":true,"body":"{\\"username\\":\\"bia\\"}"}'
    [[ "\$*" == *"-w"* ]] && printf '\n200' ;;
  */network/content/PROFILE/caio)
    printf '%s' '{"kind":"PROFILE","contentId":"caio","version":1,"contentHash":"h-caio","changed":true,"body":"{\\"username\\":\\"caio\\"}"}'
    [[ "\$*" == *"-w"* ]] && printf '\n200' ;;
  */network/content/PROFILE/*/synced) printf '%s' '{"contentId":"x","status":"SYNCED"}' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NR")
assert_contains 'réplica percorre o catálogo' "$(cat "$TMP/curl-calls")" '/network/replica/PROFILE?limit=100'
assert_contains 'réplica usa o cursor devolvido (nunca offset)' "$(cat "$TMP/curl-calls")" 'afterAt=2026-11-10T10:00:00Z'
assert_contains 'réplica lê o corpo de cada id' "$(cat "$TMP/curl-calls")" '/network/content/PROFILE/ana'
assert_contains 'réplica confirma o que guardou' "$(cat "$TMP/curl-calls")" '/network/content/PROFILE/ana/synced'
assert_contains 'confirmação leva versão e hash' "$(cat "$TMP/curl-calls")" '{"sourceVersion":3,"contentHash":"h-ana"}'
assert_eq 'corpo guardado no disco do nó' '{"username":"ana"}' "$(cat "$NR/replica/PROFILE/ana.json")"
assert_eq 'versão guardada ao lado do corpo' '3' "$(cat "$NR/replica/PROFILE/ana.version")"
assert_contains 'travessia concluída é reportada' "$out" 'travessia concluída'
assert_contains 'resultado declara complete=true' "$(cat "$TMP/curl-calls")" '\"complete\":true'
assert_eq 'cursor limpo ao concluir' '' "$(cat "$NR/replica/cursor-PROFILE")"

# Segunda rodada: com a versão guardada, o nó pergunta version= e o Control Plane
# responde changed=false — nada é rebaixado nem reconfirmado.
: > "$TMP/curl-calls"
out=$(run_custom "$NR")
assert_contains 'nó pergunta a versão que já tem' "$(cat "$TMP/curl-calls")" '/network/content/PROFILE/ana?version=3'
assert_not_contains 'item em dia não é reconfirmado' "$(cat "$TMP/curl-calls")" 'ana/synced'
assert_eq 'corpo em dia permanece intacto' '{"username":"ana"}' "$(cat "$NR/replica/PROFILE/ana.json")"

# ------------------------------------------------- cenário 11: réplica sem kind no payload
TASK_REPLICA_BAD='{"tasks":[{"taskId":"tk_r2","type":"READ_QUERY","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"replica:x","payload":"{}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}'
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_REPLICA' ;;
  */network/tasks/next) printf '%s' '$TASK_REPLICA_BAD' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"FAILED","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NR")
assert_contains 'réplica sem kind falha com código próprio' "$(cat "$TMP/curl-calls")" 'TASK_PAYLOAD_INVALID'
assert_not_contains 'sem kind não consulta catálogo' "$(cat "$TMP/curl-calls")" '/network/replica/'


# ------------------------------------------------- cenário 12: agregado que sumiu da origem
# 404 na origem (perfil banido / comunidade excluída) NÃO é falha de leitura: o nó
# descarta o corpo guardado. Manter faria o nó servir o que a vitrine esconde.
printf '%s' '{"username":"dora"}' > "$NR/replica/PROFILE/dora.json"
printf '2\n' > "$NR/replica/PROFILE/dora.version"
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_REPLICA' ;;
  */network/tasks/next) printf '%s' '$TASK_REPLICA' ;;
  */network/replica/PROFILE*)
    printf '%s' '{"kind":"PROFILE","items":["dora"],"hasMore":false,"nextAfterAt":"2026-11-11T10:00:00Z","nextAfterId":"u3"}' ;;
  */network/content/PROFILE/dora*)
    [[ "\$*" == *"-w"* ]] && printf '\n404' || exit 22 ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NR")
assert_eq 'agregado que sumiu é descartado' '0' "$(find "$NR/replica/PROFILE" -name 'dora*' | wc -l | tr -d ' ')"
assert_contains 'remoção é reportada no resultado' "$(cat "$TMP/curl-calls")" '\"removed\":1'
assert_not_contains 'agregado removido não é confirmado como sincronizado' "$(cat "$TMP/curl-calls")" 'dora/synced'

# ------------------------------------------------- cenário 13: EDGE_CACHE (feed de mudanças)
# O nó lê o feed pelo cursor que guardou, baixa só o que mudou pelo mesmo caminho
# autorizado da borda, guarda corpo+versão e confirma /synced. O feed não carrega
# corpo: sem baixar, a entrada ficaria velha até o TTL.
NE="$TMP/node-edge"; rm -rf "$NE"; mkdir -p "$NE"; chmod 700 "$NE"
cp "$NH/node.json" "$NE/node.json"; cp "$NH/api-key" "$NE/api-key"
cp "$NH/pinning-key" "$NE/pinning-key"

CONFIG_EDGE='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":6,"profiles":["NODE_EDGE"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":51200,"bandwidthMbps":200},"allowedTasks":["EDGE_CACHE","EDGE_DELIVER"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 6 '["NODE_EDGE"]' 4 8192 51200 200 '["EDGE_CACHE","EDGE_DELIVER"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
TASK_EDGE='{"tasks":[{"taskId":"tk_e1","type":"EDGE_CACHE","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"edge:cache","payload":"{}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}'

: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_EDGE' ;;
  */network/tasks/next) printf '%s' '$TASK_EDGE' ;;
  */network/content/changes?cursor=0\&limit=200)
    printf '%s' '{"reset":false,"cursor":0,"nextSeq":2,"hasMore":false,"changes":[{"seq":1,"kind":"PROFILE","contentId":"ana","version":3,"contentHash":"h-ana","changedAt":"2026-11-11T10:00:00Z"},{"seq":2,"kind":"COMMUNITY","contentId":"cm_1","version":1,"contentHash":"h-cm","changedAt":"2026-11-11T10:01:00Z"}]}' ;;
  */network/content/PROFILE/ana/synced) printf '%s' '{"contentId":"ana","status":"SYNCED"}' ;;
  */network/content/COMMUNITY/cm_1/synced) printf '%s' '{"contentId":"cm_1","status":"SYNCED"}' ;;
  */network/content/PROFILE/ana*)
    printf '%s' '{"kind":"PROFILE","contentId":"ana","version":3,"contentHash":"h-ana","changed":true,"body":"{\\"username\\":\\"ana\\"}"}'
    [[ "\$*" == *"-w"* ]] && printf '\n200' ;;
  */network/content/COMMUNITY/cm_1*)
    printf '%s' '{"kind":"COMMUNITY","contentId":"cm_1","version":1,"contentHash":"h-cm","changed":true,"body":"{\\"id\\":\\"cm_1\\"}"}'
    [[ "\$*" == *"-w"* ]] && printf '\n200' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NE")
assert_contains 'borda lê o feed pelo cursor do nó' "$(cat "$TMP/curl-calls")" '/network/content/changes?cursor=0&limit=200'
assert_contains 'borda baixa o corpo da mudança' "$(cat "$TMP/curl-calls")" '/network/content/PROFILE/ana'
assert_contains 'borda confirma o que guardou' "$(cat "$TMP/curl-calls")" '/network/content/PROFILE/ana/synced'
assert_contains 'confirmação leva versão e hash' "$(cat "$TMP/curl-calls")" '{"sourceVersion":3,"contentHash":"h-ana"}'
assert_eq 'corpo do perfil guardado no cache' '{"username":"ana"}' "$(cat "$NE/edge/PROFILE/ana.json")"
assert_eq 'versão guardada ao lado do corpo' '3' "$(cat "$NE/edge/PROFILE/ana.version")"
# O gateway HTTP só serve o que o Control Plane confirmou: a marca registra a versão confirmada.
assert_eq 'confirmação do Control Plane marcada para o gateway' '3' "$(cat "$NE/edge/PROFILE/ana.confirmed")"
assert_eq 'corpo da comunidade guardado no cache' '{"id":"cm_1"}' "$(cat "$NE/edge/COMMUNITY/cm_1.json")"
assert_eq 'cursor avançou para a última mudança' '2' "$(cat "$NE/edge/cursor")"
assert_contains 'resultado declara complete=true' "$(cat "$TMP/curl-calls")" '\"complete\":true'
assert_eq 'um único resultado postado' '1' "$(results_posted)"

# ------------------------------------------------- cenário 14: feed podado (reset)
# Cursor atrás da janela retida: o que não foi lido já não existe para reler.
# Descartar o cache e recomeçar do zero é o único caminho que não deixa o nó
# servindo conteúdo velho achando que está em dia.
mkdir -p "$NE/edge/PROFILE"
printf '%s' '{"username":"velho"}' > "$NE/edge/PROFILE/velho.json"
printf '9\n' > "$NE/edge/PROFILE/velho.version"
printf '4\n' > "$NE/edge/cursor"
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_EDGE' ;;
  */network/tasks/next) printf '%s' '$TASK_EDGE' ;;
  */network/content/changes?cursor=4\&limit=200)
    printf '%s' '{"reset":true,"cursor":4,"nextSeq":4,"hasMore":false,"changes":[]}' ;;
  */network/content/changes?cursor=0\&limit=200)
    printf '%s' '{"reset":false,"cursor":0,"nextSeq":7,"hasMore":false,"changes":[{"seq":7,"kind":"PROFILE","contentId":"novo","version":1,"contentHash":"h-novo","changedAt":"2026-11-11T11:00:00Z"}]}' ;;
  */network/content/PROFILE/novo/synced) printf '%s' '{"contentId":"novo","status":"SYNCED"}' ;;
  */network/content/PROFILE/novo*)
    printf '%s' '{"kind":"PROFILE","contentId":"novo","version":1,"contentHash":"h-novo","changed":true,"body":"{\\"username\\":\\"novo\\"}"}'
    [[ "\$*" == *"-w"* ]] && printf '\n200' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NE")
assert_contains 'reset é reconhecido como recarga, não como "nada mudou"' "$out" 'cache descartado'
assert_eq 'cache antigo descartado no reset' '0' "$(find "$NE/edge/PROFILE" -name 'velho*' | wc -l | tr -d ' ')"
assert_eq 'recarga grava o que veio depois do reset' '{"username":"novo"}' "$(cat "$NE/edge/PROFILE/novo.json")"
assert_eq 'cursor final é o da mudança processada' '7' "$(cat "$NE/edge/cursor")"
assert_contains 'reset não gira: feed é pedido duas vezes (4 e 0)' "$(cat "$TMP/curl-calls")" 'changes?cursor=0&limit=200'

# ------------------------------------------------- cenário 15: agregado removido na borda
# Remoção não vira linha no feed: o nó descobre revalidando e recebe 404. Manter o
# corpo guardado faria a borda servir o que a vitrine esconde.
mkdir -p "$NE/edge/PROFILE"
printf '%s' '{"username":"gone"}' > "$NE/edge/PROFILE/gone.json"
printf '2\n' > "$NE/edge/PROFILE/gone.version"
printf '5\n' > "$NE/edge/cursor"
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_EDGE' ;;
  */network/tasks/next) printf '%s' '$TASK_EDGE' ;;
  */network/content/changes?*)
    printf '%s' '{"reset":false,"cursor":5,"nextSeq":6,"hasMore":false,"changes":[{"seq":6,"kind":"PROFILE","contentId":"gone","version":3,"contentHash":"h-gone","changedAt":"2026-11-11T12:00:00Z"}]}' ;;
  */network/content/PROFILE/gone*)
    [[ "\$*" == *"-w"* ]] && printf '\n404' || exit 22 ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NE")
assert_eq 'entrada removida é descartada da borda' '0' "$(find "$NE/edge/PROFILE" -name 'gone*' | wc -l | tr -d ' ')"
assert_contains 'remoção é contada no resultado' "$(cat "$TMP/curl-calls")" '\"removed\":1'
assert_not_contains 'agregado removido não é confirmado como sincronizado' "$(cat "$TMP/curl-calls")" 'gone/synced'

# ------------------------------------------------- cenário 16: EDGE_DELIVER em dia (cache)
# A entrega NÃO é servir HTTP (o nó não expõe porta): é o nó atestar que a entrada do
# cache dele está na versão da origem agora — revalida por ?version=, reconfirma /synced
# e responde com veredicto. Em dia, nenhum corpo é rebaixado: o que se prova é o estado.
TASK_DELIVER='{"tasks":[{"taskId":"tk_d1","type":"EDGE_DELIVER","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"deliver:x","payload":"{\"kind\":\"PROFILE\",\"contentId\":\"ana\"}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}'

mkdir -p "$NE/edge/PROFILE"
printf '%s' '{"username":"ana"}' > "$NE/edge/PROFILE/ana.json"
printf '3\n' > "$NE/edge/PROFILE/ana.version"
printf '9\n' > "$NE/edge/cursor"
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_EDGE' ;;
  */network/tasks/next) printf '%s' '$TASK_DELIVER' ;;
  */network/content/PROFILE/ana/synced) printf '%s' '{"contentId":"ana","status":"SYNCED"}' ;;
  */network/content/PROFILE/ana*)
    printf '%s' '{"kind":"PROFILE","contentId":"ana","version":3,"contentHash":"h-ana","changed":false,"body":null}'
    [[ "\$*" == *"-w"* ]] && printf '\n200' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NE")
assert_contains 'entrega pergunta pela versão que o nó tem' "$(cat "$TMP/curl-calls")" '/network/content/PROFILE/ana?version=3'
assert_contains 'entrega em dia reconfirma o que tem' "$(cat "$TMP/curl-calls")" '/network/content/PROFILE/ana/synced'
assert_contains 'veredicto positivo declara versão e hash' "$(cat "$TMP/curl-calls")" '\"version\":3,\"contentHash\":\"h-ana\",\"deliverable\":true'
assert_contains 'veredicto declara que veio do cache' "$(cat "$TMP/curl-calls")" '\"source\":\"cache\"'
assert_eq 'corpo em dia não é rebaixado' '{"username":"ana"}' "$(cat "$NE/edge/PROFILE/ana.json")"

# ------------------------------------------------- cenário 17: EDGE_DELIVER rebaixa quando o cache ficou velho
# Versão diferente da guardada: o nó baixa o corpo novo, guarda ANTES de confirmar e
# só então responde o veredicto — atestar o que não está em disco é declaração sem lastro.
mkdir -p "$NE/edge/PROFILE"
printf '%s' '{"username":"ana","old":true}' > "$NE/edge/PROFILE/ana.json"
printf '3\n' > "$NE/edge/PROFILE/ana.version"
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_EDGE' ;;
  */network/tasks/next) printf '%s' '$TASK_DELIVER' ;;
  */network/content/PROFILE/ana/synced) printf '%s' '{"contentId":"ana","status":"SYNCED"}' ;;
  */network/content/PROFILE/ana*)
    printf '%s' '{"kind":"PROFILE","contentId":"ana","version":4,"contentHash":"h-ana4","changed":true,"body":"{\\"username\\":\\"ana\\",\\"new\\":true}"}'
    [[ "\$*" == *"-w"* ]] && printf '\n200' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NE")
assert_contains 'cache velho é rebaixado da origem' "$(cat "$TMP/curl-calls")" '/network/content/PROFILE/ana?version=3'
assert_contains 'confirmação da versão nova leva o hash novo' "$(cat "$TMP/curl-calls")" '{"sourceVersion":4,"contentHash":"h-ana4"}'
assert_eq 'corpo novo guardado antes do veredicto' '{"username":"ana","new":true}' "$(cat "$NE/edge/PROFILE/ana.json")"
assert_eq 'versão nova guardada ao lado do corpo' '4' "$(cat "$NE/edge/PROFILE/ana.version")"
assert_contains 'veredicto declara a origem do corpo (refetched)' "$(cat "$TMP/curl-calls")" '\"source\":\"refetched\"'
assert_contains 'veredicto positivo carrega a versão rebaixada' "$(cat "$TMP/curl-calls")" '\"version\":4,\"contentHash\":\"h-ana4\",\"deliverable\":true'

# ------------------------------------------------- cenário 18: EDGE_DELIVER de agregado removido
# 404 na origem: entregar é impossível em qualquer nó. Descartar a entrada local e
# responder veredicto negativo é verdade de capacidade — não é falha do executor.
mkdir -p "$NE/edge/PROFILE"
printf '%s' '{"username":"sumido"}' > "$NE/edge/PROFILE/sumido.json"
printf '2\n' > "$NE/edge/PROFILE/sumido.version"
TASK_DELIVER_GONE='{"tasks":[{"taskId":"tk_d2","type":"EDGE_DELIVER","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"deliver:y","payload":"{\"kind\":\"PROFILE\",\"contentId\":\"sumido\"}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}'
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_EDGE' ;;
  */network/tasks/next) printf '%s' '$TASK_DELIVER_GONE' ;;
  */network/content/PROFILE/sumido*)
    [[ "\$*" == *"-w"* ]] && printf '\n404' || exit 22 ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NE")
assert_eq 'entrega de agregado removido descarta a entrada' '0' "$(find "$NE/edge/PROFILE" -name 'sumido*' | wc -l | tr -d ' ')"
assert_contains 'veredicto negativo por remoção da origem' "$(cat "$TMP/curl-calls")" '\"deliverable\":false,\"reason\":\"CONTENT_GONE\"'
assert_not_contains 'agregado removido não é confirmado como sincronizado' "$(cat "$TMP/curl-calls")" 'sumido/synced'

# ------------------------------------------------- cenário 19: EDGE_DELIVER não é mais eco de ciclo
# O payload sem kind/contentId falha com código próprio — prova de que o tipo saiu do
# `*)` que ecoava o idempotencyKey e passou a ter executor de verdade.
TASK_DELIVER_BAD='{"tasks":[{"taskId":"tk_d3","type":"EDGE_DELIVER","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"deliver:z","payload":"{}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}'
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_EDGE' ;;
  */network/tasks/next) printf '%s' '$TASK_DELIVER_BAD' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"FAILED","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NE")
assert_contains 'entrega sem alvo no payload falha com código próprio' "$(cat "$TMP/curl-calls")" 'TASK_PAYLOAD_INVALID'
assert_not_contains 'payload inválido não consulta a origem' "$(cat "$TMP/curl-calls")" '/network/content/PROFILE'
assert_not_contains 'payload inválido não vira eco de ciclo de vida' "$(cat "$TMP/curl-calls")" '"echo":"deliver:z"'


# ------------------------------------------------- cenário 20: teto de disco declarado na borda
# O participante declara 1 MB (limits.diskMb) e a rede respeita: o cache de borda
# evicta a entrada mais antiga para caber a nova, em vez de crescer sem limite. O
# que foi evictado sai do disco E da contagem; o resto continua servindo.
ND="$TMP/node-disk"; rm -rf "$ND"; mkdir -p "$ND"; chmod 700 "$ND"
cp "$NH/node.json" "$ND/node.json"; cp "$NH/api-key" "$ND/api-key"
cp "$NH/pinning-key" "$ND/pinning-key"
# 1 MB de teto. O corpo novo tem ~1.3 KB; as duas entradas antigas somam ~2 KB.
CONFIG_DISK='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":7,"profiles":["NODE_EDGE"],"limits":{"cpuCores":2,"memoryMb":2048,"diskMb":1,"bandwidthMbps":50},"allowedTasks":["EDGE_CACHE"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 7 '["NODE_EDGE"]' 2 2048 1 50 '["EDGE_CACHE"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
TASK_EDGE_DISK='{"tasks":[{"taskId":"tk_e2","type":"EDGE_CACHE","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"edge:disk","payload":"{}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}'
# Enche o cache até passar de 1 MB: 3 entradas de 400 KB cada.
BIG=$(printf 'x%.0s' $(seq 1 409600))
mkdir -p "$ND/edge/PROFILE"
printf '%s' "$BIG" > "$ND/edge/PROFILE/velho1.json"; printf '1\n' > "$ND/edge/PROFILE/velho1.version"
printf '%s' "$BIG" > "$ND/edge/PROFILE/velho2.json"; printf '2\n' > "$ND/edge/PROFILE/velho2.version"
printf '%s' "$BIG" > "$ND/edge/PROFILE/velho3.json"; printf '3\n' > "$ND/edge/PROFILE/velho3.version"
# Idades distintas: velho1 é o mais antigo e deve sair primeiro.
touch -d '2026-01-01 00:00:00' "$ND/edge/PROFILE/velho1.json"
touch -d '2026-01-02 00:00:00' "$ND/edge/PROFILE/velho2.json"
touch -d '2026-01-03 00:00:00' "$ND/edge/PROFILE/velho3.json"
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_DISK' ;;
  */network/tasks/next) printf '%s' '$TASK_EDGE_DISK' ;;
  */network/content/changes?*)
    printf '%s' '{"reset":false,"cursor":0,"nextSeq":1,"hasMore":false,"changes":[{"seq":1,"kind":"PROFILE","contentId":"novo","version":1,"contentHash":"h-novo","changedAt":"2026-11-11T12:00:00Z"}]}' ;;
  */network/content/PROFILE/novo/synced) printf '%s' '{"contentId":"novo","status":"SYNCED"}' ;;
  */network/content/PROFILE/novo*)
    printf '%s' '{"kind":"PROFILE","contentId":"novo","version":1,"contentHash":"h-novo","changed":true,"body":"{\\"username\\":\\"novo\\"}"}'
    [[ "\$*" == *"-w"* ]] && printf '\n200' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$ND")
assert_eq 'entrada mais antiga evictada (mtime) para caber a nova' '0' "$(find "$ND/edge/PROFILE" -name 'velho1*' | wc -l | tr -d ' ')"
assert_eq 'entrada mais nova do cache sobrevive' '1' "$(find "$ND/edge/PROFILE" -name 'velho3.json' | wc -l | tr -d ' ')"
assert_eq 'entrada nova é gravada depois de abrir espaço' '{"username":"novo"}' "$(cat "$ND/edge/PROFILE/novo.json")"
assert_contains 'resultado declara a evicção' "$(cat "$TMP/curl-calls")" '\"evicted\":1'
assert_not_contains 'entrada que coube não é contada como perdida' "$(cat "$TMP/curl-calls")" '"dropped":1'
assert_eq 'conteúdo guardado cabe no teto declarado' '1' "$(if (( $(stat -c %s "$ND/edge/PROFILE"/*.json | awk '{s+=$1} END {print s}') <= 1048576 )); then echo 1; else echo 0; fi)"

# ------------------------------------------------- cenário 21: sem teto declarado, nó não recusa gravar
# diskMb=0 é "não declarou limite", não "não pode gravar nada": o nó não pode parar
# de servir por causa de um campo ausente na config.
NC="$TMP/node-nocap"; rm -rf "$NC"; mkdir -p "$NC"; chmod 700 "$NC"
cp "$NH/node.json" "$NC/node.json"; cp "$NH/api-key" "$NC/api-key"
cp "$NH/pinning-key" "$NC/pinning-key"
CONFIG_NOCAP='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":8,"profiles":["NODE_EDGE"],"limits":{"cpuCores":2,"memoryMb":2048,"diskMb":0,"bandwidthMbps":50},"allowedTasks":["EDGE_CACHE"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 8 '["NODE_EDGE"]' 2 2048 0 50 '["EDGE_CACHE"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_NOCAP' ;;
  */network/tasks/next) printf '%s' '$TASK_EDGE_DISK' ;;
  */network/content/changes?*)
    printf '%s' '{"reset":false,"cursor":0,"nextSeq":1,"hasMore":false,"changes":[{"seq":1,"kind":"PROFILE","contentId":"semteto","version":1,"contentHash":"h-st","changedAt":"2026-11-11T12:00:00Z"}]}' ;;
  */network/content/PROFILE/semteto/synced) printf '%s' '{"contentId":"semteto","status":"SYNCED"}' ;;
  */network/content/PROFILE/semteto*)
    printf '%s' '{"kind":"PROFILE","contentId":"semteto","version":1,"contentHash":"h-st","changed":true,"body":"{\\"username\\":\\"st\\"}"}'
    [[ "\$*" == *"-w"* ]] && printf '\n200' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NC")
assert_eq 'sem teto declarado o conteúdo é gravado' '{"username":"st"}' "$(cat "$NC/edge/PROFILE/semteto.json")"
assert_not_contains 'sem teto não há evicção' "$(cat "$TMP/curl-calls")" 'nao cabe no teto'
assert_not_contains 'sem teto não há queda de entrada' "$(cat "$TMP/curl-calls")" '"dropped":1'

# ------------------------------------------------- cenário 22: réplica para no teto em vez de pular item
# Réplica é catálogo, não cache: evictar item dela é apagar dado que o nó prometeu
# ter. No teto, a travessia para incompleta e o cursor NÃO avança sobre o item que
# não coube — retomar de onde parou é o único jeito de não pular agregado em silêncio.
NRT="$TMP/node-replica-teto"; rm -rf "$NRT"; mkdir -p "$NRT"; chmod 700 "$NRT"
cp "$NH/node.json" "$NRT/node.json"; cp "$NH/api-key" "$NRT/api-key"
cp "$NH/pinning-key" "$NRT/pinning-key"
CONFIG_REPLICA_TETO='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":9,"profiles":["NODE_READ_REPLICA"],"limits":{"cpuCores":1,"memoryMb":1024,"diskMb":1,"bandwidthMbps":10},"allowedTasks":["READ_QUERY"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 9 '["NODE_READ_REPLICA"]' 1 1024 1 10 '["READ_QUERY"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
# 1 MB de teto; um corpo de 1,5 MB não cabe sozinho.
HUGE=$(printf 'y%.0s' $(seq 1 1572864))
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_REPLICA_TETO' ;;
  */network/tasks/next)
    printf '%s' '{"tasks":[{"taskId":"tk_rt","type":"READ_QUERY","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"replica:teto","payload":"{\\"kind\\":\\"PROFILE\\"}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}' ;;
  */network/replica/PROFILE*)
    printf '%s' '{"kind":"PROFILE","items":["gigante"],"hasMore":false,"nextAfterAt":"2026-11-11T10:00:00Z","nextAfterId":"u9"}' ;;
  */network/content/PROFILE/gigante*)
    printf '%s' '{"kind":"PROFILE","contentId":"gigante","version":1,"contentHash":"h-g","changed":true,"body":"'$HUGE'"}'
    [[ "\$*" == *"-w"* ]] && printf '\n200' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NRT")
assert_eq 'réplica não grava item que passa do teto' '0' "$(find "$NRT/replica/PROFILE" -name 'gigante.json' 2>/dev/null | wc -l | tr -d ' ')"
assert_contains 'resultado declara disco cheio' "$(cat "$TMP/curl-calls")" '\"diskFull\":true'
assert_contains 'travessia conclui incompleta' "$(cat "$TMP/curl-calls")" '\"complete\":false'
assert_not_contains 'item que não coube não é confirmado como sincronizado' "$(cat "$TMP/curl-calls")" 'gigante/synced'

# ------------------------------------------------- cenário 23: a réplica abre espaço evictando CACHE, nunca a si mesma
# Sob pressão o que sai é borda: cache se recompõe da origem, réplica não — o nó
# prometeu aquele agregado. A entrada de réplica mais antiga (mtime 2020) tem de
# sobreviver justamente porque é a mais antiga; se a evicção a pegasse, teria
# escolhido o alvo errado.
NRC="$TMP/node-replica-cache"; rm -rf "$NRC"; mkdir -p "$NRC"; chmod 700 "$NRC"
cp "$NH/node.json" "$NRC/node.json"; cp "$NH/api-key" "$NRC/api-key"
cp "$NH/pinning-key" "$NRC/pinning-key"
CONFIG_RC='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":10,"profiles":["NODE_READ_REPLICA"],"limits":{"cpuCores":1,"memoryMb":1024,"diskMb":1,"bandwidthMbps":10},"allowedTasks":["READ_QUERY"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 10 '["NODE_READ_REPLICA"]' 1 1024 1 10 '["READ_QUERY"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
MED=$(printf 'z%.0s' $(seq 1 409600))
mkdir -p "$NRC/edge/PROFILE" "$NRC/replica/COMMUNITY"
printf '%s' "$MED" > "$NRC/edge/PROFILE/velho.json"; printf '7\n' > "$NRC/edge/PROFILE/velho.version"
printf '%s' "$MED" > "$NRC/replica/COMMUNITY/antigo.json"; printf '3\n' > "$NRC/replica/COMMUNITY/antigo.version"
touch -d '2026-03-01 00:00:00' "$NRC/edge/PROFILE/velho.json"
touch -d '2020-01-01 00:00:00' "$NRC/replica/COMMUNITY/antigo.json"
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_RC' ;;
  */network/tasks/next)
    printf '%s' '{"tasks":[{"taskId":"tk_rc","type":"READ_QUERY","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"replica:cache","payload":"{\\"kind\\":\\"PROFILE\\"}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}' ;;
  */network/replica/PROFILE*)
    printf '%s' '{"kind":"PROFILE","items":["novoreplica"],"hasMore":false,"nextAfterAt":"2026-11-11T10:00:00Z","nextAfterId":"u1"}' ;;
  */network/content/PROFILE/novoreplica/synced) printf '%s' '{"contentId":"novoreplica","status":"SYNCED"}' ;;
  */network/content/PROFILE/novoreplica*)
    printf '%s' '{"kind":"PROFILE","contentId":"novoreplica","version":1,"contentHash":"h-nr","changed":true,"body":"'$MED'"}'
    [[ "\$*" == -*w* ]] && printf '\n200' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NRC")
assert_eq 'réplica grava o item depois de abrir espaço no cache' '1' "$(find "$NRC/replica/PROFILE" -name 'novoreplica.json' 2>/dev/null | wc -l | tr -d ' ')"
assert_eq 'entrada de réplica antiga sobrevive (não é evictável)' '1' "$(find "$NRC/replica/COMMUNITY" -name 'antigo.json' | wc -l | tr -d ' ')"
assert_eq 'quem cede espaço é o cache de borda' '0' "$(find "$NRC/edge/PROFILE" -name 'velho.json' | wc -l | tr -d ' ')"
assert_contains 'a réplica confirma o que guardou' "$(cat "$TMP/curl-calls")" 'novoreplica/synced'

# ------------------------------------------------- cenário 24: banda declarada vira teto de taxa
# A banda que o participante cedeu (limits.bandwidthMbps assinado) chega ao curl como
# --limit-rate: cada transferência de corpo do nó respeita o teto. 8 Mbps = 1000 kB/s.
# O stub do curl registra o próprio argumento — a prova de comportamento de rede
# (bytes/s medidos com cronômetro) não cabe num teste determinístico, mas o argumento
# que o runtime passa é o contrato entre o limite declarado e a taxa efetiva.
NBW="$TMP/node-bw"; rm -rf "$NBW"; mkdir -p "$NBW"; chmod 700 "$NBW"
cp "$NH/node.json" "$NBW/node.json"; cp "$NH/api-key" "$NBW/api-key"
cp "$NH/pinning-key" "$NBW/pinning-key"
CONFIG_BW='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":13,"profiles":["NODE_READ_REPLICA"],"limits":{"cpuCores":1,"memoryMb":1024,"diskMb":20480,"bandwidthMbps":8},"allowedTasks":["READ_QUERY"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 13 '["NODE_READ_REPLICA"]' 1 1024 20480 8 '["READ_QUERY"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_BW' ;;
  */network/tasks/next) printf '%s' '{"tasks":[{"taskId":"tk_bw","type":"READ_QUERY","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"replica:bw","payload":"{\\"kind\\":\\"PROFILE\\"}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}' ;;
  */network/replica/PROFILE*) printf '%s' '{"kind":"PROFILE","items":["bwuser"],"hasMore":false,"nextAfterAt":"2026-11-11T10:00:00Z","nextAfterId":"u1"}' ;;
  */network/content/PROFILE/bwuser/synced) printf '%s' '{"contentId":"bwuser","status":"SYNCED"}' ;;
  */network/content/PROFILE/bwuser*)
    printf '%s' '{"kind":"PROFILE","contentId":"bwuser","version":1,"contentHash":"h-bw","changed":true,"body":"{\\"username\":\"bw\"}"}'
    [[ "\$*" == *"-w"* ]] && printf '\n200' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NBW")
assert_contains 'corpo da réplica baixa sob o teto declarado' "$(cat "$TMP/curl-calls")" 'content/PROFILE/bwuser'
assert_contains '8 Mbps declarados viram 1000 kB/s no curl' "$(cat "$TMP/curl-calls")" '--limit-rate 1000k'
assert_contains 'confirmação sai — o limite não bloqueia a sincronização' "$(cat "$TMP/curl-calls")" 'bwuser/synced'

# ------------------------------------------------- cenário 25: banda 0 = sem teto
# `0` é "não declarei restrição", não "zero de banda": quem não declarou transfere
# sem --limit-rate, como sempre — punir o não declarado inventaria limite que o
# participante nunca aceitou.
NCBW="$TMP/node-nobw"; rm -rf "$NCBW"; mkdir -p "$NCBW"; chmod 700 "$NCBW"
cp "$NH/node.json" "$NCBW/node.json"; cp "$NH/api-key" "$NCBW/api-key"
cp "$NH/pinning-key" "$NCBW/pinning-key"
CONFIG_NOBW='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":14,"profiles":["NODE_READ_REPLICA"],"limits":{"cpuCores":1,"memoryMb":1024,"diskMb":20480,"bandwidthMbps":0},"allowedTasks":["READ_QUERY"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 14 '["NODE_READ_REPLICA"]' 1 1024 20480 0 '["READ_QUERY"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_NOBW' ;;
  */network/tasks/next) printf '%s' '{"tasks":[{"taskId":"tk_nbw","type":"READ_QUERY","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"replica:nbw","payload":"{\\"kind\\":\\"PROFILE\\"}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}' ;;
  */network/replica/PROFILE*) printf '%s' '{"kind":"PROFILE","items":["nobw"],"hasMore":false,"nextAfterAt":"2026-11-11T10:00:00Z","nextAfterId":"u1"}' ;;
  */network/content/PROFILE/nobw/synced) printf '%s' '{"contentId":"nobw","status":"SYNCED"}' ;;
  */network/content/PROFILE/nobw*)
    printf '%s' '{"kind":"PROFILE","contentId":"nobw","version":1,"contentHash":"h-nb","changed":true,"body":"{\\"username\":\"nb\"}"}'
    [[ "\$*" == *"-w"* ]] && printf '\n200' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NCBW")
assert_contains 'nó sem banda declarada baixa sem --limit-rate' "$(cat "$TMP/curl-calls")" 'content/PROFILE/nobw'
assert_not_contains 'banda 0 não injeta limite' "$(cat "$TMP/curl-calls")" '--limit-rate'
assert_contains 'sincronização segue completa sem teto' "$(cat "$TMP/curl-calls")" 'nobw/synced'

# ------------------------------------------------- cenário 25b: banda por tipo de storage (formato 7)
# Brief §6: o participante dá a cada tipo de storage node um teto próprio. A lista assinada
# ["MEDIA=2"] vale MAIS que a banda geral (8 Mbps): o tipo reservou 2 para si, e aplicar os 8
# do nó seria ceder quatro vezes o que ele aceitou. 2 Mbps = 250 kB/s.
NKIND="$TMP/node-kind"; rm -rf "$NKIND"; mkdir -p "$NKIND"; chmod 700 "$NKIND"
cp "$NH/node.json" "$NKIND/node.json"; cp "$NH/api-key" "$NKIND/api-key"
cp "$NH/pinning-key" "$NKIND/pinning-key"
CONFIG_KIND='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":7,"ttlSeconds":300,"configVersion":15,"profiles":["NODE_READ_REPLICA"],"limits":{"cpuCores":1,"memoryMb":1024,"diskMb":20480,"bandwidthMbps":8,"storageBandwidth":["MEDIA=2"]},"allowedTasks":["READ_QUERY"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_kind_config 15 '["NODE_READ_REPLICA"]' '["READ_QUERY"]' '["MEDIA=2"]')"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_KIND' ;;
  */network/tasks/next) printf '%s' '{"tasks":[{"taskId":"tk_kind","type":"READ_QUERY","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"replica:kind","payload":"{\\"kind\\":\\"PROFILE\\"}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}' ;;
  */network/replica/PROFILE*) printf '%s' '{"kind":"PROFILE","items":["kinduser"],"hasMore":false,"nextAfterAt":"2026-11-11T10:00:00Z","nextAfterId":"u1"}' ;;
  */network/content/PROFILE/kinduser/synced) printf '%s' '{"contentId":"kinduser","status":"SYNCED"}' ;;
  */network/content/PROFILE/kinduser*)
    printf '%s' '{"kind":"PROFILE","contentId":"kinduser","version":1,"contentHash":"h-kd","changed":true,"body":"{\\"username\":\"nb\"}"}'
    [[ "\$*" == *"-w"* ]] && printf '\n200' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NKIND")
assert_contains 'formato 7 com banda por tipo é aceito' "$(cat "$TMP/curl-calls")" 'content/PROFILE/kinduser/synced'
assert_contains 'o teto do tipo vence a banda geral' "$(cat "$TMP/curl-calls")" '--limit-rate 250k'
assert_not_contains 'a banda geral de 8 Mbps não sobrescreve o tipo' "$(cat "$TMP/curl-calls")" '--limit-rate 1000k'

# A lista vai ASSINADA: trocar "MEDIA=2" por "MEDIA=100" depois de assinada tem de invalidar.
# Sem esta conferência, o runtime reconstruiria a linha sem a lista (formato <= 6) e a
# adulteração passaria — o participante cedia o que o intermediário quisesse.
TAMPERED_KIND="$(sign_kind_config 16 '["NODE_READ_REPLICA"]' '["READ_QUERY"]' '["MEDIA=2"]')"
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":7,"ttlSeconds":300,"configVersion":16,"profiles":["NODE_READ_REPLICA"],"limits":{"cpuCores":1,"memoryMb":1024,"diskMb":20480,"bandwidthMbps":8,"storageBandwidth":["MEDIA=100"]},"allowedTasks":["READ_QUERY"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"$TAMPERED_KIND","algorithm":"Ed25519","publicKey":"$CP_PUB"}' ;;
  *) printf 'CHAMADA-INESPERADA %s' "\$url" >> "$TMP/curl-calls" ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom)
assert_contains 'banda por tipo adulterada invalida a assinatura' "$out" 'assinatura da config não confere com o pino'
assert_not_contains 'config com banda por tipo adulterada não habilita execução' "$(cat "$TMP/curl-calls")" '/network/tasks/next'

# ------------------------------------------------- cenário 26: Control Plane fora dentro do TTL
# Doc 06 §6, primeira linha: "Control Plane fora por < TTL de config → nós continuam com a última
# config assinada". Antes do TTL não existia: bastava o GET da config falhar uma vez e o nó parava,
# mesmo com o heartbeat respondendo — um soluço de rede derrubava nó sadio.
# O nó primeiro verifica a config (com o Control Plane de pé) e depois o endpoint cai.
NTTL="$TMP/node-ttl"; rm -rf "$NTTL"; mkdir -p "$NTTL"; chmod 700 "$NTTL"
printf '%s\n' '{"nodeId":"nd_exec1","status":"ACTIVE"}' > "$NTTL/node.json"
printf 'enk_echoteste0123\n' > "$NTTL/api-key"; chmod 600 "$NTTL/api-key"
printf '%s' "$CP_PUB" > "$NTTL/pinning-key"; chmod 600 "$NTTL/pinning-key"
CONFIG_TTL_OK='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":30,"profiles":["NODE_WORKER"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":51200,"bandwidthMbps":100},"allowedTasks":["ASYNC_JOB"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 30 '["NODE_WORKER"]' 4 8192 51200 100 '["ASYNC_JOB"]' 2 300)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'

# Ciclo 1: Control Plane de pé. A config fica guardada com o instante da verificação.
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_TTL_OK' ;;
  */network/tasks/next) printf '%s' '{"tasks":[],"mode":"NORMAL","serverTime":"now"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
run_custom "$NTTL" >/dev/null
assert_eq 'config verificada fica guardada para a queda' '1' "$([[ -s "$NTTL/config.json" ]] && echo 1 || echo 0)"
assert_eq 'instante da verificação é gravado' '1' "$([[ -s "$NTTL/config-verified-at" ]] && echo 1 || echo 0)"

# Ciclo 2: o endpoint de config cai (curl sai != 0, sem HTTP de erro), o heartbeat continua.
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) exit 7 ;;
  */network/tasks/next) printf '%s' '{"tasks":[{"taskId":"tk_ttl","type":"ASYNC_JOB","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"idem-ttl","payload":"{}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NTTL")
assert_contains 'dentro do TTL o nó segue com a última config verificada' "$out" 'seguindo com a última config verificada'
assert_contains 'e continua trabalhando (não drenou)' "$out" 'DONE tk_ttl'

# ------------------------------------------------- cenário 27: Control Plane fora ALÉM do TTL
# Segunda linha da tabela do §6: "fora por > TTL → nós param de aceitar tarefa nova e drenam".
# O instante da verificação é recuado além do TTL: a config guardada perdeu validade e o nó não
# pode inventar permissão. Para de pedir tarefa — drenar é não pedir.
printf '%s\n' "$(( $(date +%s) - 400 ))" > "$NTTL/config-verified-at"
: > "$TMP/curl-calls"
out=$(run_custom "$NTTL")
assert_contains 'passado o TTL o nó drena e diz por quê' "$out" 'config vencida (TTL de 300s) — drenando'
assert_not_contains 'vencida a config, não há poll' "$(cat "$TMP/curl-calls")" '/network/tasks/next'

# ------------------------------------------------- cenário 28: TTL maior que o recuo continua valendo
# A fronteira é o número ASSINADO, não um padrão do runtime: a mesma config com ttl de 3600s e o
# mesmo recuo de 400s continua valendo. Sem isso, um TTL curto fixo no código faria o teste do
# cenário 27 passar sem o campo ser lido do documento.
CONFIG_TTL_LONGO='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":3600,"configVersion":31,"profiles":["NODE_WORKER"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":51200,"bandwidthMbps":100},"allowedTasks":["ASYNC_JOB"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 31 '["NODE_WORKER"]' 4 8192 51200 100 '["ASYNC_JOB"]' 2 3600)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
printf '%s' "$CONFIG_TTL_LONGO" > "$NTTL/config.json"
printf '%s\n' "$(( $(date +%s) - 400 ))" > "$NTTL/config-verified-at"
: > "$TMP/curl-calls"
out=$(run_custom "$NTTL")
assert_contains 'TTL de 3600s aceita um recuo de 400s' "$out" 'de 3600s'
assert_contains 'e o nó trabalha' "$out" 'DONE tk_ttl'

# ------------------------------------------------- cenário 29: recusa HTTP não é queda
# O Control Plane RESPONDEU que a config não vale mais (401/403/404 — revogação, chave inválida).
# Isso não é queda de rede: cair no cache aqui ressuscitaria a permissão que o Control Plane acabou
# de negar. O nó drena mesmo com cache fresco e dentro do TTL.
printf '%s' "$CONFIG_TTL_OK" > "$NTTL/config.json"
printf '%s\n' "$(date +%s)" > "$NTTL/config-verified-at"
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) exit 22 ;;
  */network/tasks/next) printf '%s' '{"tasks":[],"mode":"NORMAL","serverTime":"now"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NTTL")
assert_contains 'recusa HTTP vira drenagem, não cache' "$out" 'Control Plane recusou a config (HTTP de erro) — drenando'
assert_not_contains 'recusa HTTP não habilita poll' "$(cat "$TMP/curl-calls")" '/network/tasks/next'

# ------------------------------------------------- cenário 30: cache adulterado não é permissão
# O cache vive no mesmo volume da identidade. Um arquivo trocado ali dentro (ou um backup restaurado
# de outra máquina) não pode virar permissão: o nó reverifica a assinatura da config guardada contra
# o pino antes de usá-la. Aqui a permissão guardada foi trocada por MEDIA_TRANSCODE sem reassinar.
CONFIG_ADULTERADA="${CONFIG_TTL_OK/\[\"ASYNC_JOB\"\]/[\"MEDIA_TRANSCODE\"]}"
printf '%s' "$CONFIG_ADULTERADA" > "$NTTL/config.json"
printf '%s\n' "$(date +%s)" > "$NTTL/config-verified-at"
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) exit 7 ;;
  */network/tasks/next) printf '%s' '{"tasks":[],"mode":"NORMAL","serverTime":"now"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NTTL")
assert_contains 'config guardada que não confere mais é recusada' "$out" 'config guardada não confere mais com o pino — drenando'
assert_not_contains 'cache adulterado não habilita poll' "$(cat "$TMP/curl-calls")" '/network/tasks/next'

# ------------------------------------------------- cenário 31: sem cache, queda drena
# Nó que nunca verificou config com sucesso não tem o que reusar: a queda drena, como antes.
NNOCACHE="$TMP/node-sem-cache"; rm -rf "$NNOCACHE"; mkdir -p "$NNOCACHE"; chmod 700 "$NNOCACHE"
cp "$NH/node.json" "$NNOCACHE/node.json"; cp "$NH/api-key" "$NNOCACHE/api-key"
cp "$NH/pinning-key" "$NNOCACHE/pinning-key"
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) exit 7 ;;
  *) printf 'CHAMADA-INESPERADA %s' "\$url" >> "$TMP/curl-calls" ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NNOCACHE")
assert_contains 'sem cache a queda drena' "$out" 'nenhuma config verificada guardada — drenando'
assert_not_contains 'sem cache não há poll' "$(cat "$TMP/curl-calls")" '/network/tasks/next'

# ------------------------------------------------- cenário 32: chaos — relógio da máquina andou para trás
# Falha injetada: `date` devolve um instante ANTERIOR ao da verificação do cache. É o que acontece
# em VPS sem RTC (relógio volta ao boot), em máquina suspensa/retomada e em correção de NTP para
# trás — e o container não tem como saber a hora "certa", só a que o kernel diz.
#
# O resultado tem de ser previsível e conservador: a idade da config deixa de ser PROVÁVEL (não dá
# para afirmar que está dentro do TTL), e permissão que não se consegue provar válida não se usa.
# Antes deste cenário o nó seguia trabalhando com uma config possivelmente vencida, porque
# `agora - verificado_em` ficava negativo e negativo é menor que qualquer TTL: o TTL sumia.
REAL_DATE="$(command -v date)"
# O $TMP/date é SYMLINK para o binário real: é preciso desfazê-lo antes de escrever o stub,
# senão o redirecionamento tenta gravar por cima do /usr/bin/date.
rm -f "$TMP/date"
printf '#!/bin/bash\ncat "%s"\n' "$TMP/fake-now" > "$TMP/date"
chmod +x "$TMP/date"
# Cache VÁLIDO de novo: o cenário 30 deixou o adulterado, e aqui o que está sob teste é o relógio,
# não a assinatura — misturar as duas coisas faria o teste passar pelo motivo errado.
printf '%s' "$CONFIG_TTL_OK" > "$NTTL/config.json"
printf '%s\n' "$(date +%s)" > "$NTTL/config-verified-at"
printf '%s\n' "$(( $(date +%s) - 400 ))" > "$TMP/fake-now"
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) exit 7 ;;
  */network/tasks/next) printf '%s' '{"tasks":[{"taskId":"tk_clock","type":"ASYNC_JOB","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"idem-clock","payload":"{}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NTTL")
assert_contains 'relógio atrás da verificação: idade não provável — drena' "$out" 'relógio atrás do instante da verificação'
assert_not_contains 'relógio atrás não habilita poll' "$(cat "$TMP/curl-calls")" '/network/tasks/next'

# ------------------------------------------------- cenário 33: chaos — relógio saltou para frente
# O outro sentido do mesmo salto. Aqui a idade fica MAIOR que o TTL: o nó drena e diz que venceu.
# O par 32/33 fixa que a decisão é sobre a idade medida e nos dois sentidos — não sobre "relógio
# estranho" em geral (que faria o nó drenar para sempre e esconder a causa).
printf '%s\n' "$(date +%s)" > "$NTTL/config-verified-at"
printf '%s\n' "$(( $(date +%s) + 600 ))" > "$TMP/fake-now"
: > "$TMP/curl-calls"
out=$(run_custom "$NTTL")
assert_contains 'relógio à frente da verificação: config vencida' "$out" 'config vencida (TTL de 300s) — drenando'
assert_not_contains 'relógio à frente não habilita poll' "$(cat "$TMP/curl-calls")" '/network/tasks/next'

# Restaura o `date` real: os cenários seguintes (e o próprio harness) medem tempo de verdade.
rm -f "$TMP/date"; ln -s "$REAL_DATE" "$TMP/date"

# ------------------------------------------------- cenário 34: chaos — relógio torto não trava o nó sadio
# A falha injetada não pode virar um modo permanente: com o Control Plane de pé, o nó revalida a
# config no próprio ciclo e volta a trabalhar mesmo com o cache imprestável. Sem esta asserção, a
# correção do cenário 32 poderia "consertar" drenando para sempre.
printf '%s\n' "$(( $(date +%s) - 400 ))" > "$TMP/fake-now"
rm -f "$TMP/date"; printf '#!/bin/bash\ncat "%s"\n' "$TMP/fake-now" > "$TMP/date"; chmod +x "$TMP/date"
: > "$TMP/curl-calls"
cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$CONFIG_TTL_OK' ;;
  */network/tasks/next) printf '%s' '{"tasks":[{"taskId":"tk_relogio","type":"ASYNC_JOB","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"idem-relogio","payload":"{}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
chmod +x "$TMP/curl"
out=$(run_custom "$NTTL")
assert_contains 'com Control Plane de pé o nó revalida e trabalha' "$out" 'DONE tk_relogio'
assert_not_contains 'e não drena com a config fresca' "$out" 'config vencida'
rm -f "$TMP/date"; ln -s "$REAL_DATE" "$TMP/date"

# ------------------------------------------------- cenário 35: API_REQUEST chama a rota ASSINADA
# O destino da chamada NÃO vem do payload: vem da lista allowedRoutes que está na
# config ASSINADA (formato 4). O payload só diz o NOME da rota. Se o destino viesse do
# payload, um nó externo seria um SSRF para dentro da rede do participante.
NA="$TMP/node-api"; rm -rf "$NA"; mkdir -p "$NA"; chmod 700 "$NA"
cp "$NH/node.json" "$NA/node.json"; cp "$NH/api-key" "$NA/api-key"
cp "$NH/pinning-key" "$NA/pinning-key"
CONFIG_API='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":40,"profiles":["NODE_API"],"limits":{"cpuCores":1,"memoryMb":1024,"diskMb":1024,"bandwidthMbps":10},"allowedTasks":["API_REQUEST"],"allowedRoutes":["catalogo=https://catalogo.exemplo/api","acervo=https://acervo.exemplo/api"],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 40 '["NODE_API"]' 1 1024 1024 10 '["API_REQUEST"]' 2 300 '["acervo=https://acervo.exemplo/api","catalogo=https://catalogo.exemplo/api"]')"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
TASK_API='{"tasks":[{"taskId":"tk_api1","type":"API_REQUEST","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"api:1","payload":"{\"route\":\"catalogo\"}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}'

# Stub de curl que entende o executor de rota: a chamada de rota usa -o (corpo em
# arquivo) e -w %{http_code} (status na saída), então o mock precisa escrever no
# arquivo e imprimir o status — como o curl de verdade.
make_curl_api() {
  local config="$1" task_body="$2"
  cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
out=''
prev=''
for a in "\$@"; do
  if [[ "\$prev" == '-o' ]]; then out="\$a"; fi
  prev="\$a"
done
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$config' ;;
  */network/tasks/next) printf '%s' '$task_body' ;;
  https://catalogo.exemplo/api)
    [[ -n "\$out" ]] && printf '%s' 'CONTEUDO-DA-ROTA' > "\$out"
    printf '200' ;;
  https://api.exemplo/x\?ids=1,2)
    [[ -n "\$out" ]] && printf '%s' 'CONTEUDO-DA-BUSCA' > "\$out"
    printf '200' ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) printf 'CHAMADA-INESPERADA %s' "\$url" >> "$TMP/curl-calls"; exit 22 ;;
esac
MOCK
  chmod +x "$TMP/curl"
}
: > "$TMP/curl-calls"
make_curl_api "$CONFIG_API" "$TASK_API"
out=$(run_custom "$NA")
assert_contains 'a rota autorizada é chamada' "$(cat "$TMP/curl-calls")" 'https://catalogo.exemplo/api'
assert_contains 'o resultado declara o status da rota' "$(cat "$TMP/curl-calls")" '\"status\":200'
assert_contains 'o resultado declara o tamanho do corpo' "$(cat "$TMP/curl-calls")" '\"bytes\":16'
assert_contains 'o resultado declara o digest do corpo' "$(cat "$TMP/curl-calls")" '\"digest\":\"'
assert_not_contains 'o corpo da rota não volta no resultado' "$(cat "$TMP/curl-calls")" 'CONTEUDO-DA-ROTA'
assert_not_contains 'a credencial do nó não vai para o destino' "$(cat "$TMP/curl-calls")" 'X-Node-Key: enk_echoteste0123 https://catalogo'
assert_contains 'task concluída' "$out" 'rota catalogo status=200'

# ------------------------------------------------- cenário 36: rota fora da lista assinada é recusada
# O payload pede uma rota que ninguém autorizou. O nó NÃO tem para onde ir: destino fora
# da lista assinada não existe, e não há "se não achar, usa o que o payload mandou".
TASK_API_FORA='{"tasks":[{"taskId":"tk_api2","type":"API_REQUEST","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"api:2","payload":"{\"route\":\"interno\"}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}'
: > "$TMP/curl-calls"
make_curl_api "$CONFIG_API" "$TASK_API_FORA"
out=$(run_custom "$NA")
assert_contains 'rota fora da lista assinada falha com código próprio' "$(cat "$TMP/curl-calls")" 'API_ROUTE_NOT_ALLOWED'
assert_not_contains 'rota não autorizada não vira requisição' "$(cat "$TMP/curl-calls")" 'https://interno'
assert_not_contains 'rota não autorizada não toca o destino' "$(cat "$TMP/curl-calls")" 'https://catalogo.exemplo/api'

# ------------------------------------------------- cenário 37: URL no payload é ignorada
# O payload traz a URL junto. O nó resolve o NOME e ignora a URL: se a URL do payload
# valesse, o SSRF voltaria pela porta dos fundos.
TASK_API_URL='{"tasks":[{"taskId":"tk_api3","type":"API_REQUEST","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"api:3","payload":"{\"route\":\"catalogo\",\"url\":\"http://169.254.169.254/latest/meta-data/\"}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}'
: > "$TMP/curl-calls"
make_curl_api "$CONFIG_API" "$TASK_API_URL"
out=$(run_custom "$NA")
assert_not_contains 'a URL do payload é ignorada' "$(cat "$TMP/curl-calls")" '169.254.169.254'
assert_contains 'e a rota assinada é chamada' "$(cat "$TMP/curl-calls")" 'https://catalogo.exemplo/api'

# ------------------------------------------------- cenário 38: lista de rotas vazia recusa tudo
# Nó sem rota declarada: a config assinada traz a lista vazia, e a task é recusada
# sem nenhuma requisição. É o estado de todo nó que não recebeu rota.
CONFIG_API_SEM_ROTA='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":41,"profiles":["NODE_API"],"limits":{"cpuCores":1,"memoryMb":1024,"diskMb":1024,"bandwidthMbps":10},"allowedTasks":["API_REQUEST"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 41 '["NODE_API"]' 1 1024 1024 10 '["API_REQUEST"]' 2 300 '[]')"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
: > "$TMP/curl-calls"
make_curl_api "$CONFIG_API_SEM_ROTA" "$TASK_API"
out=$(run_custom "$NA")
assert_contains 'sem rota declarada a task é recusada' "$(cat "$TMP/curl-calls")" 'API_ROUTE_NOT_ALLOWED'
assert_not_contains 'sem rota declarada não há requisição nenhuma' "$(cat "$TMP/curl-calls")" 'https://catalogo.exemplo/api'

# ------------------------------------------------- cenário 39: rota adulterada invalida a assinatura
# A lista de rotas no corpo foi trocada DEPOIS de assinada: o destino agora é o de
# metadados da nuvem. A assinatura é a da lista ORIGINAL (é o que o Control Plane
# assinou), então a conferência da linha canônica do corpo tem de falhar — e a config
# inteira é recusada. O nó nem chega a resolver a rota, porque nem chegou a ter uma
# config confiável.
ROTA_ORIGINAL_SIG="$(sign_limits_config 40 '["NODE_API"]' 1 1024 1024 10 '["API_REQUEST"]' 2 300 '["acervo=https://acervo.exemplo/api","catalogo=https://catalogo.exemplo/api"]')"
CONFIG_API_ADULTERADA='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":40,"profiles":["NODE_API"],"limits":{"cpuCores":1,"memoryMb":1024,"diskMb":1024,"bandwidthMbps":10},"allowedTasks":["API_REQUEST"],"allowedRoutes":["catalogo=http://169.254.169.254/latest/meta-data/"],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$ROTA_ORIGINAL_SIG"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
: > "$TMP/curl-calls"
make_curl_api "$CONFIG_API_ADULTERADA" "$TASK_API"
out=$(run_custom "$NA")
assert_contains 'rota trocada depois de assinada invalida a assinatura' "$out" 'assinatura da config não confere com o pino'
assert_not_contains 'config com rota adulterada não habilita poll' "$(cat "$TMP/curl-calls")" '/network/tasks/next'
assert_not_contains 'e não chama o destino adulterado' "$(cat "$TMP/curl-calls")" '169.254.169.254'

# ------------------------------------------------- cenário 40: payload sem rota, e método proibido
# Payload sem "route" não tem o que resolver; método que escreve (POST) não é consulta
# de rota. Ambos recusam com código próprio, sem tocar a rede.
TASK_API_SEM_ROTA='{"tasks":[{"taskId":"tk_api4","type":"API_REQUEST","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"api:4","payload":"{}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}'
TASK_API_POST='{"tasks":[{"taskId":"tk_api5","type":"API_REQUEST","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"api:5","payload":"{\"route\":\"catalogo\",\"method\":\"POST\"}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}'
for task_body in "$TASK_API_SEM_ROTA" "$TASK_API_POST"; do
  : > "$TMP/curl-calls"
  make_curl_api "$CONFIG_API" "$task_body"
  out=$(run_custom "$NA")
  assert_contains 'payload inválido falha com código próprio' "$(cat "$TMP/curl-calls")" 'TASK_PAYLOAD_INVALID'
  assert_not_contains 'payload inválido não chama a rota' "$(cat "$TMP/curl-calls")" 'https://catalogo.exemplo/api'
done

# ------------------------------------------------- cenário 41: rota com vírgula na query
# A vírgula é caractere legítimo de URL: "https://api.exemplo/x?ids=1,2" é UM destino.
# Se a leitura da lista de rotas tratar a vírgula como separador, o nó chamaria
# "https://api.exemplo/x?ids=1" — um caminho que ninguém assinou — e a linha canônica
# reconstruída também não conferiria com a assinatura (a lista reordenada/cortada muda a
# linha). As duas metades são verificadas aqui: a chamada vai ao destino inteiro e a
# config é aceita.
ROTA_COMMA='["acervo=https://acervo.exemplo/api","busca=https://api.exemplo/x?ids=1,2"]'
CONFIG_API_COMMA='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":42,"profiles":["NODE_API"],"limits":{"cpuCores":1,"memoryMb":1024,"diskMb":1024,"bandwidthMbps":10},"allowedTasks":["API_REQUEST"],"allowedRoutes":["acervo=https://acervo.exemplo/api","busca=https://api.exemplo/x?ids=1,2"],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 42 '["NODE_API"]' 1 1024 1024 10 '["API_REQUEST"]' 2 300 "$ROTA_COMMA")"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
TASK_API_COMMA='{"tasks":[{"taskId":"tk_api6","type":"API_REQUEST","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"api:6","payload":"{\"route\":\"busca\"}","dataClass":"PUBLIC_DATA"}],"mode":"NORMAL","serverTime":"now"}'
: > "$TMP/curl-calls"
make_curl_api "$CONFIG_API_COMMA" "$TASK_API_COMMA"
out=$(run_custom "$NA")
assert_contains 'rota com vírgula na query é chamada com a query inteira' "$(cat "$TMP/curl-calls")" 'https://api.exemplo/x?ids=1,2'
assert_contains 'a config com rota de query-string é aceita (linha canônica confere)' "$out" 'rota busca status=200'
assert_not_contains 'e a config não é recusada por assinatura' "$out" 'assinatura da config não confere com o pino'

# ------------------------------------------------- cenário: OBJECT_PUT (replica do Storage)
# O Control Plane decide que o no guarda uma copia; o no PUXA o corpo, confere contra o
# medido pelo CP e confirma. Antes deste executor o `*)` respondia DONE com eco do
# idempotencyKey SEM BAIXAR NADA -- e o CP aceitava. Estes cenarios travam o caminho real.
OBJ_BODY='corpo-do-objeto-1234567890'
OBJ_SHA=$(printf '%s' "$OBJ_BODY" | sha256sum | cut -d' ' -f1)
OBJ_BYTES=${#OBJ_BODY}
OBJ_CONFIG='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":9,"profiles":["NODE_STORAGE"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":51200,"bandwidthMbps":100},"allowedTasks":["OBJECT_PUT"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 9 '["NODE_STORAGE"]' 4 8192 51200 100 '["OBJECT_PUT"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
OBJ_TASK='{"tasks":[{"taskId":"tk_obj1","type":"OBJECT_PUT","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"storage:sob_x:1","payload":"{\"objectId\":\"sob_x\",\"bucket\":\"fotos\",\"key\":\"a.jpg\",\"sha256\":\"'"$OBJ_SHA"'\",\"bytes\":'"$OBJ_BYTES"',\"replica\":1}","dataClass":"PUBLIC_MEDIA"}],"mode":"NORMAL","serverTime":"now"}'
OBJ_TASK_CORRUPT='{"tasks":[{"taskId":"tk_obj2","type":"OBJECT_PUT","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"storage:sob_y:1","payload":"{\"objectId\":\"sob_y\",\"bucket\":\"fotos\",\"key\":\"b.jpg\",\"sha256\":\"'$(printf 'a%.0s' $(seq 1 64))'\",\"bytes\":5,\"replica\":1}","dataClass":"PUBLIC_MEDIA"}],"mode":"NORMAL","serverTime":"now"}'

# curl do Storage: config assinada do cenario + corpo no GET + recibo no POST de confirmacao.
make_curl_storage() {
  cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
outfile=""
prev=""
for a in "\$@"; do
  [[ "\$prev" == "-o" ]] && outfile="\$a"
  prev="\$a"
done
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '${OBJ_CONFIG_ATUAL:-$OBJ_CONFIG}' ;;
  */network/tasks/next) printf '%s' '${TASK_NEXT_BODY:-$OBJ_TASK}' ;;
  */network/storage/objects/*/replica) printf '%s' '{"objectId":"sob_x","replica":1,"state":"OK"}' ;;
  */network/storage/objects/*) if [[ -n "\$outfile" ]]; then printf '%s' "$OBJ_BODY" > "\$outfile"; exit 0; fi; exit 22 ;;
  */network/tasks/*/result) printf '%s' '{"taskId":"x","status":"DONE","applied":true,"reason":"ok"}' ;;
  *) exit 22 ;;
esac
MOCK
  chmod +x "$TMP/curl"
}

# 1. caminho feliz: baixa, confere, confirma, DONE com o que o NO mediu.
TASK_NEXT_BODY="$OBJ_TASK" make_curl_storage
: > "$TMP/curl-calls"
out=$(CONTROL_PLANE_URL=https://cp.test NODE_HOME="$NH" PATH="$TMP" NODE_POLL_SECONDS=1 \
  /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo cycle)" 2>&1 || true)
assert_contains 'OBJECT_PUT executa de verdade (nao cai no eco)' "$out" 'DONE tk_obj1'
assert_contains 'o corpo e BAIXADO no Control Plane' "$(cat "$TMP/curl-calls")" '/network/storage/objects/sob_x'
assert_contains 'a replica e confirmada com o medido pelo no' "$(cat "$TMP/curl-calls")" '"sha256":"'"$OBJ_SHA"'"'
# No corpo do resultado o output vai como STRING JSON: o escape é o formato do contrato.
assert_contains 'o resultado leva o sha e os bytes medidos' "$(cat "$TMP/curl-calls")" "\\\"bytes\\\":$OBJ_BYTES,\\\"sha256\\\":\\\"$OBJ_SHA"
assert_not_contains 'a resposta e DONE sem o eco de ciclo de vida' "$out" '"output":"{\"echo\"'

# O corpo FICA no disco do no: antes o executor baixava, confirmava e apagava -- o catalogo
# dizia "copia OK aqui" e o arquivo nao existia em lugar nenhum.
assert_eq 'o corpo fica guardado no disco do no' "$OBJ_BODY" "$(cat "$NH/objects/sob_x.bin" 2>/dev/null || echo AUSENTE)"
assert_eq 'e nenhum temporario sobra no diretorio de corpos' '0' \
  "$(ls "$NH/objects" 2>/dev/null | grep -c '^object-put\.' || true)"
# O teto declarado mede o que o no de fato guarda: objects/ tem de entrar na conta. Sem isso o
# no dizia usar 2 MB enquanto guardava 40 GB de replica local.
conteudo=$(CONTROL_PLANE_URL=https://cp.test NODE_HOME="$NH" /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo content_bytes)" 2>/dev/null | tail -n 1)
assert_eq 'o tamanho guardado entra no estado de conteudo do no' "$OBJ_BYTES" "$conteudo"

# 2. corpo divergente: NAO confirma e NAO diz DONE.
TASK_NEXT_BODY="$OBJ_TASK_CORRUPT" make_curl_storage
: > "$TMP/curl-calls"
out=$(CONTROL_PLANE_URL=https://cp.test NODE_HOME="$NH" PATH="$TMP" NODE_POLL_SECONDS=1 \
  /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo cycle)" 2>&1 || true)
assert_contains 'corpo divergente falha com motivo proprio' "$out" 'STORAGE_REPLICA_MISMATCH'
assert_not_contains 'e nada e confirmado ao CP' "$(cat "$TMP/curl-calls")" '/replica'

# 3. teto de disco menor que o objeto: falha antes de confirmar.
# diskMb=0 é "sem teto declarado" no módulo (não é "zero bytes"): o cenário preciso usa um
# teto de 1MB, que o objeto de 26 bytes cabe -- então um objeto grande é o que força a falha.
# Aqui o teto é 1MB em bytes e o corpo é forçado a exceder: o objeto declarado tem bytes
# grandes no payload, mas o CORPO é o medido -- logo o caminho exercitado é o do medido.
OBJ_BIG=$(head -c 1100000 /dev/zero | tr '\0' 'a')
OBJ_BIG_SHA=$(printf '%s' "$OBJ_BIG" | sha256sum | cut -d' ' -f1)
OBJ_BIG_BYTES=${#OBJ_BIG}
OBJ_CONFIG_SMALL='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":10,"profiles":["NODE_STORAGE"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":1,"bandwidthMbps":100},"allowedTasks":["OBJECT_PUT"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 10 '["NODE_STORAGE"]' 4 8192 1 100 '["OBJECT_PUT"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
OBJ_TASK_BIG='{"tasks":[{"taskId":"tk_obj3","type":"OBJECT_PUT","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"storage:sob_z:1","payload":"{\"objectId\":\"sob_z\",\"bucket\":\"fotos\",\"key\":\"z.bin\",\"sha256\":\"'"$OBJ_BIG_SHA"'\",\"bytes\":'"$OBJ_BIG_BYTES"',\"replica\":1}","dataClass":"PUBLIC_MEDIA"}],"mode":"NORMAL","serverTime":"now"}'
OBJ_BODY="$OBJ_BIG"
TASK_NEXT_BODY="$OBJ_TASK_BIG" OBJ_CONFIG_ATUAL="$OBJ_CONFIG_SMALL" make_curl_storage
: > "$TMP/curl-calls"
out=$(CONTROL_PLANE_URL=https://cp.test NODE_HOME="$NH" PATH="$TMP" NODE_POLL_SECONDS=1 \
  /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo cycle)" 2>&1 || true)
# O no baixou e conferiu (sha bateu), mas o corpo nao cabe nos 1MB cedidos: recusa ANTES de
# confirmar. Confirmar e apagar depois seria prometer uma copia que o no nao tem.
assert_contains 'teto de disco menor que o objeto recusa antes de confirmar' "$out" 'STORAGE_OBJECT_TOO_LARGE'
assert_not_contains 'e nao confirma a copia' "$(cat "$TMP/curl-calls")" '/replica'
rm -f "$TMP"/object-put.*
# 3b. o teto e do CONJUNTO, nao de um objeto isolado (brief §7): dois corpos que cabem sozinhos
# no disco cedido, mas nao somados. Antes o no comparava so o tamanho do objeto com o teto -- dez
# replicas de 700KB passavam num disco cedido de 1MB, e o `content_bytes` (que ja contava objects/)
# mostrava o estouro no heartbeat sem ninguem recusar.
OBJ_MED=$(head -c 700000 /dev/zero | tr '\0' 'b')
OBJ_MED_SHA=$(printf '%s' "$OBJ_MED" | sha256sum | cut -d' ' -f1)
OBJ_MED_BYTES=${#OBJ_MED}
OBJ_CONFIG_1MB='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":11,"profiles":["NODE_STORAGE"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":1,"bandwidthMbps":100},"allowedTasks":["OBJECT_PUT"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 11 '["NODE_STORAGE"]' 4 8192 1 100 '["OBJECT_PUT"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
obj_med_task() {
  # gera a tarefa OBJECT_PUT para o corpo de 700KB; o id entra no objectId e na chave
  local id="$1"
  printf '{"tasks":[{"taskId":"tk_%s","type":"OBJECT_PUT","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"storage:%s:1","payload":"{\\"objectId\\":\\"%s\\",\\"bucket\\":\\"fotos\\",\\"key\\":\\"%s.bin\\",\\"sha256\\":\\"%s\\",\\"bytes\\":%s,\\"replica\\":1}","dataClass":"PUBLIC_MEDIA"}],"mode":"NORMAL","serverTime":"now"}' \
    "$id" "$id" "$id" "$id" "$OBJ_MED_SHA" "$OBJ_MED_BYTES"
}
rm -rf "$NH/objects"; mkdir -p "$NH/objects"
OBJ_BODY="$OBJ_MED"
TASK_NEXT_BODY="$(obj_med_task sob_med1)" OBJ_CONFIG_ATUAL="$OBJ_CONFIG_1MB" make_curl_storage
out=$(CONTROL_PLANE_URL=https://cp.test NODE_HOME="$NH" PATH="$TMP" NODE_POLL_SECONDS=1 \
  /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo cycle)" 2>&1 || true)
assert_contains 'primeiro corpo de 700KB cabe no disco de 1MB' "$out" 'DONE tk_sob_med1'
: > "$TMP/curl-calls"
TASK_NEXT_BODY="$(obj_med_task sob_med2)" OBJ_CONFIG_ATUAL="$OBJ_CONFIG_1MB" make_curl_storage
out=$(CONTROL_PLANE_URL=https://cp.test NODE_HOME="$NH" PATH="$TMP" NODE_POLL_SECONDS=1 \
  /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo cycle)" 2>&1 || true)
assert_contains 'segundo corpo que nao cabe SUMADO recusa com motivo proprio' "$out" 'STORAGE_NO_DISK_ROOM'
assert_not_contains 'e nao confirma a copia que nao cabe' "$(cat "$TMP/curl-calls")" '/replica'
guardado=$(CONTROL_PLANE_URL=https://cp.test NODE_HOME="$NH" /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo content_bytes)" 2>/dev/null | tail -n 1)
if (( guardado <= 1048576 )); then dentro=1; else dentro=0; fi
assert_eq 'o disco guardado continua dentro do teto cedido' 1 "$dentro"
rm -rf "$NH/objects"

# O cenario 3 trocou o corpo do mock pelo grande; de volta ao pequeno (sha/bytes do OBJ_TASK).
OBJ_BODY='corpo-do-objeto-1234567890'

# 4. teto de banda POR TRANSFERENCIA (brief §16): o rebalanceamento pede quanto ceder para este
# objeto e o no aplica o MENOR entre o pedido e a banda declarada (100 Mbps no cenario). Sem isso
# o `bandwidthLimitMbps` era gravado no CP e nunca chegava ao no, que aplicava so a banda declarada.
OBJ_TASK_LIMITE='{"tasks":[{"taskId":"tk_obj4","type":"OBJECT_PUT","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"storage:sob_w:1","payload":"{\"objectId\":\"sob_w\",\"bucket\":\"fotos\",\"key\":\"w.jpg\",\"sha256\":\"'"$OBJ_SHA"'\",\"bytes\":'"$OBJ_BYTES"',\"replica\":2,\"bandwidthLimitMbps\":8}","dataClass":"PUBLIC_MEDIA"}],"mode":"NORMAL","serverTime":"now"}'
TASK_NEXT_BODY="$OBJ_TASK_LIMITE" make_curl_storage
: > "$TMP/curl-calls"
out=$(CONTROL_PLANE_URL=https://cp.test NODE_HOME="$NH" PATH="$TMP" NODE_POLL_SECONDS=1 \
  /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo cycle)" 2>&1 || true)
assert_contains 'a transferencia com teto proprio baixa e conclui' "$out" 'DONE tk_obj4'
# 8 Mbps = 1000 kB/s; se o teto da transferencia fosse ignorado, valeria 100 Mbps = 12500k.
assert_contains 'o teto da transferencia vale no download do corpo' "$(cat "$TMP/curl-calls")" 'limit-rate 1000k'
assert_not_contains 'e nao fica o teto declarado do no' "$(cat "$TMP/curl-calls")" 'limit-rate 12500k'

# Teto da transferencia ACIMA do declarado: quem manda e o do no (menor dos dois).
OBJ_TASK_LIMITE_ALTO='{"tasks":[{"taskId":"tk_obj5","type":"OBJECT_PUT","attempt":1,"deadline":"2026-11-12T13:00:00Z","idempotencyKey":"storage:sob_v:1","payload":"{\"objectId\":\"sob_v\",\"bucket\":\"fotos\",\"key\":\"v.jpg\",\"sha256\":\"'"$OBJ_SHA"'\",\"bytes\":'"$OBJ_BYTES"',\"replica\":3,\"bandwidthLimitMbps\":900}","dataClass":"PUBLIC_MEDIA"}],"mode":"NORMAL","serverTime":"now"}'
TASK_NEXT_BODY="$OBJ_TASK_LIMITE_ALTO" make_curl_storage
: > "$TMP/curl-calls"
out=$(CONTROL_PLANE_URL=https://cp.test NODE_HOME="$NH" PATH="$TMP" NODE_POLL_SECONDS=1 \
  /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo cycle)" 2>&1 || true)
assert_contains 'teto da transferencia acima do declarado usa o do no' "$(cat "$TMP/curl-calls")" 'limit-rate 12500k'
assert_not_contains 'e nao passa do que o participante cedeu' "$(cat "$TMP/curl-calls")" 'limit-rate 112500k'
rm -f "$TMP"/object-put.*

# ------------------------------------------------- cenário: varredura do próprio disco (§5.8)
# O Control Plane só relê o disco da instalação em que roda. A cópia DESTE nó só o dono confere:
# o nó mede o que guardou e devolve; o CP decide (e só rebaixa a cópia que é dele).
SCRUB_CONFIG='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":11,"profiles":["NODE_STORAGE"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":51200,"bandwidthMbps":100},"allowedTasks":["OBJECT_PUT"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 11 '["NODE_STORAGE"]' 4 8192 51200 100 '["OBJECT_PUT"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
SCRUB_TASK_VAZIO='{"tasks":[],"mode":"NORMAL","serverTime":"now"}'

# curl da varredura: config assinada + fila vazia + recibo do relatorio.
make_curl_scrub() {
  cat > "$TMP/curl" <<MOCK
#!/bin/bash
printf '%s\n' "\$*" >> "$TMP/curl-calls"
url="\${@: -1}"
case "\$url" in
  */network/nodes/heartbeat) printf '%s' '$HEARTBEAT_OK' ;;
  */network/nodes/me/config) printf '%s' '$SCRUB_CONFIG' ;;
  */network/tasks/next) printf '%s' '$SCRUB_TASK_VAZIO' ;;
  */network/storage/scrub) printf '%s' '{"nodeId":"nd_exec1","stale":${SCRUB_STALE:-0}}' ;;
  *) exit 22 ;;
esac
MOCK
  chmod +x "$TMP/curl"
}

# O nó guarda um corpo e a varredura o entrega com o sha MEDIDO no disco.
mkdir -p "$NH/objects"
printf '%s' "$OBJ_BODY" > "$NH/objects/sob_ok.bin"
make_curl_scrub
: > "$TMP/curl-calls"
out=$(CONTROL_PLANE_URL=https://cp.test NODE_HOME="$NH" PATH="$TMP" NODE_POLL_SECONDS=1 \
  /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo cycle)" 2>&1 || true)
assert_contains 'a varredura entrega o que o no mediu' "$(cat "$TMP/curl-calls")" '/network/storage/scrub'
assert_contains 'o relatorio leva o sha do arquivo no disco' "$(cat "$TMP/curl-calls")" '"actualSha256":"'"$OBJ_SHA"'"'
assert_contains 'e o id do objeto, sem o sufixo .bin' "$(cat "$TMP/curl-calls")" '"objectId":"sob_ok"'

# Arquivo ILEGÍVEL não entra no relatório. Declarar divergência por um erro de I/O passageiro
# derrubaria uma cópia boa -- "não consegui ler" não é "leu e divergiu".
rm -f "$NH/objects/sob_ok.bin"
printf 'x' > "$NH/objects/sob_ilegivel.bin"
chmod 000 "$NH/objects/sob_ilegivel.bin" 2>/dev/null || true
: > "$TMP/curl-calls"
out=$(CONTROL_PLANE_URL=https://cp.test NODE_HOME="$NH" PATH="$TMP" NODE_POLL_SECONDS=1 \
  /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo cycle)" 2>&1 || true)
# Rodando como root o `chmod 000` não barra a leitura, e o arquivo entra com o sha real. O que o
# teste fixa é que a ausência de sha NUNCA vira entrada sem digest.
assert_not_contains 'arquivo ilegivel nunca entra sem digest' "$(cat "$TMP/curl-calls")" '"actualSha256":""'
chmod 644 "$NH/objects/sob_ilegivel.bin" 2>/dev/null || true
rm -f "$NH/objects/sob_ilegivel.bin"

# Nó que NÃO guarda objeto (sem OBJECT_PUT na config assinada) não relata nada: relatório vazio
# todo ciclo só faria volume no log do Control Plane.
printf '%s' "$OBJ_BODY" > "$NH/objects/sob_ok.bin"
SCRUB_CONFIG_SEM_STORAGE='{"nodeId":"nd_exec1","status":"ACTIVE","operable":true,"formatVersion":6,"ttlSeconds":300,"configVersion":12,"profiles":["NODE_EDGE"],"limits":{"cpuCores":4,"memoryMb":8192,"diskMb":51200,"bandwidthMbps":100},"allowedTasks":["EDGE_CACHE"],"allowedRoutes":[],"region":"sudeste","country":"BR","issuedAt":"2026-11-12T12:00:00Z","term":2,"signed":true,"signature":"'"$(sign_limits_config 12 '["NODE_EDGE"]' 4 8192 51200 100 '["EDGE_CACHE"]' 2)"'","algorithm":"Ed25519","publicKey":"'"$CP_PUB"'"}'
SCRUB_CONFIG="$SCRUB_CONFIG_SEM_STORAGE" make_curl_scrub
: > "$TMP/curl-calls"
out=$(CONTROL_PLANE_URL=https://cp.test NODE_HOME="$NH" PATH="$TMP" NODE_POLL_SECONDS=1 \
  /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo cycle)" 2>&1 || true)
assert_not_contains 'no sem OBJECT_PUT nao manda relatorio' "$(cat "$TMP/curl-calls")" '/network/storage/scrub'

# ------------------------------------------------- cenário: IOPS e latência de disco (§8.2)
# O runtime mede o I/O como DELTA do `/proc/diskstats` entre dois ciclos, com o referencial no
# arquivo de estado do nó (o ciclo é um processo por volta) e o denominador no relógio da medida
# anterior (nanossegundos, porque a resolução de tempo de arquivo varia com o sistema de arquivos).
# A leitura é do arquivo apontado por `DISKSTATS_FILE` — o harness serve contadores conhecidos.
# O que se prova, sobre o corpo real do heartbeat:
#   1. o PRIMEIRO ciclo não manda IOPS nem latência — sem anterior não há intervalo, e 0 afirmaria
#      um disco parado que ninguém mediu;
#   2. o segundo ciclo calcula: IOPS = operações do intervalo / segundos e latência = ms / operação,
#      com partição (`sda1`), loop e `dm` fora da conta. O denominador é o intervalo REAL entre as
#      duas medições, então a prova do IOPS é a fórmula sobre o número que o nó mandou; a latência
#      tem valor EXATO (operações e ms fixos, sem depender do relógio);
#   3. contador que RETROCEDEU (disco trocado) não vira taxa, e o referencial avança mesmo assim;
#   4. intervalo sem operação concluída: IOPS 0.00 (é medida) e latência ausente (não há por onde
#      dividir).
IOPS_HOME="$TMP/node-home-disco"
mkdir -p "$IOPS_HOME"
cp "$NH/node.json" "$NH/api-key" "$IOPS_HOME/"

# Formato do kernel: MAJOR MINOR NOME leituras MERGES SETORES ms_leitura escritas MERGES SETORES
# ms_escrita ... As colunas 4 (leituras), 7 (ms lendo), 8 (escritas) e 11 (ms escrevendo) são as que
# a medição usa. As colunas 6 e 10 são SETORES, não tempo — trocá-las por 7 e 11 daria latência 0.
diskstats() {
  cat > "$TMP/diskstats"
  DISKSTATS="$TMP/diskstats"
}

run_io_cycle() {
  # run_io_cycle <home> <segundos desde a medida anterior>: roda UM ciclo com o diskstats atual.
  # A idade é forjada no arquivo de estado (nanossegundos contadores).
  local home="$1" ago_secs="${2:-}"
  if [[ -n "$ago_secs" ]]; then
    printf '%s %s\n' "$(( $(date +%s%N) - ago_secs * 1000000000 ))" "$(cut -d' ' -f2- "$home/disk-prev")" \
      > "$home/disk-prev"
  fi
  : > "$TMP/curl-calls"
  CONTROL_PLANE_URL=https://cp.test NODE_HOME="$home" PATH="$TMP" NODE_POLL_SECONDS=1 \
    DISKSTATS_FILE="$TMP/diskstats" \
    /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo cycle)" 2>&1 || true
}

# 1º ciclo: só grava o referencial. `sda1` (partição) e `loop0` não contam.
DISKSTATS=""
diskstats <<'DS'
   8       0 sda 100 0 0 0 0 0 0 0 0 0 0
   8       1 sda1 90 0 0 0 0 0 0 0 0 0 0
   7       0 loop0 5 0 0 0 0 0 0 0 0 0 0
DS
run_io_cycle "$IOPS_HOME"
hb1=$(/bin/grep 'network/nodes/heartbeat' "$TMP/curl-calls" | head -n 1)
assert_not_contains 'primeiro ciclo nao manda IOPS (sem intervalo)' "$hb1" '"diskIops":'
assert_not_contains 'primeiro ciclo nao manda latencia (sem intervalo)' "$hb1" '"diskLatencyMs":'
assert_contains 'primeiro ciclo grava o referencial do disco' \
  "$(cat "$IOPS_HOME/disk-prev" 2>/dev/null)" ' 100 0 0'

# 2º ciclo, 5 s depois: sda faz 400 leituras (500 ms lendo) e o nvme faz 200 escritas (1000 ms
# escrevendo). A partição e o loop mudam MUITO e não entram em nada.
DISKSTATS=""
diskstats <<'DS'
   8       0 sda 400 0 0 500 0 0 0 0 0 0 0
   8       1 sda1 999 0 0 999 0 0 0 999 0 0 0
 259       0 nvme0n1 0 0 0 0 200 0 0 1000 0 0 0
   7       0 loop0 777 0 0 777 0 0 0 777 0 0 0
DS
run_io_cycle "$IOPS_HOME" 5
hb2=$(/bin/grep 'network/nodes/heartbeat' "$TMP/curl-calls" | head -n 1)
# O intervalo real entre as duas medições é ~5 s, nunca menos: IOPS = 500 / segundos ≤ 100, e 100
# só num intervalo instantâneo. O que se prova é a conta sobre o número que o nó mandou.
iops2=$(printf '%s' "$hb2" | /bin/grep -o '"diskIops":[0-9.]*' | /bin/grep -o '[0-9.]*$')
assert_eq 'segundo ciclo manda IOPS do intervalo (500 ops / 5 s)' 'sim' \
  "$(awk -v v="${iops2:-}" 'BEGIN { print (v != "" && v > 99 && v <= 100) ? "sim" : "nao" }')"
assert_contains 'segundo ciclo manda a latencia por operacao' "$hb2" '"diskLatencyMs":3.00'
assert_contains 'segundo ciclo grava o referencial do disco' \
  "$(cat "$IOPS_HOME/disk-prev" 2>/dev/null)" ' 400 200 1500'

# 3º ciclo com o contador RETROCEDENDO (disco trocado): nenhuma taxa inventada.
DISKSTATS=""
diskstats <<'DS'
   8       0 sda 50 0 0 10 0 0 0 0 0 0 0
 259       0 nvme0n1 0 0 0 0 10 0 0 10 0 0 0
DS
run_io_cycle "$IOPS_HOME" 5
hb3=$(/bin/grep 'network/nodes/heartbeat' "$TMP/curl-calls" | head -n 1)
assert_not_contains 'contador que retrocedeu nao vira IOPS' "$hb3" '"diskIops":'
assert_not_contains 'contador que retrocedeu nao vira latencia' "$hb3" '"diskLatencyMs":'
# O referencial passa a ser o de agora mesmo assim: sem isso o nó ficaria sem I/O até reiniciar.
assert_contains 'referencial assume o contador novo depois do retrocesso' \
  "$(cat "$IOPS_HOME/disk-prev" 2>/dev/null)" ' 50 10 20'

# 4º ciclo: intervalo SEM operação concluída. IOPS é 0.00 — é medida, não ausência — e a latência
# NÃO vai: não há operação por onde dividir.
run_io_cycle "$IOPS_HOME" 4
hb4=$(/bin/grep 'network/nodes/heartbeat' "$TMP/curl-calls" | head -n 1)
assert_contains 'intervalo sem operacao mede IOPS zero' "$hb4" '"diskIops":0.0'
assert_not_contains 'sem operacao no intervalo, latencia fica ausente' "$hb4" '"diskLatencyMs":'

# ------------------------------------------------ cenário: temperatura do nó (§8.2)
# O runtime lê `THERMAL_HWMON_DIR/hwmon*/temp*_input` e `THERMAL_ZONE_DIR/thermal_zone*/temp` — os
# mesmos caminhos do `/sys` do kernel, apontáveis no harness — e manda a MAIOR leitura válida:
# máquina com CPU, GPU e NVMe tem três temperaturas, e a que decide risco de limiar é a maior.
# O que se prova, sobre o corpo real do heartbeat:
#   1. sem sensor (máquina virtual, container sem o `/sys` do host) o campo NÃO vai — 0 °C seria
#      uma medida que ninguém fez;
#   2. com várias fontes, vai a maior, em graus, e a leitura fora da faixa física é descartada
#      (sensor quebrado devolve lixo, e lixo viraria alarme);
#   3. zona térmica ACPI conta quando o hwmon não tem nada.
TEMP_HOME="$TMP/node-home-temp"
mkdir -p "$TEMP_HOME" "$TMP/hwmon-vazio" "$TMP/thermal-vazio"
cp "$NH/node.json" "$NH/api-key" "$TEMP_HOME/"
: > "$TMP/curl-calls"

run_temp_cycle() {
  # run_temp_cycle <home> <dir hwmon> <dir thermal>: roda UM ciclo só com os sensores indicados.
  CONTROL_PLANE_URL=https://cp.test NODE_HOME="$1" PATH="$TMP" NODE_POLL_SECONDS=1 \
    THERMAL_HWMON_DIR="$2" THERMAL_ZONE_DIR="$3" \
    /bin/bash -c "$(sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'; echo cycle)" 2>&1 || true
}

run_temp_cycle "$TEMP_HOME" "$TMP/hwmon-vazio" "$TMP/thermal-vazio"
hb_sem=$(/bin/grep 'network/nodes/heartbeat' "$TMP/curl-calls" | head -n 1)
assert_not_contains 'sem sensor de temperatura o campo nao vai' "$hb_sem" '"temperatureC":'

# Três fontes como numa máquina real: NVMe em 37,85 °C, GPU em 38,00 e CPU em 39,62 — e um quarto
# sensor em 125 °C, acima da faixa de OPERAÇÃO (é sensor de ponto de critério, não temperatura
# corrente). A leitura da CPU é a que vale: 39,6 °C, COM a casa decimal — o kernel publica milésimos
# e a divisão inteira do shell truncava 39625 para 39 antes de o Control Plane ver.
mkdir -p "$TMP/hwmon"/hwmon{0,1,2,3} "$TMP/thermal-vazio2"
printf '38850\n' > "$TMP/hwmon/hwmon0/temp1_input"
printf '38000\n' > "$TMP/hwmon/hwmon1/temp1_input"
printf '39625\n' > "$TMP/hwmon/hwmon2/temp1_input"
printf '125000\n' > "$TMP/hwmon/hwmon3/temp1_input"
: > "$TMP/curl-calls"
run_temp_cycle "$TEMP_HOME" "$TMP/hwmon" "$TMP/thermal-vazio2"
hb_temp=$(/bin/grep 'network/nodes/heartbeat' "$TMP/curl-calls" | head -n 1)
assert_contains 'varias fontes: vai a maior temperatura, com a casa decimal' "$hb_temp" '"temperatureC":39.6'
assert_not_contains 'leitura acima da faixa de operacao e descartada' "$hb_temp" '"temperatureC":125'
assert_not_contains 'e nao da 38,0 da GPU' "$hb_temp" '"temperatureC":38.0'
assert_not_contains 'nem 37,9 do NVMe' "$hb_temp" '"temperatureC":37.8'

# Zona térmica ACPI sozinha: é fonte válida quando o hwmon não tem nada.
mkdir -p "$TMP/thermal"/thermal_zone0 "$TMP/hwmon-vazio2"
printf '52000\n' > "$TMP/thermal/thermal_zone0/temp"
: > "$TMP/curl-calls"
run_temp_cycle "$TEMP_HOME" "$TMP/hwmon-vazio2" "$TMP/thermal"
hb_zone=$(/bin/grep 'network/nodes/heartbeat' "$TMP/curl-calls" | head -n 1)
assert_contains 'zona termica ACPI conta como fonte' "$hb_zone" '"temperatureC":52'

# ------------------------------------- atualizacao do runtime: e do HOST, nao do container
# O slot de reserva nao se atualizava sozinho: saia release, o master recebia deploy, e a reserva
# ficava na versao antiga -- justamente ela que assume quando o master cai. A correcao vive no
# host (node-auto-update.sh + bootstrap --update, provados em node-runtime-test.sh); o runtime do
# no NAO tem parte nisso: ele nao tem docker nem pode trocar a si mesmo. Esta secao fixa a
# fronteira -- um `maybe_self_update` no container seria um segundo caminho com regras proprias.
runtime_prelude() {
  sed -n '1,/^while true; do$/p' "$NODE_DIR/node-runtime.sh" | sed '/^while true; do$/d'
}
HEARTBEAT_TARGET='{"nodeId":"nd_exec1","status":"ACTIVE","profiles":["NODE_WORKER"],"serverTime":"now","mode":"NORMAL","acceptTasks":true,"targetRuntimeVersion":"qa@abcdef12"}'
: > "$TMP/curl-calls"
make_curl
out=$(HEARTBEAT_OK="$HEARTBEAT_TARGET" CONTROL_PLANE_URL=https://cp.test NODE_HOME="$NH" PATH="$TMP" \
  RUNTIME_VERSION='qa@11111111' NODE_POLL_SECONDS=1 \
  /bin/bash -c "$(runtime_prelude; echo cycle)" 2>&1 || true)
assert_not_contains 'heartbeat com alvo nao faz o container escrever pedido de atualizacao' \
  "$(ls "$NH" 2>/dev/null)" 'update-requested'
assert_contains 'o heartbeat continua sendo a unica saida' "$(cat "$TMP/curl-calls")" 'X-Node-Id: nd_exec1'
assert_not_contains 'nenhuma chamada de atualizacao sai do runtime' "$(cat "$TMP/curl-calls")" 'bootstrap'

printf '\nTodos os cenarios passaram (%d assercoes).\n' "$PASS"
