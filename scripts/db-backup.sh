#!/usr/bin/env bash
set -euo pipefail

# Backup do banco em duas camadas:
#   1. lógica  — db-dump-completo.sh (gzip + sha256): portável, sobe em qualquer servidor MariaDB,
#                em qualquer versão e em qualquer nuvem, sem depender do formato físico dos arquivos;
#   2. física  — `mariadb-backup` ao vivo (sem parar o banco), que restaura em minutos e é o que
#                volta primeiro no socorro.
#
# Uso (do lado do servidor de banco):
#   MARIADB_USER=... MARIADB_PASSWORD=... MARIADB_DATABASE=... scripts/db-backup.sh
#   scripts/db-backup.sh --help
#
# Saída em $BACKUP_DIR (padrão /var/backups/enois), fora do repositório:
#   <data>/logico/<banco>-<hora>.sql.gz (+ .sha256)
#   <data>/fisico/  (mariadb-backup já com --prepare aplicado)
#   <data>/MANIFESTO-<hora>
# Cada camada confere o espaço livre ANTES de escrever; backup pela metade não serve.

if [ "${1:-}" = "--help" ] || [ "${1:-}" = "-h" ]; then
  echo "Backup lógico + físico do banco, rodando do lado do servidor."
  echo "Agendamento: db-backup-agendado.sh (systemd timer) ou o workflow 'Banco: backup'."
  echo ""
  echo "Variaveis:"
  echo "  MARIADB_HOST         (default: 127.0.0.1)"
  echo "  MARIADB_PORT         (default: 3306)"
  echo "  MARIADB_USER         (obrigatória; precisa de BACKUP_ADMIN para a camada física)"
  echo "  MARIADB_PASSWORD     (obrigatória)"
  echo "  MARIADB_DATABASE     (obrigatória)"
  echo "  BACKUP_DIR           (default: /var/backups/enois)"
  echo "  BACKUP_RETENCAO_DIAS (default: 14; apaga só diretórios <data> mais velhos)"
  echo "  BACKUP_FISICO        (default: auto; '0' desliga só a camada física)"
  exit 0
fi

DIR_SCRIPT=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
HOST="${MARIADB_HOST:-127.0.0.1}"
PORT="${MARIADB_PORT:-3306}"
DB="${MARIADB_DATABASE:?defina MARIADB_DATABASE}"
BACKUP_DIR="${BACKUP_DIR:-/var/backups/enois}"
RETENCAO="${BACKUP_RETENCAO_DIAS:-14}"
FISICO="${BACKUP_FISICO:-auto}"
AGORA=$(date -u +%Y-%m-%dT%H-%M-%SZ)
DIA=$(date -u +%Y-%m-%d)
DESTINO="$BACKUP_DIR/$DIA"
mkdir -p "$DESTINO/logico"

# Senha só em arquivo 0600 (nunca na linha de comando, nunca em log).
OPTS=$(mktemp)
trap 'rm -f "$OPTS"' EXIT
chmod 600 "$OPTS"
SENHA=${MARIADB_PASSWORD:?defina MARIADB_PASSWORD}
printf '[client]\nhost=%s\nport=%s\nuser=%s\npassword="%s"\n' \
  "$HOST" "$PORT" "${MARIADB_USER:?defina MARIADB_USER}" "${SENHA//\"/\\\"}" > "$OPTS"
CLI=(mariadb --defaults-extra-file="$OPTS" --batch --skip-column-names)

# Espaço: lógica ~= tamanho comprimido do banco, física ~= datadir, mais folga fixa.
TAM_BANCO=$("${CLI[@]}" -e "SELECT IFNULL(SUM(data_length + index_length), 0) FROM information_schema.TABLES WHERE TABLE_SCHEMA = '$DB';")
TAM_DATADIR=$(du -sb /var/lib/mysql 2>/dev/null | cut -f1 || echo 0)
NECESSARIO=$(( TAM_BANCO + TAM_DATADIR + 512 * 1024 * 1024 ))
LIVRE=$(df --output=avail -B1 "$BACKUP_DIR" | tail -1 | tr -d ' ')
if [ "${LIVRE:-0}" -lt "$NECESSARIO" ]; then
  echo "ERRO: disco insuficiente em $BACKUP_DIR: livre $((LIVRE/1024/1024)) MB, necessário ~$((NECESSARIO/1024/1024)) MB." >&2
  exit 1
fi

MANIFESTO="$DESTINO/MANIFESTO-$AGORA"
{
  echo "banco=$DB"
  echo "gerado_em=$AGORA"
  echo "host=$HOST:$PORT"
  echo "mariadb_server=$("${CLI[@]}" -e 'SELECT VERSION();' | head -1)"
  echo "mariadb_dump=$(mariadb-dump --version 2>/dev/null | head -1)"
} > "$MANIFESTO"

# 1) Lógica — o próprio script só publica o arquivo se o dump inteiro terminar.
LOGICO="$DESTINO/logico/$DB-$AGORA.sql.gz"
MARIADB_HOST="$HOST" MARIADB_PORT="$PORT" MARIADB_USER="$MARIADB_USER" MARIADB_PASSWORD="$SENHA" MARIADB_DATABASE="$DB" \
  "$DIR_SCRIPT/db-dump-completo.sh" "$LOGICO"
echo "logico_sha256=$(sha256sum "$LOGICO" | cut -d' ' -f1)" >> "$MANIFESTO"

# 2) Física — mariadb-backup ao vivo, depois --prepare numa cópia (o diretório cru fica intacto
#    para um segundo prepare, que é o que a restauração incremental usa).
if [ "$FISICO" != "0" ] && command -v mariadb-backup >/dev/null 2>&1; then
  ESTAGIO="$DESTINO/fisico"
  rm -rf "$ESTAGIO"
  if mariadb-backup --defaults-extra-file="$OPTS" --backup --target-dir="$ESTAGIO" 2> "$ESTAGIO.erro"; then
    LSN=$(awk -F= '/^to_lsn/ {print $2; exit}' "$ESTAGIO/xtrabackup_checkpoints")
    mariadb-backup --defaults-extra-file="$OPTS" --prepare --target-dir="$ESTAGIO"
    echo "fisico_ok=true" >> "$MANIFESTO"
    echo "fisico_lsn=$LSN" >> "$MANIFESTO"
    echo "fisico_sha256=$(cd "$ESTAGIO" && find . -type f -print0 | sort -z | xargs -0 sha256sum | sha256sum | cut -d' ' -f1)" >> "$MANIFESTO"
    rm -f "$ESTAGIO.erro"
  else
    echo "fisico_ok=false" >> "$MANIFESTO"
    echo "fisico_motivo=$(head -c 300 "$ESTAGIO.erro" | tr '\n' ' ')" >> "$MANIFESTO"
    echo "::warning::camada física falhou; o backup lógico desta rodada segue válido" >&2
  fi
else
  echo "fisico_ok=false" >> "$MANIFESTO"
  echo "fisico_motivo=sem mariadb-backup instalado ou desligado" >> "$MANIFESTO"
fi

# 3) O lógico abre e termina onde deve: sem isso, o backup não conta.
if gzip -t "$LOGICO" \
   && gunzip -c "$LOGICO" | head -n 3 | grep -q 'Dump completo de' \
   && gunzip -c "$LOGICO" | tail -n 20 | grep -q 'SET FOREIGN_KEY_CHECKS=1'; then
  echo "logico_verificado=true" >> "$MANIFESTO"
else
  echo "logico_verificado=false" >> "$MANIFESTO"
  echo "ERRO: o dump lógico não abre ou está truncado." >&2
  exit 1
fi

chmod 600 "$MANIFESTO" "$LOGICO" "$LOGICO".sha256
echo "==> Backup de $DB em $DESTINO"
cat "$MANIFESTO"

# 4) Retenção por diretório de data; só apaga o que passou da janela.
find "$BACKUP_DIR" -mindepth 1 -maxdepth 1 -type d -name '20??-??-??' -mtime +"$RETENCAO" -print -exec rm -rf {} + 2>/dev/null || true
