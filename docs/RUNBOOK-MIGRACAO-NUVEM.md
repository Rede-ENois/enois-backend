# Runbook: backup, mídia e subir o Énóis inteiro em outra nuvem

Este documento é o protocolo para (a) ter backup do banco baixável pelo actions, (b) exportar e
importar a mídia do S3 em migrações, e (c) subir o Énóis **inteiro, com todos os dados**, em outra
nuvem — por migração planejada ou por socorro depois de um desastre.

Três ferramentas acompanham este texto:

| o quê | ferramenta | onde roda |
|---|---|---|
| backup do banco, agendado e baixável | `.github/workflows/banco-backup.yml` + `scripts/db-backup.sh` | runner self-hosted do host do banco |
| backup do banco pela mão, no próprio host | `scripts/db-backup.sh` (systemd: `scripts/db-backup-agendado.sh`) | host do banco |
| mídia S3: exportar / importar / espelhar / conferir | `scripts/midia-s3.mjs` | qualquer máquina com `aws` CLI |

A regra que vale para tudo: **nada de segredo em arquivo, commit, log ou artifact em claro**. O
banco tem dados pessoais, a mídia tem conteúdo de usuário, e este repositório é público.

---

## 1. O que existe hoje e precisa viajar

Levantado do código (`application-prd.properties`, `application.properties`,
`.github/workflows/build-and-push.yml`, `docs/DEPLOYMENT.md`, `docs/MIDIA-S3.md`).

| peça | onde está hoje | como viaja |
|---|---|---|
| código (backend) | GitHub `Rede-ENois/enois-backend` | clone da mesma branch (`main`) |
| código (front, design system) | GitHub `Rede-ENois/enois-frontend`, `Rede-ENois/enois-design-system` | clone; o front builda a partir do DS publicado |
| banco | MariaDB bare-metal, `localhost:3306`, base `rede_prd`, usuário `rede_prd` | `db-backup.sh` → `.sql.gz` + camada física |
| mídia | bucket S3 (`enois-bucket`) no gateway b7cloud `https://s3.b7cloud.tech`, path-style | `midia-s3.mjs` (tar com manifesto, ou espelho direto bucket→bucket) |
| imagens da aplicação | Harbor `harbor.b7cloud.top/enois/backend` | a esteira builda de novo na nuvem nova |
| deploy | Portainer API (endpoint 11, stack `enois-prod-backend`) | Portainer novo, ou `docker compose` no host novo |
| CI/runner | GitHub self-hosted (`docker-prod4` para o deploy) | runner novo com rótulo `deploy`; o do banco é `backup` |
| logs | JSON ECS no stdout do container | o coletor do provedor novo |

### Serviços externos que o código consome

Cada um precisa de **novo registro de URL de callback ou de conta** quando o domínio ou o IP
mudam. A chave/credencial continua a mesma; o que muda é onde o provedor externo pode devolver o
usuário.

| serviço | variáveis (nomes) | o que refazer |
|---|---|---|
| Google OAuth | `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` | URI de redirecionamento `<REDE_BACKEND_URL>/api/auth/oauth/google/callback` |
| Apple SSO | `APPLE_CLIENT_ID`, `APPLE_TEAM_ID`, `APPLE_KEY_ID`, `APPLE_PRIVATE_KEY` | domínio do `Service ID` e a `return URL` |
| LinkedIn | `LINKEDIN_CLIENT_ID`, `LINKEDIN_CLIENT_SECRET`, `LINKEDIN_REDIRECT_URI` | redirect do app |
| GitHub OAuth (login e import) | `GITHUB_CLIENT_ID`, `GITHUB_CLIENT_SECRET`, `GITHUB_REDIRECT_URI` | callback do OAuth App |
| gov.br | `GOVBR_CLIENT_ID`, `GOVBR_CLIENT_SECRET`, `GOVBR_REDIRECT_URI` | redirect (se o provedor exigir IP/domínio cadastrado) |
| Cloudflare Turnstile | `TURNSTILE_SITE_KEY`, `TURNSTILE_SECRET_KEY` | domínios do widget |
| Didit (identidade) | `DIDIT_API_KEY`, `DIDIT_WORKFLOW_ID`, `DIDIT_WEBHOOK_SECRET` | URL do webhook e IP de callback (se houver allowlist); orçamento/teto mensal |
| E-mail (SMTP) | `MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD`, `SUPPORT_EMAIL` | SPF/DKIM do domínio no provedor de e-mail |
| Epapo (chamadas/vídeo) | `REDE_CALLS_EPAPO_URL`, `REDE_CALLS_EPAPO_GATEWAY_URL`, `REDE_CALLS_EPAPO_INTERNAL_TOKEN`, `REDE_CALLS_GATEWAY_AUTHORIZE_TOKEN` | o gateway só aceita o IP do backend no `ufw` — liberar o IP novo |
| Jitsi (fallback de chamadas) | `REDE_CALLS_JITSI_URL` | nada (é só URL) |
| LLM de moderação | `MODERATION_LLM_API_KEY`, `MODERATION_LLM_BASE_URL`, `MODERATION_LLM_MODEL` | nada |
| GIFs | `REDE_GIFS_GIPHY_KEY`, `REDE_GIFS_TENOR_KEY` | chaves com allowlist de referrer (se tiverem) |
| Push web | `VAPID_PUBLIC_KEY`, `VAPID_PRIVATE_KEY`, `VAPID_SUBJECT` | nada — **manter o mesmo par** (ver §7) |
| Agente Kof | `KOF_AGENT_API_BASE_URL`, `KOF_AGENT_API_TOKEN`, `KOF_AGENT_CHAT_ID` | nada |
| GitHub de sugestões/suporte | `SUGGESTIONS_GITHUB_TOKEN`, `GITHUB_ISSUES_TOKEN`, `GITHUB_ISSUES_WEBHOOK_SECRET`, `GITHUB_SUGGESTIONS_REPO_*` | webhook do GitHub apontando para o host novo |
| Notas de deploy | `REDE_RELEASE_NOTES_DEPLOY_TOKEN` | nada |
| Storage de mídia | `REDE_MEDIA_STORAGE`, `REDE_MEDIA_S3_BUCKET/REGION/ENDPOINT/FORCE_PATH_STYLE/PREFIX/PUBLIC_BASE_URL`, `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, `IMAGEKIT_*` | ver §3 e §6 |
| Cripto de dados | `REDE_SECURITY_ENCRYPTION_KEY`, `REDE_MEDIA_ATTACHMENTS_SECRET` | **mesmos valores** — são chaves de material gravado no banco |
| Assinatura da rede distribuída | `REDE_NETWORK_CONFIG_SIGNING_KEY`, `REDE_NETWORK_CONFIG_SIGNING_PUBLIC_KEY` | **mesmo par** — trocar invalida o pino de todo nó |
| Banco | `DB_PASSWORD` (perfil prd grava a senha no `.properties`) | ver §6, passo da senha |

`REDE_SECURITY_ENCRYPTION_KEY` e `REDE_MEDIA_ATTACHMENTS_SECRET` merecem atenção especial: são
**chaves**, não configurações. Se nascerem novas no ambiente novo, o que estava cifrado no banco
não abre mais. Copiar os mesmos valores.

### Limite de RPO/RTO que o desenho permite

| fase | RPO | RTO (meta) |
|---|---|---|
| socorro no mesmo host (restaurar o último backup) | até 24 h (agendamento diário) | 1–2 h |
| migração planejada com a API parada no cutover | minutos (último dreno antes da virada) | 1–3 h |
| desastre total (host do banco perdido, só o que saiu do host) | até 24 h | 4–8 h |

Quem quiser RPO menor que o do dia roda `workflow_dispatch` do `banco-backup.yml` antes da ação
(rápido o bastante para ser feito sob demanda).

---

## 2. Backup do banco pelo actions

### O que o workflow faz

- roda no runner self-hosted de rótulo **`backup`**, que mora no host do banco e fala com ele por
  localhost (a porta 3306 não é publicada — E-08);
- gera duas camadas: o **dump lógico** (`mariadb-dump`, `.sql.gz`, com manifesto de linhas por
  tabela e o histórico do Flyway no rodapé) e a **camada física** (`mariadb-backup` ao vivo, já
  com `--prepare` num diretório separado, para restaurar em minutos);
- guarda no disco do host em `/var/backups/enois/<data>/` (o caminho da restauração);
- publica como **artifact cifrado com age** (este repositório é público: artifact em claro é dado
  vazado), com sha256 ao lado, retenção de 30 dias;
- confere o artifact publicado **no mesmo run** (baixa, checa o sha256 e, se `BACKUP_AGE_IDENTITY`
  existir, decifra e lê o manifesto);
- poda artifacts além da retenção;
- opcionalmente espelha o diretório via `rclone` (`BACKUP_RCLONE_REMOTE`).

### Preparar (uma vez)

1. **Criar a chave do age.** Na máquina da Mel, fora de qualquer repositório:

   ```bash
   age-keygen -o ~/enois-backup.agekey   # a privada: fica SÓ AQUI, nunca no GitHub
   age-keygen -y ~/enois-backup.agekey   # a pública: age1...
   ```

   A privada vai para um backup offline (pendrive, cofre de senhas). **Ela não entra em secret,
   não entra no repositório e não é colada em lugar nenhum.** Sem ela um backup cifrado é lixo.

2. **Usuário do banco só para backup.** Duas credenciais, com o menor privilégio que funcione:

   ```sql
   CREATE USER 'enois_backup'@'localhost' IDENTIFIED BY '<senha forte>';
   GRANT SELECT, LOCK TABLES, SHOW VIEW, EVENT, TRIGGER, PROCESS ON *.* TO 'enois_backup'@'localhost';
   GRANT BACKUP_ADMIN ON *.* TO 'enois_backup'@'localhost';   -- camada física
   GRANT RELOAD ON *.* TO 'enois_backup'@'localhost';         -- FLUSH TABLES WITH READ LOCK do mariadb-backup
   FLUSH PRIVILEGES;
   ```

   Sem `BACKUP_ADMIN`/`RELOAD` o job ainda roda e o manifesto sai com `fisico_ok=false` — o lógico
   continua válido. Não usar o `rede_prd` da aplicação.

3. **Runner.** No host do banco, registrar o runner self-hosted com rótulo `backup`
   (`./config.sh --labels self-hosted,enois,backup`), com as ferramentas:
   `age`, `mariadb-dump`, `mariadb`, `mariadb-backup` (pacote `mariadb-client` e
   `mariadb-backup` do repositório do MariaDB) e, se for usar espelho, `rclone`.

4. **Variável e secrets do repositório** (Settings → Secrets and variables → Actions):

   | tipo | nome | valor |
   |---|---|---|
   | secret | `BACKUP_AGE_PUBLIC_KEY` | a `age1...` do passo 1 |
   | secret | `BACKUP_DB_PASSWORD` | senha do `enois_backup` |
   | secret (opcional) | `BACKUP_AGE_IDENTITY` | conteúdo da chave privada, só se quiser a prova completa dentro do CI |
   | variável (opcional) | `BACKUP_DB_HOST` / `_PORT` / `_USER` / `_NAME` | padrão `127.0.0.1` / `3306` / `rede_prd` / `rede_prd` (usar o usuário de backup aqui) |
   | variável (opcional) | `BACKUP_DIR`, `BACKUP_RETENCAO_DIAS`, `BACKUP_ARTIFACT_DIAS`, `BACKUP_RCLONE_REMOTE` | padrões `/var/backups/enois`, `14`, `30`, vazio |

   O workflow falha **antes de tocar no banco** se `BACKUP_AGE_PUBLIC_KEY` ou
   `BACKUP_DB_PASSWORD` faltarem.

### Rodar e baixar

- Automático: todo dia às 01:15 de São Paulo (`15 4 * * *` UTC).
- Na mão: Actions → **Banco: backup** → Run workflow (`verificar=false` gera e publica; `true` só
  confere o último).
- Baixar: no run, em **Artifacts**, `banco-cifrado-<run_id>` contém
  `enois-banco-<data>.tgz.age` e `.txt` com o sha256.

```bash
# No computador da Mel, com a chave privada:
gh run download <run_id> -n banco-cifrado-<run_id> -R Rede-ENois/enois-backend
sha256sum --check < txt com o sha
age --decrypt -i ~/enois-backup.agekey -o enois-banco.tgz enois-banco-<data>.tgz.age
tar -xzf enois-banco.tgz -C /tmp/restaurar   # logico/*.sql.gz, fisico/, MANIFESTO-*
```

### Restaurar o lógico (vale em qualquer servidor, qualquer nuvem)

```bash
gunzip -c logico/rede_prd-<hora>.sql.gz | mariadb -u root -p    # o dump já cria a base
```

Depois, conferir o manifesto (o rodapé do dump tem `-- <tabela> <linhas>`):

```sql
SELECT TABLE_NAME, TABLE_ROWS FROM information_schema.TABLES
 WHERE TABLE_SCHEMA = 'rede_prd' ORDER BY TABLE_NAME;
SELECT MAX(installed_rank), MAX(version) FROM rede_prd.flyway_schema_history;
```

Os GRANTs **não** vão no dump (o usuário de backup não lê `mysql.*`). No servidor novo, criar o
usuário da aplicação:

```sql
CREATE DATABASE IF NOT EXISTS rede_prd CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER 'rede_prd'@'localhost' IDENTIFIED BY '<senha>';
GRANT ALL PRIVILEGES ON rede_prd.* TO 'rede_prd'@'localhost';
FLUSH PRIVILEGES;
```

### Restaurar a camada física (socorro no mesmo host, mais rápido)

O diretório `fisico/` já saiu preparado (`--prepare`). Num servidor da mesma versão do MariaDB:

```bash
systemctl stop mariadb   # o datadir precisa estar parado
mv /var/lib/mysql /var/lib/mysql.quebrado
mariadb-backup --copy-back --target-dir=/var/backups/enois/<data>/fisico \
  --datadir=/var/lib/mysql
chown -R mysql:mysql /var/lib/mysql
systemctl start mariadb
```

Camada física só vale para **a mesma versão maior** do MariaDB. Na nuvem nova (versão diferente),
usar o lógico. `fisico_lsn` no manifesto serve para casar binlogs depois, se houver replicação.

---

## 3. Mídia do S3: exportar, importar, espelhar, conferir

O banco guarda o endereço de cada objeto, e o endereço é **host + chave**
(`uploads/media_<id>/...`). Mudar de nuvem = copiar os objetos com **as mesmas chaves** e trocar o
host no cutover. O script fala S3 puro, então serve AWS, gateway b7cloud, R2, MinIO, OVH.

Credencial **sempre por ambiente**, nunca por argumento. Rodar de dentro da rede do bucket (o
bucket não é público).

### Exportar o bucket para um arquivo (migração levada na mão)

```bash
# Um bucket só (o de origem):
export MIDIA_S3_BUCKET=enois-bucket MIDIA_S3_ENDPOINT=https://s3.b7cloud.tech \
       MIDIA_S3_REGION=<região> MIDIA_S3_FORCE_PATH_STYLE=true \
       AWS_ACCESS_KEY_ID=... AWS_SECRET_ACCESS_KEY=...
node scripts/midia-s3.mjs exportar --destino=/mnt/portatil/enois-midia.tar
age -r "$(cat age-publica.txt)" -o enois-midia.tar.age enois-midia.tar
```

O tar leva `MANIFESTO.json` (chave, tamanho e sha256 de cada objeto), um `.sha256` do tar e as
chaves originais. Total de hoje (2026-10, `GET /api/media/migration`): ~3.500 objetos, ~1.700 no
ImageKit e ~1.700 no S3. Os do ImageKit só existem no ImageKit: exportá-los é uma operação
separada (a API do ImageKit), não coberta por este script.

### Importar o arquivo no bucket novo

```bash
# Um bucket só (o de destino):
export MIDIA_S3_BUCKET=enois-bucket MIDIA_S3_ENDPOINT=https://<gateway-novo> \
       MIDIA_S3_FORCE_PATH_STYLE=true \
       AWS_ACCESS_KEY_ID=... AWS_SECRET_ACCESS_KEY=...
age -d -i ~/enois-backup.agekey -o enois-midia.tar enois-midia.tar.age
node scripts/midia-s3.mjs importar --origem=enois-midia.tar --simular   # ensaio
node scripts/midia-s3.mjs importar --origem=enois-midia.tar             # de verdade
```

Idempotente: objeto já igual (mesmo tamanho e `sha256` gravado em metadado) é pulado. Termina em
`Conferido` só quando tamanho e sha256 de tudo batem no destino.

> **Ressalva documentada no código:** a mídia é servida por `GET /api/storage/{chave}` (o gateway
> b7cloud não tem CORS nem leitura pública). Em qualquer provedor, a leitura e a subida passam pela
> API — o bucket novo não precisa ser público, e o prefixo `reports/capture/` **nunca** pode ser
> público (cópia de denúncia sem revisão).

### Espelhar direto entre os dois buckets (migração com os dois no ar)

```bash
export MIDIA_S3_ORIGEM_BUCKET=enois-bucket MIDIA_S3_ORIGEM_ENDPOINT=https://s3.b7cloud.tech \
       MIDIA_S3_ORIGEM_FORCE_PATH_STYLE=true S3_ORIGEM_ACCESS_KEY_ID=... S3_ORIGEM_SECRET_ACCESS_KEY=...
export MIDIA_S3_DESTINO_BUCKET=enois-bucket MIDIA_S3_DESTINO_ENDPOINT=https://<gateway-novo> \
       MIDIA_S3_DESTINO_FORCE_PATH_STYLE=true S3_DESTINO_ACCESS_KEY_ID=... S3_DESTINO_SECRET_ACCESS_KEY=...

node scripts/midia-s3.mjs espelhar --simular   # quantos faltam
node scripts/midia-s3.mjs espelhar             # copia e confere os tamanhos no fim
node scripts/midia-s3.mjs conferir             # a qualquer momento: chaves e tamanhos
```

`espelhar` pula o que já tem o mesmo tamanho; rodar de novo logo antes do cutover pega o que
entrou depois. `conferir` sai com código 1 e lista a diferença se algo não bate.

Pré-requisitos do bucket novo: as **mesmas chaves** (incluindo `qa/` e `reports/capture/`), o
`REDE_MEDIA_S3_PREFIX` igual, `REDE_MEDIA_S3_FORCE_PATH_STYLE` igual ao do provedor, e o
`REDE_MEDIA_S3_PUBLIC_BASE_URL` apontando para a **API do ambiente novo**
(`https://<api-nova>/api/storage/`). O front também fala com a API nova.

---

## 4. Protocolo: subir o Énóis inteiro em outra nuvem

### 4.0 Decidir (antes de qualquer comando)

Escrever, em uma linha, **por que** se está migrando: migração planejada, provedor saindo do ar,
desastre. Isso define a janela (planejada tem janela; desastre não) e quem aprova a virada de DNS.

### 4.1 P0 — o backup passa a existir hoje

Nada de migração começa antes disto estar de pé:

- [ ] runner `backup` registrado e `banco-backup.yml` rodando verde (ver §2);
- [ ] um artifact baixado, decifrado e restaurado **num banco descartável** (ensaio, §5);
- [ ] chave do age em backup offline;
- [ ] `midia-s3.mjs exportar` feito uma vez, para provar que o bucket sai inteiro.

### 4.2 P1 — clonar para a nuvem nova (sem tráfego)

- [ ] host novo (API): no mínimo 6 vCPU / 12 GB (o mesmo perfil da `enois-node2`), Docker;
- [ ] MariaDB no host novo, **versão compatível** com o dump (mesma versão maior é o seguro);
- [ ] storage S3-compatível no provedor novo (ou AWS/S3): bucket criado, credencial de leitura e
      escrita, path-style conforme o provedor;
- [ ] Harbor (ou outro registry) com a imagem `enois/backend` da mesma tag da `main`;
- [ ] Portainer (ou compose) com a stack `enois-prod-backend` e o `Env` completo (§1);
- [ ] restaurar o banco (§2, lógico) e conferir o manifesto de linhas;
- [ ] importar/espelhar a mídia (§3) e rodar `conferir` até sair `Conferido`;
- [ ] Segredos de **identidade** copiados iguais: `REDE_SECURITY_ENCRYPTION_KEY`,
      `REDE_MEDIA_ATTACHMENTS_SECRET`, `REDE_NETWORK_CONFIG_SIGNING_*`, `VAPID_*`;
- [ ] front buildado apontando para a API nova, design system publicado no registry novo.

### 4.3 P2 — ensaio com o tráfego ainda no ar antigo

O host novo não recebe usuário ainda. O teste é local:

- [ ] na máquina de teste, apontar `enois.ia.br` e `api.enois.ia.br` para o host novo (arquivo
      `/etc/hosts`) e abrir o front;
- [ ] smoke (ver §6, checklist) **logado** com uma conta de teste criada lendo
      `pending_signups`/usuários no banco novo;
- [ ] subir uma foto, assistir um vídeo (Range), abrir um perfil, abrir o feed, abrir um Kof;
- [ ] OAuth: chamar `/api/auth/oauth/google` contra o host novo — espera-se recusa do Google
      **até** o redirect do console apontar para ele. Isso confirma que só falta o registro;
- [ ] e-mail: disparar "esqueci a senha" e conferir a chegada (SMTP novo);
- [ ] PIX/doações: conferir `DOACOES_PIX_*` (é só config, não há chamada externa).

### 4.4 P3 — cutover (janela de 30 min)

Ordem importa: banco e mídia primeiro, domínio por último (é o atalho do rollback).

1. **Congelar escrita:** parar o container antigo (`docker stop enois-prod-backend`) — a API antiga
   fica fora, o banco antigo para de receber escrita.
2. **Dreno final do banco:** `db-dump-completo.sh` no host antigo → restaurar no host novo.
   Conferir o manifesto de linhas e o `flyway_schema_history`.
3. **Dreno final da mídia:** `midia-s3.mjs espelhar` e `conferir` → `Conferido`.
4. **Subir a API nova** com o `Env` apontando para tudo que é novo (§1), sem `DB_PASSWORD` antiga.
5. **Registros de OAuth/e-mail/Didit/webhooks** para o domínio final.
6. **DNS:** trocar `enois.ia.br`, `api.enois.ia.br` (e `isweee.com`) para o IP/LB novo, com TTL
   baixo (300 s) já desde a P1.
7. **Smoke completo** (§6). Se falhar, parágrafo "Rollback".

### 4.5 Rollback (decisão do dono, não de quem executa)

O rollback é o DNS de volta: TTL 300 s manda os usuários para o host antigo em ≤5 min.

- API antiga volta do estado que estava antes do passo 1 (o container foi parado, não apagado).
- Escritas feitas no host novo **depois** do cutover existem só nele. Se houver alguma, o caminho
  é `db-dump-completo.sh` do banco novo **antes de qualquer coisa** e reconciliar com a Mel —
  importar por cima do banco antigo é decisão dela, nunca automática.
- A mídia nunca precisa voltar: as chaves são as mesmas e os objetos só cresceram.

### 4.6 P4 — estabilizar

- [ ] a esteira de deploy da nuvem nova (build → registry → Portainer) roda um deploy verde;
- [ ] o backup no runner novo (rótulo `backup`) já rodou no host novo;
- [ ] o host antigo fica **ligado e parado** por 7 dias (somente leitura de socorro);
- [ ] só depois da semana sem incidente: descomissionar o antigo (resgatar logs, tirar segredos,
      apagar container e volume, desligar).

---

## 5. Ensaio (drill) — o backup só vale depois de um ensaio

Mensal, ou antes de toda migração:

1. num banco descartável da máquina local (ou na QA, se a Mel autorizar), restaurar o último
   artifact do `banco-backup.yml` (§2);
2. conferir linhas por tabela e o Flyway;
3. subir a API local (`SPRING_PROFILES_ACTIVE=dev` com o datasource da base restaurada) e abrir
   `/health` e `/version`;
4. importar o tar de mídia num bucket de teste (MinIO local serve) e rodar `conferir`;
5. anotar o tempo de cada passo. Se o RTO da meta (§1) não fechou, o problema é do ensaio agora,
   não do desastre depois.

---

## 6. Checklist de smoke (P2, P3 e depois de qualquer deploy grande)

Conferir em `https://<host>` (front) e `https://<host>/api` (API), **logado**:

- [ ] `GET /health` responde `200` e `GET /version` mostra a versão/Flyway esperada;
- [ ] feed carrega com imagens (mídia vem de `/api/storage/...`, não do host antigo);
- [ ] subir foto e vídeo; vídeo toca e arrasta a barra (Range);
- [ ] perfil, seguidores, mural, coleção e busca;
- [ ] login por senha e por Google (depois do redirect registrado);
- [ ] cadastro aberto confirma e-mail (link chega);
- [ ] notificação em tempo real (broadcast) chega em dois navegadores;
- [ ] push web (se ligado) chega no celular;
- [ ] Kof: post com quadro carrega o `srcdoc` (servidos `/kof/pacote.json` e `/kof/kof-runtime.mjs`
      com o SHA);
- [ ] chamada de vídeo abre (se Epapo configurado) — o gateway aceitou o IP novo;
- [ ] identidade (Didit) responde no painel de admin (sandbox se for ensaio);
- [ ] moderação: imagem suspeita entra na fila.

---

## 7. O que **não** viaja sozinho — e o que saber antes

**Push web.** O par VAPID é a identidade do servidor para o serviço de push do navegador. Copiar o
**mesmo par** mantém válidas as inscrições existentes. Par novo = toda inscrição antiga passa a ser
rejeitada; o código só apaga a inscrição quando a Apple/Google devolve `404`/`410` — rejeição de
assinatura com outro status fica como aviso no log, e o usuário precisa reativar o push pela
tela. A conta de navegador do usuário é por **origem**: domínio novo também pede reativação.
Manter o par e manter os domínios é o caminho de menor atrito.

**URLs do ImageKit.** Parte dos assets antigos está só no ImageKit e é servida pelo endereço do
ImageKit gravado no banco. Ela não depende da nuvem da API; não se mover. Se algum dia o ImageKit
sair, aí sim é uma migração de mídia própria (API do ImageKit → bucket), fora deste runbook.

**Mídia servida pela API.** O gateway do b7cloud não tem CORS nem leitura pública, então o
navegador lê e escreve por `GET/PUT /api/storage/{chave}`. No provedor novo, se o bucket tiver
leitura pública e CORS, dá para apontar `REDE_MEDIA_S3_PUBLIC_BASE_URL` para ele e desligar a
subida pela API (`REDE_MEDIA_S3_UPLOAD_THROUGH_API=false`) — mas isso **muda o modelo** de
moderação de imagem (o classificador roda antes da gravação), então é decisão com teste, não
atalho de migração. Enquanto não for decidido, manter tudo passando pela API.

**Cópias de denúncia.** `reports/capture/` é conteúdo não revisado: fora do prefixo público, sem
leitura anônima, sem CDN. Copiar com as mesmas chaves e negar leitura pública no bucket novo.

**Nós da rede distribuída.** O pino TOFU de cada nó guarda a chave pública de assinatura. Trocar
`REDE_NETWORK_CONFIG_SIGNING_*` no host novo invalida todo nó já cadastrado.

**E-mail.** SPF/DKIM/DMARC são do domínio, não do servidor — mas o provedor novo de SMTP precisa
estar autorizado no domínio, senão todo e-mail (confirmação de cadastro, reset de senha) cai em
spam.

**Chaves de material no banco.** `REDE_SECURITY_ENCRYPTION_KEY` e
`REDE_MEDIA_ATTACHMENTS_SECRET` idênticos, sempre.

---

## 8. Tirando o backup do runner do host do deploy

O workflow de backup usa o rótulo `backup`, não o `docker-prod4`. O motivo é de segurança: o job
lê a senha do banco e despeja o banco inteiro; o runner do deploy não precisa disso e não deve
poder ser alvo de um job assim. No primeiro run, o GitHub fica "Waiting for a runner" até o
runner `backup` existir — é esperado.
