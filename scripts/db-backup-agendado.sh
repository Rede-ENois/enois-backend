#!/usr/bin/env bash
set -euo pipefail

# Instala no servidor de banco o backup agendado do Énóis: um comando que lê o /etc/enois-backup.env
# e chama o db-backup.sh. Para reinstalar outro horário, rode de novo com as variáveis novas.
#
# Uso (como root, no host do MariaDB):
#   install -m 700 scripts/db-backup-agendado.sh /usr/local/sbin/enois-db-backup
#   /usr/local/sbin/enois-db-backup instalar
#   /usr/local/sbin/enois-db-backup rodar        # uma rodada agora, pela mesma trilha da agenda
#
# O arquivo /etc/enois-backup.env é 0600 root:root e guarda MARIADB_PASSWORD — ele nunca vai para
# o git. O horário vem de BACKUP_AGENDA (formatos do OnCalendar do systemd; padrão 04:15 todo dia).

ENV_FILE="${ENOIS_BACKUP_ENV:-/etc/enois-backup.env}"
UNIDADE="/etc/systemd/system/enois-db-backup.service"
TIMER="/etc/systemd/system/enois-db-backup.timer"
BIN="${ENOIS_BACKUP_BIN:-/usr/local/sbin/enois-db-backup}"
SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)

instalar() {
  if [ "$(id -u)" -ne 0 ]; then
    echo "ERRO: rode como root (systemd)." >&2
    exit 1
  fi
  if [ ! -r "$ENV_FILE" ]; then
    echo "ERRO: $ENV_FILE não existe. Crie antes, como 0600 root:root, com:" >&2
    echo "  MARIADB_USER=backup" >&2
    echo "  MARIADB_PASSWORD=..." >&2
    echo "  MARIADB_DATABASE=rede_prd" >&2
    echo "  BACKUP_DIR=/var/backups/enois" >&2
    exit 1
  fi
  local agenda=${BACKUP_AGENDA:-*-*-* 04:15:00}
  install -m 600 -o root -g root "$SCRIPT_DIR/db-backup.sh" /usr/local/sbin/enois-db-backup-real
  install -m 600 -o root -g root "$SCRIPT_DIR/db-dump-completo.sh" /usr/local/sbin/enois-db-dump
  install -m 700 -o root -g root "$0" "$BIN"

  cat > "$UNIDADE" <<EOF
[Unit]
Description=Énóis: backup do banco (lógico + físico)
After=mariadb.service network-online.target

[Service]
Type=oneshot
EnvironmentFile=$ENV_FILE
ExecStart=/usr/local/sbin/enois-db-backup-real
# O backup não roda para sempre: banco travado por 90 min vira alarme, não espera infinita.
TimeoutStartSec=5400
Nice=10
IOSchedulingClass=best-effort
IOSchedulingPriority=7
EOF

  cat > "$TIMER" <<EOF
[Unit]
Description=Énóis: agenda do backup do banco ($agenda)

[Timer]
OnCalendar=$agenda
# Depois de um reboot perdido, roda uma vez em até 30 min.
Persistent=true
RandomizedDelaySec=600

[Install]
WantedBy=timers.target
EOF

  systemctl daemon-reload
  systemctl enable --now enois-db-backup.timer
  systemctl list-timers enois-db-backup.timer --no-pager
  echo
  echo "Instalado. Acompanhe com: journalctl -u enois-db-backup -n 50"
  echo "Rodar uma vez agora:  $BIN rodar"
}

rodar() {
  if [ "$(id -u)" -ne 0 ]; then
    echo "ERRO: rode como root (o EnvironmentFile é 0600)." >&2
    exit 1
  fi
  set -a
  # shellcheck disable=SC1090
  . "$ENV_FILE"
  set +a
  MARIADB_USER="${MARIADB_USER:?MARIADB_USER ausente em $ENV_FILE}" \
  MARIADB_PASSWORD="${MARIADB_PASSWORD:?MARIADB_PASSWORD ausente em $ENV_FILE}" \
  MARIADB_DATABASE="${MARIADB_DATABASE:?MARIADB_DATABASE ausente em $ENV_FILE}" \
    /usr/local/sbin/enois-db-backup-real
}

case "${1:-instalar}" in
  instalar) instalar ;;
  rodar) rodar ;;
  --help|-h) sed -n '1,16p' "$0" ;;
  *) echo "uso: $0 [instalar|rodar]" >&2; exit 1 ;;
esac
