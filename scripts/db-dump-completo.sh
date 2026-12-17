#!/usr/bin/env bash
set -euo pipefail

# Dump completo de um banco MariaDB em arquivo único, pronto para subir em outro servidor.
#
# Uso:
#   MARIADB_HOST=... MARIADB_USER=... MARIADB_PASSWORD=... MARIADB_DATABASE=... \
#     scripts/db-dump-completo.sh dumps/backup.sql.gz
#   scripts/db-dump-completo.sh --help
#
# Diferente do db-export.sh: leva eventos, a lista de tabelas com o número de linhas de cada uma
# (para conferir a importação) e o histórico do Flyway. Os GRANTs não vão no dump de propósito: o
# usuário da aplicação não lê mysql.*, e quem restaura concede (docs/RUNBOOK-MIGRACAO-NUVEM.md).
# Se o dump falhar no meio, o arquivo de saída NÃO é gerado.
#
# O dump tem dados pessoais: nunca no git, nunca em issue, nunca em log.

if [ "${1:-}" = "--help" ] || [ "${1:-}" = "-h" ]; then
  echo "Dump completo (tabelas + eventos + manifesto de linhas + Flyway) em um .sql ou .sql.gz."
  echo ""
  echo "Uso: $0 saida.sql | $0 saida.sql.gz | $0 - (stdout)"
  echo ""
  echo "Variaveis de ambiente:"
  echo "  MARIADB_HOST       (default: 127.0.0.1)"
  echo "  MARIADB_PORT       (default: 3306)"
  echo "  MARIADB_USER       (obrigatoria; SELECT, LOCK TABLES, SHOW VIEW, TRIGGER, EVENT)"
  echo "  MARIADB_PASSWORD   (obrigatoria; nunca vai na linha de comando)"
  echo "  MARIADB_DATABASE   (obrigatoria)"
  exit 0
fi

SAIDA="${1:-}"
if [ -z "$SAIDA" ]; then
  echo "ERRO: informe o arquivo de saída ($0 --help)" >&2
  exit 1
fi
case "$SAIDA" in
  -|*.sql) COMPRIME="cat" ;;
  *.sql.gz) COMPRIME="gzip -c" ;;
  *) echo "ERRO: a saída precisa terminar em .sql ou .sql.gz (você passou '$SAIDA')" >&2; exit 1 ;;
esac

HOST="${MARIADB_HOST:-127.0.0.1}"
PORT="${MARIADB_PORT:-3306}"
USER="${MARIADB_USER:?defina MARIADB_USER}"
PASS="${MARIADB_PASSWORD:?defina MARIADB_PASSWORD}"
DB="${MARIADB_DATABASE:?defina MARIADB_DATABASE}"

DUMPER=$(command -v mariadb-dump || command -v mysqldump || echo "")
CLIENTE=$(command -v mariadb || command -v mysql || echo "")
if [ -z "$DUMPER" ] || [ -z "$CLIENTE" ]; then
  echo "ERRO: instale o cliente do MariaDB (mariadb-dump e mariadb)" >&2
  exit 1
fi

# A senha vai num arquivo de opções 0600 (não aparece em `ps`), apagado na saída.
OPTS_FILE=$(mktemp)
TRABALHO=$(mktemp)
trap 'rm -f "$OPTS_FILE" "$TRABALHO" "$TRABALHO.tmp"' EXIT
chmod 600 "$OPTS_FILE"
ESCAPED_PASS=${PASS//\\/\\\\}
printf '[client]\npassword="%s"\n' "${ESCAPED_PASS//\"/\\\"}" > "$OPTS_FILE"
CLI=("$CLIENTE" --defaults-extra-file="$OPTS_FILE" --host="$HOST" --port="$PORT" --user="$USER" --batch --skip-column-names)

mapfile -t TABELAS < <("${CLI[@]}" -e "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = '$DB' AND TABLE_TYPE = 'BASE TABLE' ORDER BY TABLE_NAME;")
if [ "${#TABELAS[@]}" -eq 0 ]; then
  echo "ERRO: o banco '$DB' não tem tabelas (ou o usuário não tem SELECT)." >&2
  exit 1
fi

# Primeira parte do arquivo: cabeçalho e o dump em si.
# Com `pipefail`, o dump que morre no meio derruba a execução antes do `mv`, e um dump truncado
# nunca é publicado com o nome do backup.
{
  echo "-- Dump completo de \`$DB\`"
  echo "-- Gerado em $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "-- Ferramenta: $($DUMPER --version 2>/dev/null | head -1)"
  echo ""
  echo "CREATE DATABASE IF NOT EXISTS \`$DB\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
  echo "USE \`$DB\`;"
  echo ""
  echo "SET FOREIGN_KEY_CHECKS=0;"
  echo "SET UNIQUE_CHECKS=0;"
  echo ""
  "$DUMPER" \
    --defaults-extra-file="$OPTS_FILE" \
    --host="$HOST" --port="$PORT" --user="$USER" \
    --single-transaction --quick \
    --routines --triggers --events \
    --skip-lock-tables --skip-add-locks --no-tablespaces \
    --complete-insert \
    --hex-blob \
    "$DB"
  echo ""
  echo "SET UNIQUE_CHECKS=1;"
  echo "SET FOREIGN_KEY_CHECKS=1;"
} > "$TRABALHO.tmp"

# Segunda parte: manifesto de conferência e histórico do Flyway (só cabeçalho: é comentário).
{
  echo ""
  echo "-- Manifesto de conferência: tabela e número de linhas no momento do dump."
  echo "-- Depois da importação, a mesma consulta deve devolver estes números:"
  echo "--   SELECT TABLE_NAME, TABLE_ROWS FROM information_schema.TABLES WHERE TABLE_SCHEMA = '$DB';"
  for tabela in "${TABELAS[@]}"; do
    linhas=$("${CLI[@]}" -e "SELECT COUNT(*) FROM \`$DB\`.\`${tabela//\`/\`\`}\`")
    echo "-- $tabela $linhas"
  done
  echo ""
  echo "-- Histórico do Flyway: o servidor novo só sobe se aceitar a versão desta base."
  # Base sem a tabela do Flyway (ou sem permissão para ela) não derruba o dump: o rodapé avisa.
  FLYWAY=$("${CLI[@]}" -e "SELECT version, description, success, installed_on FROM \`$DB\`.flyway_schema_history ORDER BY installed_rank;" || true)
  if [ -n "$FLYWAY" ]; then
    while IFS=$'\t' read -r versao descricao sucesso installed; do
      echo "-- flyway versão=$versao descrição=$descricao sucesso=$sucesso instalada_em=$installed"
    done <<< "$FLYWAY"
  else
    echo "-- flyway: sem histórico na base (o servidor novo criará a tabela no primeiro boot)"
  fi
} >> "$TRABALHO.tmp"

mv "$TRABALHO.tmp" "$TRABALHO"

if [ "$SAIDA" = "-" ]; then
  $COMPRIME < "$TRABALHO"
else
  $COMPRIME < "$TRABALHO" > "$SAIDA.tmp"
  mv "$SAIDA.tmp" "$SAIDA"
  sha256sum "$SAIDA" | tee "$SAIDA.sha256"
  echo "Dump completo: $SAIDA"
fi
