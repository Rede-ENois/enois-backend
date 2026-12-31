# ADR-022 — Gateway HTTP opcional de conteúdo público nos servidores cooperativos

**Status:** aceita (Fase 3 / Fase 5)
**Data:** 2026-12-31

## Contexto

Até aqui o nó servidor era **pull-only**: `docker-compose.yml` não publica porta, o container é
`read_only` e o `node-runtime.sh` é um loop de saída (`heartbeat` → `config` → `tasks/next` →
`result`). Isso funciona atrás de NAT e é a base do modelo de ameaças: ninguém abre conexão para
a máquina do participante. O cache de borda (`NODE_EDGE`) guarda conteúdo público versionado em
`$NODE_HOME/edge/`, mas esse cache só era usado para responder "consigo entregar isto agora?" ao
Control Plane (`EDGE_DELIVER`), nunca para servir o conteúdo a um cliente HTTP.

A decisão do mantenedor foi expor um **gateway HTTP** nos servidores colaborativos agora, sem
trocar o modelo pull das tarefas e sem criar segunda identidade, autorização ou scheduler.

## Decisão

1. **Processo separado, opcional e desligado por padrão.** O gateway é
   `deploy/node-runtime/node-gateway.py` (Python 3 stdlib, sem dependências além do certificado e
   da chave TLS), sobe no serviço `gateway` do compose atrás do profile `gateway`. Só entra com
   `install.sh --enable-gateway` + `--start`; sem o profile o `node` continua exatamente
   pull-only. O `node` de tarefas continua sem porta.

2. **Só conteúdo público confirmado.** O gateway serve `GET|HEAD /gateway/content/{kind}/{id}`
   apenas para `kind` na allowlist `PROFILE`/`COMMUNITY` (a mesma `ContentKind` do Control
   Plane), e apenas quando existem `.json`, `.version` e `.confirmed` com a **mesma versão**. A
   marca `.confirmed` é escrita pelo executor somente depois que `POST
   /network/content/{kind}/{id}/synced` confirma a versão no Control Plane; entrada sem
   confirmação, com confirmação antiga ou vazia responde `404 CONTENT_NOT_CACHED`. O executor
   apaga `.confirmed` em 404, reset e eviction.
   - Não há proxy de API, escrita, sessão de usuário, leitura fora de `$NODE_HOME/edge/` nem
     repasse da API key do nó. Não há segunda autorização: a autorização é a classe do conteúdo,
     que já é igual para todo mundo e não depende de quem lê — o Control Plane continua dono de
     qualquer decisão sobre usuário (documento 05 §2).
   - Caminhos passam por allowlist estrita (`kind` exato, id `[A-Za-z0-9][A-Za-z0-9._@-]{0,127}`,
     sem `..`, sem query), abertura com `O_NOFOLLOW`, corpo limitado a 1 MiB, método fora de
     `GET`/`HEAD` responde `405`, e há rate limit por IP (token bucket) e teto de conexões.

3. **TLS obrigatório com o certificado do nó.** O gateway não sobe sem `$NODE_HOME/node.crt` e
   `$NODE_HOME/node.key` (Ed25519 emitido pelo Control Plane; TLS ≥ 1.2). O `install.sh` grava o
   `certificatePem` que o enroll já devolve e, num nó antigo sem o arquivo, `--start` com gateway
   habilitado pede o certificado na rota de renovação existente (`POST
   /network/nodes/me/certificate`) com o CSR da chave que o nó já tem. Nada de certificado
   autoassinado novo. O container do gateway monta `$NODE_HOME` **somente leitura** e roda com
   `read_only`, `cap_drop: ALL`, `no-new-privileges`, limites de CPU/memória/PIDs.

4. **Exposição conservadora.** O compose mapeia
   `${NODE_GATEWAY_BIND:-127.0.0.1}:${NODE_GATEWAY_PORT:-8443}:8443`: por padrão só o loopback
   do host (para um proxy reverso local terminar borda/domínio); quem quiser expor diretamente
   define `NODE_GATEWAY_BIND`. O bind interno do container continua `0.0.0.0:8443`.

5. **Resposta com versão e cache.** Sucesso devolve o corpo do cache sem reserializar, com
   `Content-Type: application/json`, `ETag: "v<version>"`, `X-Content-Version`,
   `X-Content-Kind`, `Cache-Control: public, max-age=60`, `X-Content-Type-Options: nosniff`,
   `Content-Security-Policy: default-src 'none'`, `Referrer-Policy: no-referrer`; `If-None-Match`
   igual devolve `304`. `GET /gateway/health` responde `{"status":"ok"}` sem sessão.

## Alternativa rejeitada

**Proxy reverso de API no nó com validação de sessão.** Validar sessão de usuário fora do Control
Plane exigiria segunda autorização ou cópia da chave/sessão no participante. O gateway só serve o
que é público por construção; o que depende de leitor continua no Control Plane.

**Reusar o processo do loop como servidor HTTP.** O loop é bash de um ciclo por vez; somar um
listener ali aumentaria a superfície do container que executa tarefas e misturaria papéis. Um
processo separado, somente leitura e sem credencial de API key, pode ser limitado e desligado
sozinho.

**Exigir token próprio do gateway.** Seria uma segunda credencial para o participante distribuir
e guardar, contra a regra de não criar segunda identidade/autorização. O conteúdo é público e a
confirmação vem da assinatura/estado do Control Plane; TLS protege o canal.

## Limitações

- O gateway não substitui um CDN/roteador global: não há descoberta automática de gateways nem
  escolha de nó pelo cliente; a exposição (DNS/proxy) é decisão de quem opera.
- A allowlist de id do gateway é ASCII (`[A-Za-z0-9._@-]`); ids fora disso não são servidos pelo
  gateway (o Control Plane continua servindo).
- Entradas antigas sem `.confirmed` só passam a ser servidas depois de um novo sync/entrega
  confirmado pelo Control Plane.

## Prova

- `scripts/tests/node-gateway-test.py` (23 asserções): TLS Ed25519 real, health, conteúdo
  confirmado, ETag/304, HEAD, 404 para sem confirmação/versão antiga/kind fora da allowlist,
  travessia de caminho, método, rate limit e falha sem certificado.
- `scripts/tests/node-executor-test.sh` (253 asserções no harness da branch): `.confirmed` escrito
  só depois de `/synced` e removido em reset/404/eviction.
- `scripts/tests/node-runtime-test.sh` (144 asserções): `--enable-gateway`/`--disable-gateway`,
  `--start` pede certificado na renovação, sobe `--profile gateway`, bind/porta e desligado não
  sobe o profile.
