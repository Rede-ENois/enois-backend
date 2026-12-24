# Fallback público de imagem: GitHub (`Rede-ENois/public-assets`)

Quando o storage primário (B7 Cloud / S3) não responde — ou responde devagar demais numa rota
pública — **imagens públicas** de conteúdo publicado (post, perfil, comunidade, figurinha) podem
ser gravadas no repositório público `Rede-ENois/public-assets` via API oficial do GitHub
(Contents API) e servidas pelo jsDelivr com URL imutável amarrada ao commit:

```
https://cdn.jsdelivr.net/gh/Rede-ENois/public-assets@<commit-sha>/uploads/media_<uuid>/file.png
```

**Nada além de imagem pública passa por esse caminho.** Anexo de conversa privada, captura de
denúncia, página de PDF em análise, vídeo/áudio/PDF e qualquer objeto cuja visibilidade dependa de
autorização continuam **somente na B7**: se a B7 falhar, a operação falha (502) como antes.

## Onde o código mora

| Peça | Papel |
| --- | --- |
| `MediaWriteWithFallback` | ponto único de gravação (proxy `/storage/{chave}` e envio de figurinha). Decide se o objeto é elegível, corre a gravação na B7 com teto de latência e cai para o fallback só em falha operacional. |
| `MediaFallbackPolicyImpl` | barreira pública/privada. Lista fechada de `purpose` públicos, prefixos privados negados (`reports/capture/`, `paginas/`), MIME só de imagem pública, teto de bytes. `purpose` ausente = negado. |
| `GitHubPublicStorageClient` | cliente da Contents API + leitura do jsDelivr. Token só em `Authorization`; nunca em log, exceção ou resposta. |
| `GitHubFallbackTransport` | bean do `HttpClient` (permite redirecionar em testes). |
| `MediaPrimaryStorageException` | classificação da falha da B7: `TIMEOUT`, `CONNECTION`, `UNAVAILABLE` (elegíveis) × `AUTH`, `REJECTED`, `OTHER` (não elegíveis), inclusive por status HTTP do gateway. |
| `MediaAsset` / `V408__media_fallback_github.sql` | persiste `private_content`, `fallback_path`, `fallback_commit`, `fallback_stored_at`, `fallback_sha256` e `storage_provider = GITHUB`. `cdn_url` passa a ser a URL do jsDelivr. |
| `MessagingService.marcarMidiasPrivadas` | marca `private_content = true` nos assets anexados a uma mensagem (privada ou E2E) no momento do envio. |
| `MediaLeituraEmCache` | leitura de asset `GITHUB` pelo CDN (host sempre o `cdn-base` configurado, nunca o host da URL gravada). |
| `S3MediaStorageGateway.deleteObject` | para `GITHUB` é no-op: o histórico do repositório é imutável (ver Limitações). |

## Fluxo

1. `POST /api/media/uploads` (inalterado): cria o asset `PENDING`, provedor `S3`, `uploadUrl` do proxy.
2. `PUT /api/storage/{chave}`: sessão do dono, chave exata do asset, tamanho declarado, sanitização
   de metadados e moderação de imagem — **tudo antes** de qualquer storage. O upload de figurinha
   (`POST /figurinhas/envios/{mediaId}`) chega ao mesmo ponto depois da validação própria.
3. `MediaWriteWithFallback.write`:
   - **elegível** (purpose público + imagem + dentro do teto + `private_content = false` +
     fallback habilitado): B7 corre em paralelo com teto de **1s para imagem** e **5s para
     vídeo/áudio** (`image-latency-ms` / `video-latency-ms`). Respondeu no prazo → fica na B7.
     Passou do prazo, deu timeout de socket, erro de conexão ou 5xx → `GitHubPublicStorageClient.store`.
   - **não elegível** (privado, vídeo, purpose desconhecido/ausente, acima do teto, fallback
     desligado): B7 direto, sem teto de corrida; falha vira 502 `MEDIA_STORAGE_WRITE_FAILED` como antes.
4. Sucesso no GitHub: `PUT /repos/{repo}/contents/{diretorio}/{caminho}` com `branch`, mensagem
   `media: media_<id>` e conteúdo base64. A resposta traz `commit.sha`; o asset é relido e marcado
   com `storage_provider = GITHUB`, `cdn_url` do jsDelivr, caminho, commit, data e SHA-256 do
   conteúdo gravado.
5. Sucesso na B7: resposta e asset como antes (`status: STORED`, `objectKey`).
6. Falha nos dois: 502 `MEDIA_STORAGE_WRITE_FAILED` (ou `FIGURINHAS_ENVIO_FALHOU` no envio de
   figurinha), mensagem genérica, sem detalhe de infraestrutura.

## Por que o privado nunca vai para o GitHub (barreiras independentes)

1. **`MediaFallbackPolicyImpl.classify`** nega: `purpose` ausente; `purpose` fora da lista fechada
   (`REPORT_CAPTURE` e qualquer purpose de conversa); chaves com prefixo `reports/capture/` ou
   `paginas/`; MIME que não seja `jpeg/png/gif/webp/avif/svg+xml`; vazio; acima de `max-bytes`.
2. **`MediaAsset.privateContent`**: toda mídia anexada a mensagem (privada ou E2E) é marcada no
   `MessagingService.sendMessage`/`sendE2eMessage`; `MediaWriteWithFallback` recusa qualquer asset
   marcado, mesmo que a política aprovasse.
3. **`GitHubPublicStorageClient.repositoryPath`**: recusa `..`, prefixo `reports/capture/` e
   qualquer caractere fora de `[A-Za-z0-9._-]` (ataca a chave de novo, na porta de saída).
4. **Fail-closed**: se o `purpose` não existe (upload legado anterior ao campo), a política nega.
5. **Rota pública de leitura** já devolve 404 para assets de captura de denúncia e para PDF com
   página em análise; o fallback não muda isso.

> Custo assumido: anexo de conversa enviado como `POST_IMAGE` e só anexado depois fica na B7
> para sempre (não usa fallback mesmo com a B7 lenta). É o preço de nunca publicar conteúdo de
> conversa num repositório público. As conversas usam o purpose `POST_IMAGE` por ser o default do
> front; o marcador `private_content` é o que as distingue a partir de agora.

## Configuração

Todas em `application.properties` (linhas 349–365), com variável de ambiente correspondente.
**Nenhuma é obrigatória para o boot**: sem `enabled=true` ou sem token, o fallback fica desligado e
o comportamento é exatamente o de antes.

| Propriedade | Env | Default |
| --- | --- | --- |
| `rede.media.fallback.github.enabled` | `REDE_MEDIA_FALLBACK_GITHUB_ENABLED` | `false` |
| `rede.media.fallback.github.token` | `REDE_MEDIA_FALLBACK_GITHUB_TOKEN` | vazio (sem token ⇒ fallback mudo) |
| `rede.media.fallback.github.repo` | `REDE_MEDIA_FALLBACK_GITHUB_REPO` | `Rede-ENois/public-assets` |
| `rede.media.fallback.github.branch` | `REDE_MEDIA_FALLBACK_GITHUB_BRANCH` | `main` |
| `rede.media.fallback.github.directory` | `REDE_MEDIA_FALLBACK_GITHUB_DIRECTORY` | `uploads` |
| `rede.media.fallback.github.api-base` | `REDE_MEDIA_FALLBACK_GITHUB_API_BASE` | `https://api.github.com` |
| `rede.media.fallback.github.cdn-base` | `REDE_MEDIA_FALLBACK_GITHUB_CDN_BASE` | `https://cdn.jsdelivr.net/gh` |
| `rede.media.fallback.github.max-bytes` | `REDE_MEDIA_FALLBACK_GITHUB_MAX_BYTES` | `5242880` (5 MB) |
| `rede.media.fallback.github.timeout-ms` | `REDE_MEDIA_FALLBACK_GITHUB_TIMEOUT_MS` | `10000` |
| `rede.media.fallback.github.max-attempts` | `REDE_MEDIA_FALLBACK_GITHUB_MAX_ATTEMPTS` | `2` |
| `rede.media.fallback.github.image-latency-ms` | `REDE_MEDIA_FALLBACK_GITHUB_IMAGE_LATENCY_MS` | `1000` |
| `rede.media.fallback.github.video-latency-ms` | `REDE_MEDIA_FALLBACK_GITHUB_VIDEO_LATENCY_MS` | `5000` |

Token: fine-grained PAT com **Contents: Read and write** apenas no repositório
`Rede-ENois/public-assets` (ou clássico com `public_repo`). Colocar como secret do ambiente
(`REDE_MEDIA_FALLBACK_GITHUB_TOKEN`) no repositório do backend; nunca em código, PR, log ou
histórico. Trocar o token = atualizar o secret e reiniciar o pod.

### Ligação no deploy (`.github/workflows/build-and-push.yml`)

Os jobs `deploy-qa` (array `Env` do container, via Portainer) e `deploy-prod` (template do compose
da stack, via Portainer) já repassam o bloco `REDE_MEDIA_FALLBACK_GITHUB_*` ao container:

- `REDE_MEDIA_FALLBACK_GITHUB_TOKEN` — lido do secret `REDE_MEDIA_FALLBACK_GITHUB_TOKEN`
  (o **único** valor que precisa ser cadastrado; um secret só, o mesmo para QA e produção, porque
  o repositório público é um só);
- `REDE_MEDIA_FALLBACK_GITHUB_ENABLED` — `true` **somente se o secret do token existir/estiver
  preenchido**, calculado no workflow (`secrets.REDE_MEDIA_FALLBACK_GITHUB_TOKEN != '' && 'true' ||
  'false'`); não é preciso criar variável nenhuma;
- `REDE_MEDIA_FALLBACK_GITHUB_REPO=Rede-ENois/public-assets`, `..._BRANCH=main`,
  `..._DIRECTORY=uploads` — literais no workflow (mesmo default do `application.properties`);
- os demais limites (`max-bytes`, `timeout-ms`, `max-attempts`, `image-latency-ms`,
  `video-latency-ms`, `api-base`, `cdn-base`) não são passados pelo deploy: valem os defaults da
  imagem (5 MB, 10 s, 2 tentativas, 1 s imagem, 5 s vídeo, `https://api.github.com`,
  `https://cdn.jsdelivr.net/gh`).

Sem o secret cadastrado o container sobe com `REDE_MEDIA_FALLBACK_GITHUB_ENABLED=false` e o
comportamento é exatamente o de hoje. **Nenhuma dessas variáveis é obrigatória para o boot.**
Para ativar: cadastrar o secret `REDE_MEDIA_FALLBACK_GITHUB_TOKEN` em Settings → Secrets and
variables → Actions do repositório `Rede-ENois/enois-backend` (token fine-grained com
Contents: read/write apenas em `Rede-ENois/public-assets`) e rodar o deploy da branch desejada
(merge em `qa` → deploy-qa; ou `workflow_dispatch` em `main` → deploy-prod).

## Observabilidade

Logs estruturados (chave=valor, sem token, sem conteúdo de arquivo, sem URL privada):

- `media_write_start` (objectKey, mime, bytes, purpose, privateContent, fallbackEligible)
- `media_write_primary_slow` (objectKey, mime, limitMs) — gatilho por latência
- `media_write_primary_failed` (objectKey, mime, kind) — quando o fallback será tentado
- `media_fallback_github_stored` (path, commitSha, bytes, mime)
- `media_fallback_success` (objectKey, path, commitSha, cdnUrl=present)
- `media_fallback_persisted` (mediaId, path, commitSha, sha256)
- `media_fallback_failed` (objectKey, primaryReason, kind, cause)
- `media_fallback_unavailable` (objectKey, reason)
- `media_storage_write_failed` (objectKey, mime, bytes, kind, eligible, privateContent, fallbackAvailable, verdict, cause)

Métricas (Micrometer): `rede_media_storage_writes{provider,outcome}` (contador, outcome =
`ok`/`timeout`/`connection`/`unavailable`/`auth`/`rejected`/`rate_limited`/`conflict`/`error`/
`blocked`) e `rede_media_storage_write` (timer).

## Limitações conhecidas e riscos operacionais

1. **Limite de taxa da API GitHub** (fine-grained PAT: ~5.000 req/h por token, e Contents API
   custa 1 req/arquivo). Um pico de uploads com a B7 fora esgota o limite — o GitHub responde 403
   com `x-ratelimit-remaining: 0` ou 429, o cliente classifica `RATE_LIMITED`, não tenta de novo e
   o envio devolve 502. Não há circuit breaker dedicado (a política de 2 tentativas + falha rápida
   cobre o essencial); se o volume crescer, adicionar breaker com `resilience4j` sobre o cliente.
2. **Tamanho**: Contents API aceita até 100 MB por arquivo, mas o teto do fallback é 5 MB
   (`max-bytes`) — acima disso o arquivo fica só na B7. Imagem de post acima de 5 MB (rara) nunca
   usa fallback.
3. **Histórico do Git cresce a cada arquivo**: cada upload é um commit. O repositório não deve ser
   clonado em CI nem usado para leitura de código; o acesso é sempre pelo jsDelivr (janela longa
   para `@commit`). Não há compactação automática; e um rewrite de histórico (squash/force push)
   invalidaria todas as URLs por commit já gravadas — não fazer.
4. **Exclusão**: remover um asset `GITHUB` marca o asset como removido no banco, mas **não apaga o
   arquivo do repositório** — a URL por commit continua existindo no GitHub/jsDelivr. Moderação de
   conteúdo já publicado em fallback exige procedimento manual (apagar o arquivo com um commit
   novo, que **não** invalida as URLs antigas por commit; para invalidar, é preciso rewrite de
   histórico, o que quebra URLs de todos os outros arquivos). Tratar isso como risco aceito e
   documentado: **só imagem já aprovada pela moderação vai para o fallback**.
5. **Cache do jsDelivr**: a URL é por commit (imutável), então o cache é um acerto; a primeira
   requisição a um arquivo novo pode demorar alguns segundos (jsDelivr puxa do GitHub).
6. **Concorrência de escrita**: a corrida B7×fallback pode deixar uma cópia no bucket B7 se a
   escrita dela terminar depois do timeout (o asset aponta para o GitHub; a cópia é inócua e
   apagada pela limpeza normal do bucket). Não há reserva de nome: se a mesma chave já existir no
   repositório o GitHub responde 422 → `CONFLICT` → 502; nunca há sobrescrita.
7. **Migração de volta**: o asset já guarda `storage_provider`, `fallback_path`, `commit` e o
   `s3CdnUrl` original; um worker futuro pode copiar do GitHub para a B7 e virar o provedor de
   volta (mesmo padrão da migração ImageKit→S3).
8. **Leitura**: assets `GITHUB` são lidos pelo jsDelivr (host do `cdn-base`), sem Range; o player
   de vídeo não é afetado (vídeo não usa fallback).
9. **Segurança**: o token nunca aparece em logs/mensagens/exceções (testado). O repositório é
   público: trate tudo que for para lá como publicado — que é exatamente o que a política exige.

## Testes

- `MediaFallbackPolicyImplTests` — público × privado, prefixos, MIME, teto, latência 1s/5s.
- `MediaWriteWithFallbackTests` — B7 ok; timeout>1s; conexão; 503; ambos falham; privado sem GitHub;
  captura de denúncia sem GitHub; vídeo sem GitHub; fallback desligado; erro de validação sem
  fallback; acima do teto; 401 do GitHub; sha-256.
- `GitHubPublicStorageClientTests` — Contents API (HTTP local falso): sucesso, 401, 403 rate,
  429, 422 conflito, retry em 5xx, conexão recusada, timeout, tamanho/chave privada/traversal,
  sem token/repo, leitura só do CDN configurado.
- `MediaFallbackFlowTests` — endpoints reais com GitHub falso local e B7 em memória: B7 ok,
  fallback público, latência >1s estoura e cai para o GitHub, ambos fora, arquivo inválido,
  acima do teto, vídeo, figurinha, anexo de conversa marcado privado, captura de denúncia, leitura
  pelo CDN, token ausente de logs e respostas, contrato do upload inalterado.
- `MediaLeituraEmCacheTests` — asset `GITHUB` lido pelo CDN sem tocar o bucket.
