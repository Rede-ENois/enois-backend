# Deploy

## Como o Énois é implantado hoje (Portainer + Docker)

O deploy real **não** é Fly.io nem ArgoCD/Kubernetes: a esteira (`build-and-push.yml`) constrói a
imagem, sobe no Harbor e **atualiza uma stack do Portainer** por API, em dois hosts:

| ambiente | host | stack/container | porta |
|---|---|---|---|
| produção | `enois-node2` (6 vCPU, 11,68 GB) | stack `enois-prod-backend` | 8081 |
| QA | `vmi935062` / docker-prod4 (4 vCPU, 7,76 GB) | container `enois-qa-backend` | 8105 |

A produção e a QA sao **linhas de branch separadas**: o job de QA roda em push na `qa` e o de
produção em push na `main`.

### Camada de deception por ambiente

A camada de decoys (`docs/DECEPTION.md`) é ligada pelo deploy: a QA recebe `REDE_DECEPTION_ENABLED=true`
no `Env` do container; a produção só recebe a chave quando a variável de repositório
`PROD_REDE_DECEPTION_ENABLED=true` existir (a linha do compose é renderizada pela Portainer com
`{{ if eq (index . "REDE_DECEPTION_ENABLED") "true" }}`). Sem a variável, o container de produção
sobe com o padrão da imagem (desligada).

### Tradução de posts (LibreTranslate)

Os dois deploys definem `REDE_TRADUCAO_ENABLED=true` e
`LIBRETRANSLATE_URL=https://meet.enois.ia.br/libretranslate`. O motor roda na `enois-node3`
(endpoint 12) na rede `epapo-prod_epapo`, sem porta pública; o Traefik de borda publica essa
rota com TLS e libera apenas os IPs de saída dos backends. Manifestos e operação em
[`deploy/libretranslate/README.md`](../deploy/libretranslate/README.md) e contrato em
[`docs/TRADUCAO.md`](TRADUCAO.md).

### "Novidades" automáticas no deploy de produção

Depois do health check, o job `deploy-prod` de `build-and-push.yml` chama
`GET /api/internal/novidades-deploy/ultimo` e `POST /api/internal/novidades-deploy` como chamada de
servidor, com `X-Client-Origin: https://enois.ia.br` (origem do app aceita pelo portão de origem) e
`X-Deploy-Token` igual ao secret `REDE_RELEASE_NOTES_DEPLOY_TOKEN`. O mesmo valor precisa chegar ao
container; sem ele a rota responde `503 DEPLOY_PUBLISH_NOT_CONFIGURED` e nada é publicado.

No primeiro deploy em que ainda não há SHA publicado, a base do changelog é o commit pai do SHA que
subiu (só o que entrou naquele deploy); se o commit não tiver pai, nada é publicado. Commits
`feat`/`fix` viram itens (até 8); sem nenhum, o popup anterior permanece. Qualquer falha ou recusa
da API vira `::warning::` explicando o motivo e não derruba o deploy; a publicação manual pelo
painel continua disponível.

### Memória do backend

Medido no host em 2026-10-24 (API do Portainer, `/info` e `/stats`):

| | limite do container | em uso | heap da JVM |
|---|---|---|---|
| produção | 6 GB (antes 4 GB) | 0,79 GB | até 3,6 GB (antes 1 GB) |
| QA | 2 GB (antes 1 GB) | 0,55 GB | até 1,2 GB (antes 256 MB) |

**O ponto que costuma passar batido:** o limite do container não é o heap. Sem
`JAVA_TOOL_OPTIONS`, a JVM usa o padrão `MaxRAMPercentage=25%` — ou seja, com 4 GB de container a
JVM só podia usar **1 GB** de heap e os outros 3 GB ficavam ociosos. Agora os dois ambientes têm
`-XX:MaxRAMPercentage=60.0 -XX:+ExitOnOutOfMemoryError`: o heap cresce sob demanda e, quando
acaba, a JVM morre com erro claro em vez de ser morta pelo kernel sem deixar rastro (o
`ExitOnOutOfMemoryError` não cobre OOMKilled do kernel, que é o caso do ffmpeg — processo fora da
JVM — estourando o limite).

A QA ficou em 2 GB, e não 4, porque o host dela é **compartilhado** com outros três projetos
(`apbackend_medcare`, `zmbackend` e companhia) que rodam **sem limite de memória** e já usavam
~4,3 GB somados; o total em uso era 5,5 GB de 7,76 GB. Cabe 2 GB com folga; 4 GB disputaria memória
com o vizinho e o OOM killer poderia escolher o container do Énois como vítima.

### Fósseis (não são o deploy)

- `fly.toml` — sobrou do Fly.io (`memory_mb = 2048`, `-Xmx1536m`); ninguém implanta por ele.
- `clusters/forest-dev/applications/enois-app.yaml` — manifesto ArgoCD do cluster **dev**, removido
  do `integration_gitops` em 2026-10-22 porque o Énois passou a ser implantado pelo Portainer. Os
  `resources.limits.memory: 1Gi` de lá não descrevem nada que esteja rodando hoje.

## Fly.io

A aplicação está configurada para deploy no Fly.io via `fly.toml`:

```toml
app = "rede-qa"
primary_region = "iad"
```

**Recursos**: 2 vCPU, 2048MB RAM

```bash
# Fazer deploy
fly deploy

# Ver logs
fly logs

# Abrir app
fly open
```

## EKS com RDS MariaDB (perfil QA)

O Deployment em `clusters/forest-dev/applications/enois-app.yaml` usa `SERVER_PORT=8080`, alinhado ao
Service e aos probes. A configuração padrão da aplicação usa a porta 8081;
`PORT` sozinho não altera `server.port`.

O banco é configurado pelo Secret `socialthing-db-secrets` (chaves `host`,
`port`, `dbname`, `username` e `password`). O perfil QA usa `DB_PORT`, com
3306 como padrão. Configure também `REDE_FRONTEND_URL` e `REDE_BACKEND_URL`
com as URLs públicas dos ambientes: o perfil QA usa essas variáveis nos
callbacks OAuth, e elas não estão definidas no manifesto de exemplo.

O startup probe aguarda até aproximadamente 5 minutos pela prontidão da
aplicação, incluindo a inicialização JPA. Só depois começam os probes de
readiness e liveness do Actuator. O liveness verifica o estado da aplicação,
sem depender da disponibilidade do RDS.

Os recursos iniciais são 250m CPU/512Mi de memória solicitados e limites de
1 CPU/1Gi. O heap Java pode usar até 60% da memória do container; ajuste
esses valores conforme métricas de consumo e carga.

Para identificar a causa de reinícios, consulte o estado anterior e os eventos:

```bash
kubectl -n forest-apps get pods -l app=socialcoiso-back
kubectl -n forest-apps describe pod <pod-name>
kubectl -n forest-apps logs <pod-name> --previous --tail=100
```

`OOMKilled` indica que o container excedeu o limite de memória. Eventos de
falha de liveness seguidos por `Killing` indicam reinício pelo kubelet.
Um código de saída 137 sozinho não distingue essas causas. Um erro de
inicialização Java deve aparecer nos logs anteriores.

O aviso `Unknown system variable 'WSREP_ON'` pode ocorrer na detecção de
Galera pelo Flyway em MariaDB RDS. O Flyway trata a ausência dessa variável
como Galera desativado. Se a verificação/migração termina normalmente, esse
aviso não é a causa do encerramento.

Copie as alterações de manifesto para o repositório GitOps. A alteração de
`application-qa.properties` exige reconstruir a imagem e atualizar a referência
no Deployment. Prefira uma tag imutável ou digest: `latest` com
`imagePullPolicy: IfNotPresent` pode reutilizar uma imagem antiga do nó.

## Docker

### Construção Multi-stage

O `Dockerfile` usa multi-stage build:
1. **Stage 1**: Compilação com `mvnw -Pproduction package` usando Eclipse Temurin JDK 25
2. **Stage 2**: Runtime com Eclipse Temurin JRE 25, copia o JAR

```bash
# Construir imagem
docker build -t rede .

# Rodar com Docker Compose
docker compose --profile dev up
docker compose --profile hml up
docker compose --profile prd up
```

### Perfis Docker Compose

**Dev** (H2 in-memory, sem banco externo):
```yaml
services:
  app:
    build: .
    ports:
      - "8080:8080"
    environment:
      - SPRING_PROFILES_ACTIVE=dev
    profiles: ["dev"]
```

**HML** (MariaDB):
```yaml
services:
  app:
    build: .
    ports:
      - "8080:8080"
    environment:
      - SPRING_PROFILES_ACTIVE=hml
      - DB_HOST=mariadb
      - DB_PORT=3306
      - DB_NAME=rede
      - DB_USER=rede
      - DB_PASSWORD=senha
    depends_on:
      - mariadb
    profiles: ["hml"]

  mariadb:
    image: mariadb:11
    environment:
      MYSQL_ROOT_PASSWORD: root
      MYSQL_DATABASE: rede
      MYSQL_USER: rede
      MYSQL_PASSWORD: senha
```

**PRD** (MariaDB, via MySQL Connector/J with `MariaDBDialect`):
```yaml
services:
  app:
    build: .
    ports:
      - "8080:8080"
    environment:
      - SPRING_PROFILES_ACTIVE=prd
      - DB_HOST=mariadb
      - DB_PORT=3306
      - DB_NAME=rede
      - DB_USER=rede
      - DB_PASSWORD=senha
    depends_on:
      - mariadb
    profiles: ["prd"]

  mariadb:
    image: mariadb:11.4
    environment:
      MARIADB_ROOT_PASSWORD: root
      MARIADB_DATABASE: rede
      MARIADB_USER: rede
      MARIADB_PASSWORD: senha
```

## Variáveis de Ambiente Obrigatórias (QA/HML/PRD)

| Variável | Exemplo |
|---|---|
| `SPRING_PROFILES_ACTIVE` | `prd` |
| `DB_HOST` | `mariadb.internal` |
| `DB_PORT` | `3306` |
| `DB_NAME` | `rede` |
| `DB_USER` | `rede` |
| `DB_PASSWORD` | `...` |
| `CORS_ALLOWED_ORIGINS` | `https://app.exemplo.com` |

## Domínio espelho (isweee.com)

O app responde em dois domínios: `enois.ia.br` (principal: canonical, e-mails e URLs configuradas) e
o espelho `isweee.com`. `SITE_DOMAINS` lista os dois, o principal primeiro.

- **Sessão.** Os cookies de sessão pertencem ao host da API do site (`api.enois.ia.br` ou
  `api.isweee.com`). O front no espelho chama `api.isweee.com` (`VITE_SITE_DOMAINS` no front); as duas
  origens estão em `CORS_ALLOWED_ORIGINS`.
- **Login social.** O `/oauth/{provider}/start` guarda junto do `state` o domínio de onde o pedido
  veio (`Origin`, ou `X-Client-Origin` sem navegador; V253). O `redirect_uri` enviado ao provedor, o
  repetido na troca do código e o retorno ao app trocam `enois.ia.br` por esse domínio. Por isso cada
  provedor precisa ter cadastrados os callbacks dos dois domínios
  (`https://isweee.com/auth/callback?provider=GOOGLE`, `...LINKEDIN`,
  `https://api.isweee.com/api/auth/oauth/github/callback`).
- **Páginas.** O `frame-ancestors` das páginas publicadas libera todos os domínios de `SITE_DOMAINS`.
- **Gateway.** O Traefik precisa de roteadores e certificado para `isweee.com` e `api.isweee.com`,
  incluindo o bloqueio de `/api/actuator` que já existe para `api.enois.ia.br`.
- **Turnstile.** O widget da Cloudflare precisa ter `isweee.com` na lista de hostnames, senão o
  cadastro no espelho falha no captcha.
- Fora do espelho por enquanto: os links dos e-mails e o retorno da verificação gov.br usam o domínio
  principal.

## Telegram observability channel (production only)

| Variable | GitHub secret | Example |
|---|---|---|
| `KOF_AGENT_API_TOKEN` | `KOF_AGENT_API_TOKEN` | Kof Agent bot token |
| `KOF_AGENT_CHAT_ID` | `KOF_AGENT_CHAT_ID` | `-1001234567890` (numeric id, not the invite link) |

Only the production stack receives them; without both the channel is inert. Details in
[`KOF_AGENT.md`](KOF_AGENT.md).

## Variáveis de Ambiente Obrigatórias (OAuth)

| Variável | Descrição |
|---|---|
| `REDE_OAUTH_GOOGLE_CLIENT_ID` | Google OAuth client ID |
| `REDE_OAUTH_GOOGLE_CLIENT_SECRET` | Google OAuth client secret |
| `REDE_OAUTH_APPLE_CLIENT_ID` | Apple OAuth client ID |
| `REDE_OAUTH_APPLE_TEAM_ID` | Apple Team ID |
| `REDE_OAUTH_APPLE_KEY_ID` | Apple Key ID |
| `REDE_OAUTH_APPLE_PRIVATE_KEY` | Apple private key (PKCS#8) |

### URIs de redirecionamento do Google (Console → Credentials)

O backend manda o Google para o callback da **API** (`application-prd.properties` e
`application-qa.properties` montam `${REDE_BACKEND_URL}/api/auth/oauth/google/callback`). Esses
URIs precisam estar cadastrados no **mesmo OAuth 2.0 Client ID** (tipo "Web application"), senão o
Google responde `400 redirect_uri_mismatch`:

- Produção: `https://api.enois.ia.br/api/auth/oauth/google/callback`
- QA: `https://enois-api-qa.b7cloud.tech/api/auth/oauth/google/callback`

O URI `https://enois.ia.br/auth/callback?provider=GOOGLE` é a tela do app, **não** o redirect que o
Google recebe neste fluxo — cadastrar só ele não resolve. A comparação é exata (esquema, host,
caminho; sem barra final). Se cada ambiente usar um client próprio, cadastre o URI correspondente
no client daquele ambiente.

## Variáveis de Ambiente (Storage ImageKit)

| Variável | Descrição |
|---|---|
| `REDE_STORAGE_IMAGEKIT_PRIVATE_KEY` | ImageKit private key |
| `REDE_STORAGE_IMAGEKIT_PUBLIC_KEY` | ImageKit public key |
| `REDE_STORAGE_IMAGEKIT_URL_ENDPOINT` | ImageKit URL endpoint |

## Metadados de mídia (privacidade)

A mídia S3 passa pelo proxy `GET/PUT /api/storage/{chave}`. Na **escrita**, o backend remove
EXIF/GPS/XMP/IPTC antes de gravar no bucket; na **leitura**, objetos antigos são limpos de forma
oportunista e regravados com a mesma chave. Imagens/PDF são processados em memória (até 40 MB);
vídeo/áudio usam `ffmpeg -map_metadata -1 -c copy` (a imagem instala o ffmpeg) e arquivos maiores
passam por arquivo temporário. A mídia legada do ImageKit não é reescrita — ela não passa pelo
proxy do bucket.

Quando a limpeza não dá para acontecer, o envio é recusado: publicar o arquivo com os metadados
intactos contraria o motivo de a limpeza existir. A resposta depende da causa:

- **Sem pasta temporária gravável** (o pod não tem onde escrever): `503 MEDIA_UPLOAD_UNAVAILABLE`.
- **ffmpeg ausente, interrompido ou sem vaga** (todas ocupadas por mais de 30 s):
  `503 MEDIA_PROCESSING_UNAVAILABLE`. No log: `media_ffmpeg_unavailable`, `media_ffmpeg_interrupted`
  ou `media_ffmpeg_busy`. A ausência do ffmpeg na imagem bloqueia o envio de vídeo/áudio.
- **Arquivo que o ffmpeg não consegue limpar** (formato diferente do tipo declarado, arquivo corrompido,
  tempo esgotado) ou imagem/PDF que não pôde ser lido: `422 MEDIA_PROCESSING_FAILED`. No log:
  `media_ffmpeg_rejected` ou `media_metadata_sanitize_failed`.

O ffmpeg roda sem shell, com caminhos temporários gerados pelo servidor, demuxer e muxer fixados pelo
tipo validado no upload (`video/mp4`, `video/quicktime`, `video/webm`, `audio/webm`, `audio/mpeg`,
`audio/ogg`, `audio/wav`) e só o protocolo `file`. O tempo máximo é 30 s para arquivos em memória e
120 s para os grandes; o número de processos simultâneos é limitado por
`REDE_MEDIA_FFMPEG_MAX_CONCURRENT`. JPEG com orientação EXIF grande demais para ser girado (acima de
16 megapixels) perde todos os metadados e recebe um bloco EXIF só com a orientação.

O temporário é criado em `rede.media.temp-dir` quando configurado (o diretório precisa existir),
depois em `/app/data` (o volume gravável do pod) e por último no temporário do sistema.

| Variável | Descrição |
|---|---|
| `REDE_MEDIA_FFMPEG_PATH` | Caminho do ffmpeg (padrão `ffmpeg`) |
| `REDE_MEDIA_FFMPEG_MAX_CONCURRENT` | Processos ffmpeg simultâneos (padrão `2`, mínimo `1`); quem passa do limite espera até 30 s por uma vaga |
| `TURNSTILE_TEST_KEY_POLICY` | O que fazer com chaves de teste `1x000…`: `degrade` (padrão — sobe com o captcha externo desligado e ERROR no log) ou `fatal` (recusa o boot). Chave de teste nunca conta como captcha ativo |
| `REDE_VERSION_DETAILS_TOKEN` | Token do header `X-Version-Details` para ver uptime/Flyway/storage em `/version` |

## Banco de dados: rede e TLS (E-08)

O banco (MariaDB) só é acessível pela aplicação e pelo IP de administração, com TLS. A porta do
banco não é publicada na internet — nem no host do container, nem no firewall do provedor.

Requisitos, conferidos a cada implantação:

- [ ] A porta do banco (3306) **não** aceita conexão da internet: um `nc -vz <host> 3306` de uma
      máquina fora da rede de administração falha por timeout ou recusa.
- [ ] A regra de firewall do provedor libera a porta apenas para o IP de saída da aplicação e para o
      IP de administração, e é revisada quando qualquer um dos dois muda.
- [ ] O usuário da aplicação conecta com TLS (`sslMode=REQUIRED` ou `sslMode=VERIFY_CA` no driver
      MariaDB; `sslMode=VERIFY_IDENTITY` no driver MySQL), e o servidor tem certificado válido.
      Hoje a URL do perfil QA (`application-qa.properties`) desliga o TLS (`sslMode=DISABLED`) porque
      o banco só é alcançado pela rede interna; enquanto o acesso for estritamente interno, o
      requisito é mantido por firewall, e ao abrir o acesso para fora da rede ele passa a ser
      obrigatório.
- [ ] O usuário da aplicação não tem `GRANT` administrativo (`SUPER`, `FILE`, `PROCESS`,
      `RELOAD`, `CREATE USER`); administração usa outra credencial.
- [ ] Nenhuma configuração do ambiente depende da porta aberta: fechar a porta não muda
      `application-qa.properties` nem `application-prd.properties`.
- [ ] A exportação/importação de banco local (`scripts/db-export.sh`, `scripts/db-import.sh`) usa
      túnel SSH ou conexão de dentro da rede de administração, nunca a porta pública.

Fechar a porta do banco é tarefa de quem administra o servidor — não é feita pelo código nem por
este repositório.

## Migrações de Banco

As migrações Flyway em `src/main/resources/db/migration/` são executadas automaticamente na inicialização da aplicação.

### Scripts auxiliares

Origem e destino nao tem default (escolha o alvo a cada execucao) e as senhas vem de variaveis de
ambiente, nunca da linha de comando. Veja `--help` de cada script.

```bash
# Exportar banco MariaDB (dumps/ e ignorado pelo git)
./scripts/db-export.sh > dumps/backup.sql

# Importar dump para banco local
./scripts/db-import.sh

# Migração: exportar remoto → importar local
./scripts/db-migrate.sh
```

## CI/CD

**GitHub Actions** (`.github/workflows/ci.yml`):
- JDK 25 (temurin)
- Cache Maven
- `mvn verify` (compila + testes)
- Upload de artefato (JAR)
