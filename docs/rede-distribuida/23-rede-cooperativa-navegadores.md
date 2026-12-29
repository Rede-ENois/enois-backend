# 23 — Rede cooperativa híbrida com navegadores: auditoria e Etapa B

Esta entrega responde ao pedido de evoluir a rede cooperativa do Énóis para uma **rede P2P híbrida
cooperativa**, em que os navegadores das pessoas também podem ser nós voluntários, sem reescrever o
monólito Java e sem criar uma segunda infraestrutura concorrente.

O trabalho foi dividido em etapas pequenas e reversíveis (A–I, §10). Este documento consolida a
**Etapa A (auditoria)** e registra o que foi de fato entregue na **Etapa B (contratos + identidade
Browser Node)** — backend, frontend, migração, testes e limites. As etapas C–I estão descritas como
plano verificável, não como funcionalidade existente.

> Regra que vale para o documento inteiro: só aparece como **entregue** o que existe no código e tem
> teste executado; tudo o mais está marcado como **proposto** ou **fora do escopo desta etapa**.

## 1. Escopo e método da auditoria

Fontes lidas: os 22 documentos anteriores de `docs/rede-distribuida/`, o módulo backend
`com.socialcoisa.rede.network` (código principal e testes), migrações `V305`–`V408`, os utilitários
de segurança/auditoria/limite de taxa, e no frontend o cliente de API, a casca de configurações, o
roteamento, os textos, a CSP e os testes Vitest.

Decisões de fronteira que o código atual já impunha e que foram preservadas:

1. **Nada de segunda identidade, autorização ou scheduler.** O Control Plane existente
   (`network_nodes`, `network_node_keys`, `NetworkNodeService`, scheduler) continua sendo a única
   autoridade transacional. O navegador entra como um **tipo** de nó no mesmo registro, não num
   sistema paralelo.
2. **`NodeProfile` não foi sobrecarregado.** `NodeProfile` diz o que um nó **pode fazer** (entrega,
   mídia, storage, worker) e alimenta `TaskTypeAuthorizationTests`; `BROWSER` é **onde** o nó roda
   (oportunístico, sem porta aberta, suspensível). Misturar os dois faria o navegador herdar
   permissão de servidor por acidente.
3. **Security Plane, Control Plane e Data Plane são fronteiras explícitas.** O Control Plane não é
   assumido como disponível o tempo todo no caminho de dados; a identidade do dispositivo é
   criptográfica e local; o runtime do navegador fala com o Control Plane só para o que precisa
   (registro, renovação, heartbeat, limites, revogação).
4. **UI nasce no padrão do design system existente** e nada é ativado silenciosamente: a pessoa
   decide na seção **Rede cooperativa** das configurações.

## 2. Diagnóstico do que existia

O Énóis já tinha uma rede cooperativa de **nós de servidor** (`SERVER`) madura em relação ao seu
próprio escopo:

- Control Plane em Java/Spring (monólito), módulo hexagonal `network`, com registro de nós,
  aprovação/suspensão/quarentena/revogação, API key por nó gerada por admin, certificado X.509 por
  nó para mTLS, configuração assinada com pino TOFU, heartbeat e auditoria.
- Scheduler, fila de tarefas com tentativa/idempotência/DLQ, executor no runtime de nó
  (`deploy/node-runtime/`), modos operacionais, regiões e contingência.
- Storage cooperativo com catálogo, réplicas, gateway S3, URLs pré-assinadas, envelope de
  criptografia em repouso e cobertura geográfica.
- Observabilidade por nó, painel admin e páginas de participante (`/rede` no frontend).
- Frontend React 19 com TanStack Router/Query, design system `@rede-enois/design-system`, CSP por
  nonce em `src/lib/csp.ts`, casca de configurações com categorias em `settings-shell.tsx` e rotas
  `/configuracoes/*`.

O que **não** existia:

- Nenhum nó podia ser um navegador. `NetworkNode` não tinha tipo; todo nó era implicitamente
  servidor (perfis, chaves de API, scheduler).
- A identidade de nó era uma API key emitida por admin — inadequada para um dispositivo pessoal que
  precisa provar posse de chave local, não carregar segredo de servidor.
- Nenhum contrato de desafio/credencial curta de dispositivo, nem tabela para isso.
- Nenhuma seção de consentimento/limites para participação voluntária do navegador.
- Nenhuma camada de runtime no navegador (fora do React): WebCrypto, IndexedDB, workers, fila,
  WebRTC, OPFS, armazenamento de fragmentos ou descoberta P2P.
- A CSP não tinha `worker-src`/`wasm-unsafe-eval` — correto, porque nada disso rodava no navegador
  ainda.

## 3. Inventário reutilizável

### 3.1 Backend (o que foi reutilizado sem duplicar)

| ativo existente | onde | uso na Etapa B |
|---|---|---|
| Autoridade de usuário/sessão | `CurrentUserResolver`, `WriteRouteInterceptor` | rotas de registro/lista/limites/revogação exigem sessão; três rotas de dispositivo são públicas de propósito e declaradas nas listas de escrita pública |
| Tabela e entidade de nós | `network_nodes`, `NetworkNodeJpaEntity` | ganhou `node_kind` e colunas de dispositivo/limites/capabilities; nós antigos continuam `SERVER` por default |
| Repositório de nós | `SpringDataNetworkNodeJpaRepository`, `NetworkNodePersistenceAdapter` | consultas de scheduler/listagem passaram a filtrar `node_kind = 'SERVER'`; consultas de Browser Nodes são próprias e pequenas |
| Serviços existentes | `NetworkNodeService`, `NetworkParticipantService`, `NodeKeyService` | continuam só para `SERVER`; `NodeKeyService.issue` recusa `BROWSER` com `409 NODE_KIND_UNSUPPORTED`; endpoints de participante escondem `BROWSER` (404) |
| Auditoria | `AuditTrail` | eventos `BROWSER_NODE_REGISTERED`, `BROWSER_CREDENTIAL_RENEWED`, `BROWSER_NODE_LIMITS_UPDATED`, `BROWSER_NODE_REVOKED` |
| Hash | `Hashes.sha256Hex` | credencial bearer guardada só como hash; thumbprint RFC 7638 é SHA-256 |
| Ids | `NodeIds.next(...)` | prefixos `nb` (nó), `nbc` (desafio), `bc` (credencial) |
| Utilitários web | `ApiException`, `RequestOriginFilter`, `IpRateLimiter` | formato de erro e origem; limite de taxa fica para etapa seguinte (ver §9) |
| Migrações | Flyway, estilo H2/MariaDB idempotente, uma instrução por `ALTER` | `V409__network_browser_nodes.sql` aditiva, sem tocar dados antigos |
| Testes | `TestAuthHelper`, `TestDatabase`, `AutomatedWritePathsTests`, `TaskTypeAuthorizationTests` | novos testes exercitam os mesmos helpers e garantem que nenhuma rota nasceu aberta nem perfil novo foi autorizado por acidente |

### 3.2 Frontend (o que foi reutilizado)

| ativo existente | onde | uso na Etapa B |
|---|---|---|
| Cliente de API de sessão | `src/lib/api-client.ts` (`api`, `apiUrl`, `ApiError`) | registro, listagem, PATCH de limites e revogação usam cookies HttpOnly + CSRF + origem |
| Origem declarada | `src/lib/api/client-origin.ts` | chamadas públicas levam `X-Client-Origin` |
| Usuário atual | `src/lib/current-user.ts` (`useCurrentUser`) | a página só monta o runtime quando há conta |
| Casca de configurações | `settings-shell.tsx`, rota `/configuracoes` | nova categoria `cooperative` entre privacidade e conta |
| Componentes DS | `SettingsPageHeader/Section/Card/List/ToggleRow`, `Button`, `Input`, `Label`, `Badge`, `ConfirmDialog`, `LoadingState`, `useToast` | tela de consentimento, limites, dispositivos e confirmação de revogação |
| Textos | `src/texts.ts` | copy 100% em português, incluindo estados, erros e confirmação |
| Utilitário de data | `src/lib/date/format.ts` (`dataHora`) | datas formatadas no fuso do app, como o teste de formato único exige |
| Rotas | TanStack Router, `routeTree.gen.ts` gerado | rota `/configuracoes/rede-cooperativa` |
| Testes | Vitest + jsdom, helpers de `act`, mocks de `@tanstack/react-router`/`useToast` | testes de device-key, runtime, API HTTP, página e rota |

## 4. Mapa de lacunas

| lacuna identificada | antes | o que a Etapa B fecha | o que continua aberto (C–I) |
|---|---|---|---|
| Tipo de nó | só servidor implícito | `NodeKind` (`SERVER`/`BROWSER`), coluna `node_kind`, filtros em scheduler/listagens | política de tarefas/quotas específica de `BROWSER` (D/E/G/H) |
| Identidade do dispositivo | API key emitida por admin | chave ECDSA P-256 não exportável gerada no navegador; JWK público no servidor; prova de posse em duas fases | atestação de hardware, troca de chave guiada, rotação de chave do dispositivo |
| Credencial do dispositivo | não existia | bearer curta `bnc_...`, hash no banco, rotação a cada renovação, TTL 15 min | escopo fino por operação, limite de taxa dedicado |
| Revogação | só nó servidor | revogação pelo dono, status terminal, credenciais derrubadas, runtime bloqueia e limpa chave local | propagação para Data Plane P2P e cache offline (D/F) |
| Registro | nó via admin | registro pelo dono na sessão + desafio assinado; nó nasce `ACTIVE`, perfis vazios | catálogo/diretório de descoberta, disponibilidade, moderação admin de nós BROWSER |
| UI de participação | não existia | seção Rede cooperativa com opt-in explícito, limites, consentimentos, estado, dispositivos e revogação | consentimentos finos por tipo de tarefa, métricas reais, tela de atividade |
| Runtime no navegador | não existia | módulo `cooperative-network` sem React: identidade, capabilities, API, lifecycle, heartbeat visível, renovação | workers/WASM, fila local, limites de CPU/memória/banda em execução (C) |
| Execução cooperativa | não existia | — | tarefas assinadas, validação independente, idempotência, cancelamento, timeout (C/D/G) |
| Armazenamento no navegador | não existia | — | IndexedDB/OPFS, fragmentos cifrados, integridade, expiração, reconciliação (H) |
| Transporte P2P | não existia | — | WebRTC Data Channels, sinalização, STUN/TURN, multiplexação, verificação de par, fallback relay (F/I) |
| Descoberta | só heartbeat de servidor | heartbeat BROWSER | descoberta distribuída, anúncio de capabilities/disponibilidade, rendezvous (E/I) |
| Ciclo de vida oportunístico | nó servidor presumido vivo | heartbeat só com aba visível e opt-in; sem Service Worker | classificação de disponibilidade separada, suspensão/revogação de sessão de aba, múltiplas abas |
| CSP | sem workers/WASM | inalterada de propósito | ajustar apenas quando workers/WASM entrarem (C) |

## 5. Arquitetura proposta (híbrida cooperativa)

### 5.1 Fronteiras

```mermaid
flowchart LR
  subgraph SEC["Security Plane"]
    K["Identidade do dispositivo<br/>ECDSA P-256 não exportável"]
    CH["Desafios de uso único<br/>prova de posse"]
    CR["Credenciais curtas<br/>hash no banco"]
    POL["Permissões e validação<br/>capabilities não são permissão"]
  end
  subgraph CP["Control Plane existente (Java/Spring)"]
    REG["Registro de nós<br/>SERVER + BROWSER"]
    HB["Heartbeat e presença"]
    DIR["Diretório / sinalização"]
    AUD["Auditoria"]
  end
  subgraph BP["Browser Node Runtime (sem React)"]
    ID["Identity"]
    CAP["Capabilities"]
    LIFE["Lifecycle"]
    EXEC["Execution (C/G)"]
    STO["Storage/Replication (H)"]
    DISC["Discovery (I)"]
    TR["Transport WebRTC (F)"]
  end
  subgraph PEER["Outro navegador participante"]
    P2["Browser Node Runtime"]
  end
  BP <-->|"HTTPS: registro, renovação, heartbeat, limites"| CP
  BP <-->|"Data Channel direto (DTLS): dados/tarefas/fragmentos"| PEER
  BP -.->|"sinalização e fallback relay"| CP
  SEC --- BP
  SEC --- CP
```

- **Security Plane**: identidade criptográfica por dispositivo, prova de posse, credenciais curtas,
  permissões temporárias e validação independente. Assume que qualquer nó pode ser comprometido;
  aplica menor privilégio; nunca trata capability declarada como permissão.
- **Control Plane**: o monólito existente. Guarda registro, estado, limites/consentimentos,
  auditoria e — nas etapas seguintes — sinalização/descoberta. **Não fica no caminho de dados** entre
  dois navegadores quando há conexão direta.
- **Data Plane P2P**: navegador ↔ navegador via WebRTC Data Channels (DTLS), com abstrações
  substituíveis de transporte, sinalização, descoberta e relay. Tráfego direto sempre que possível,
  com métricas separadas de direto × relay (F/I).

### 5.2 `NodeKind` × `NodeProfile`

`NodeKind` é `SERVER` ou `BROWSER`. `NodeProfile` e `TaskType` continuam intactos para `SERVER`.
Um nó `BROWSER`:

- nasce com `profiles` vazio e `canOperate()`/`accepts(...)` falsos;
- nunca é candidato do scheduler (`findCandidates` filtra `node_kind = 'SERVER'`);
- não aparece em listagens/dashboards/contadores de servidor;
- não recebe API key de nó (`NodeKeyService.issue` → `409 NODE_KIND_UNSUPPORTED`);
- tem rotas próprias em `/network/browser-nodes`.

Na Etapa B o navegador só mantém identidade, limites consentidos e heartbeat. Nas etapas seguintes,
`BROWSER` ganha política própria de tarefas e armazenamento — nunca herda permissão de servidor.

### 5.3 Runtime do navegador

Vive fora de React/sessão em `src/modules/cooperative-network/` (Etapa B: identidade, capabilities,
API, runtime e lifecycle). As camadas previstas:

| camada | estado | responsabilidade |
|---|---|---|
| Identity | **entregue** | chave P-256 não exportável, JWK público, thumbprint RFC 7638, assinatura P1363, store IndexedDB injetável |
| Capabilities | **parcial (declaração)** | detecta WebCrypto/IndexedDB/OPFS/WebRTC/Worker/WASM; declaração não é permissão |
| Lifecycle | **parcial** | opt-in persistido, bootstrap, ativação/desativação, revogação, suspensão, visibilidade da aba, heartbeat |
| Security | pendente (C/D) | permissões temporárias, validação de capabilities, limites de execução |
| Execution | pendente (C/G) | Web Worker isolado, fila local, cancelamento, timeout, idempotência, sem JS arbitrário |
| Storage/Replication | pendente (H) | IndexedDB/OPFS, fragmentos cifrados, integridade SHA-256, expiração e reconciliação |
| Discovery/Transport | pendente (F/I) | WebRTC Data Channels, ICE/STUN/TURN, sinalização, reconexão, multiplexação, verificação de identidade, relay |

## 6. Modelo de ameaças (foco no navegador)

Premissa: **todo participante pode estar comprometido**, inclusive o navegador, o dono da conta, um
par P2P e o operador de relay. O Control Plane é confiável para autorização, mas não deve ser ponto
único de falha do caminho de dados.

| ameaça | vetor | controle entregue na B | limite / o que falta |
|---|---|---|---|
| Clonagem da chave privada | exportar chave, copiar perfil | chave gerada com `extractable=false`; `CryptoKey` fica no IndexedDB e nunca vira JWK privado; thumbprint único impede dois nós com a mesma chave | cópia do perfil/disco ou script same-origin consegue **usar** o handle da chave (não exportar); sem atestação de hardware |
| Replay de desafio | reenviar assinatura antiga | desafio de uso único com nonce aleatório e TTL 120 s; payload canônico amarra propósito, `challengeId`, nonce, thumbprint, `nodeId` e `expiresAt`; consumo por UPDATE condicional (`used_at`); replay → `409 BROWSER_CHALLENGE_REPLAY` | — |
| Replay/roubo de credencial | interceptar bearer | TTL 15 min, só hash SHA-256 no banco, rotação revoga a anterior na mesma transação, comparação por hash; renovar exige nova assinatura da chave | janela de até 15 min permite heartbeat com token roubado; não renova nem altera limites/revoga sem sessão ou chave; token fica no IndexedDB |
| Dispositivo revogado continuar operando | usar token antes de expirar | revogação marca nó `REVOKED` terminal, revoga credenciais ativas, heartbeat/renovação/desafio respondem 403, PATCH 409; runtime detecta e para | Data Plane P2P futuro precisa propagar revogação sem depender de online eterno (D/F) |
| Dispositivo autorizado mas malicioso | dono com sessão registra nó | nó BROWSER nasce sem perfis, não entra no scheduler, não recebe API key de servidor; capabilities são só declaração; toda entrada é validada (JWK, limites, whitelist) | política de tarefas/resultados e limites de confiança por tarefa (C/D/G) |
| Peer não autorizado / nó falso | outro navegador se dizendo `nb_...` | B não tem P2P; identidade existe no Control Plane | F/I: autenticação mútua no Data Channel (desafio-assinatura com chave do dispositivo, credencial curta); nunca confiar em id/UUID isolado |
| XSS / script same-origin | script no app lê IndexedDB | chave não exportável; CSP por nonce; nenhum `eval`; o runtime não executa JS recebido | origem é a base de confiança: XSS same-origin pode usar a chave e ler a credencial; workers isolam acidentes, não XSS |
| Forjamento de registro | registrar chave alheia ou sem sessão | registro exige sessão + desafio `REGISTER` assinado pela chave; `d` no JWK é recusado; chave duplicada `409` | — |
| Abuso/DoS das rotas públicas | spam de desafio/heartbeat | validação estrita, limites de tamanho, TTL curto, desafio sem estado útil sem assinatura | **não há rate limit dedicado** nas três rotas públicas do navegador nesta etapa (ver §9) |
| Vazamento de dados privados | storage P2P | nada é armazenado nem transferido em B | H: fragmentos cifrados, separação de dados privados, política de classes de dado |
| Corrupção de fragmento/resultado | par malicioso | não se aplica em B | G/H: validação independente, hash/digest, idempotência, reconciliação; nunca executar JS arbitrário recebido |
| Rollback de permissão/limites | resposta antiga do servidor | limites/estado vêm do heartbeat/PATCH e são persistidos localmente; UI mostra o último estado conhecido | D/F: capacidades assinadas de curta duração e verificação offline segura |
| Disponibilidade presumida | aba fechada/suspensa | heartbeat só com aba visível e opt-in; nada de Service Worker; suspensão para o loop sem apagar opt-in | E/I: classificar disponibilidade (ativa/background/offline/revogada) separada de capacidade |

## 7. Contratos de comunicação

### 7.1 Entregues na Etapa B

Prefixo: `/network/browser-nodes`. Erros seguem `{ code, message }` do `ApiException`.

| método e rota | autenticação | pedido | resposta | observações |
|---|---|---|---|---|
| `POST /network/browser-nodes/challenge` | pública (sem sessão) | `{ purpose: "REGISTER" \| "RENEW", publicKey: JWK EC P-256, nodeId? }` | `{ challengeId, purpose, nonce, nodeId, keyThumbprint, expiresAt, payload }` | TTL 120 s; `RENEW` exige nó existente, `ACTIVE` e thumbprint igual (senão 404/403/401); `REGISTER` recusa `nodeId` |
| `POST /network/browser-nodes` | sessão do dono | `{ displayName, publicKey, challengeId, signature, runtimeVersion?, limits: { storageMb, bandwidthMbps, processingEnabled, storageEnabled }, capabilities? }` | `{ nodeId, status: "ACTIVE", keyThumbprint, publicKey, credential: { token, prefix, expiresAt }, limits, capabilities, createdAt }` | verifica assinatura P1363 do payload canônico; cria nó `BROWSER` com perfis vazios; auditoria `BROWSER_NODE_REGISTERED`; única resposta com token em claro |
| `POST /network/browser-nodes/me/credential` | pública (prova de posse) | `{ nodeId, publicKey, challengeId, signature }` | `{ token, prefix, expiresAt }` | desafio `RENEW`; credencial anterior é revogada na mesma transação; auditoria `BROWSER_CREDENTIAL_RENEWED` |
| `POST /network/browser-nodes/me/heartbeat` | `Authorization: Bearer bnc_...` | `{ runtimeVersion? }` | `{ nodeId, status, serverTime, limits, capabilities, runtimeVersion, lastSeenAt }` | token inválido/expirado → 401; nó revogado/inativo → 403; atualiza `last_seen_at`, versão e `last_used_at` |
| `GET /network/browser-nodes` | sessão do dono | — | lista de `{ id, displayName, status, keyThumbprint, limits, capabilities, runtimeVersion, lastSeenAt, createdAt, credentialExpiresAt }` | máximo 200; só nós do dono |
| `GET /network/browser-nodes/{id}` | sessão do dono | — | mesmo formato de item | nó de outra conta é 404 |
| `PATCH /network/browser-nodes/{id}` | sessão do dono | `{ storageMb?, bandwidthMbps?, processingEnabled?, storageEnabled? }` | item atualizado | campos ausentes mantêm o valor; nó revogado → 409; auditoria `BROWSER_NODE_LIMITS_UPDATED` |
| `POST /network/browser-nodes/{id}/revoke` | sessão do dono | — | item com `status: "REVOKED"` | idempotente; revoga credenciais ativas; auditoria `BROWSER_NODE_REVOKED` |

**Chave pública (`publicKey`)**: JWK `EC` / `P-256` com `x` e `y` em base64url sem padding (32
bytes cada). `d` ou qualquer membro privado é recusado. Thumbprint: SHA-256(base64url) do JWK
canônico `{"crv":"P-256","kty":"EC","x":"...","y":"..."}` (RFC 7638).

**Payload canônico assinado** (idêntico no backend e em `device-key.ts`):

```text
enois-browser-node:v1
purpose=<REGISTER|RENEW>
challengeId=<id>
nonce=<nonce>
keyThumbprint=<thumbprint>
nodeId=<id ou vazio>
expiresAt=<ISO-8601 com milissegundos>
```

Assinatura: ECDSA SHA-256 em formato P1363 (`r||s`, 64 bytes) em base64url sem padding. O servidor
verifica com `SHA256withECDSAinP1363Format`.

**Limites e capabilities**:

- `storageMb`: inteiro `0..1_048_576` (MB); `bandwidthMbps`: inteiro `0..10_000` (Mbps); registro
  exige os quatro campos e toggles booleanos explícitos.
- `capabilities`: objeto de booleanos com chaves permitidas `webCrypto`, `indexedDb`, `opfs`,
  `webRtc`, `webWorker`, `wasm`; chave fora da lista ou valor nulo → `400 BROWSER_CAPABILITY_INVALID`.
- `displayName` obrigatório (≤120), `runtimeVersion` opcional (≤32).
- Credencial: `bnc_<6 caracteres do nodeId>_<32 bytes aleatórios base64url>`, hash SHA-256 no banco,
  TTL 900 s; prefixo `bnc_..._` guardado só para diagnóstico.

**Códigos de erro reais** (todos cobertos por teste ou pelo serviço):
`BROWSER_CHALLENGE_INVALID`, `BROWSER_CHALLENGE_REQUIRED`, `BROWSER_CHALLENGE_UNKNOWN`,
`BROWSER_CHALLENGE_REPLAY`, `BROWSER_CHALLENGE_EXPIRED`, `BROWSER_CHALLENGE_PURPOSE_INVALID`,
`BROWSER_PROOF_INVALID`, `BROWSER_KEY_INVALID`, `BROWSER_KEY_ALREADY_REGISTERED`,
`BROWSER_NODE_UNKNOWN`, `BROWSER_NODE_REVOKED`, `BROWSER_NODE_INACTIVE`, `BROWSER_NODE_ID_REQUIRED`,
`BROWSER_CREDENTIAL_INVALID`, `BROWSER_LIMITS_INVALID`, `BROWSER_CAPABILITY_INVALID`,
`BROWSER_DISPLAY_NAME_INVALID`, `BROWSER_RUNTIME_VERSION_INVALID`, `BROWSER_REGISTRATION_INVALID`,
`BROWSER_RENEW_INVALID`, `NODE_KIND_UNSUPPORTED` (este último em `NodeKeyService`).

**Rotas públicas de escrita**: `POST /network/browser-nodes/challenge`,
`POST /network/browser-nodes/me/credential` e `POST /network/browser-nodes/me/heartbeat` estão em
`WriteRouteInterceptor.PUBLIC_WRITES` e em `AutomatedWritePathsTests.FLUXOS_PUBLICOS_ESPERADOS`.
`POST /network/browser-nodes` **não** é pública: sem sessão o interceptor devolve 401 antes do
controller.

### 7.2 Contratos propostos para as etapas seguintes (não existem no código)

- **Sinalização** (`E/I`): oferta/resposta/ICE entre dois Browser Nodes via Control Plane, com
  identidade de nó e autorização explícita; nunca transporta dados de aplicação.
- **Handshake P2P** (`F`): desafio-assinatura mútuo com a chave do dispositivo + credencial curta,
  derivação de chaves de sessão, detecção de replay e de nó revogado; IDs imutáveis e versão de
  protocolo.
- **Envelope de tarefa/resultado** (`G`): `taskId` estável, tentativa, prazo/timeout, idempotência,
  limite de memória/CPU/banda, resultado assinado e validação independente; nunca JS arbitrário.
- **Manifesto de fragmento** (`H`): id lógico imutável, digest SHA-256, tamanho, cifra por cliente,
  data de expiração, réplica e reconciliação determinística.
- **Telemetria/Disponibilidade** (`E/I`): classificação separada de disponibilidade
  (`ACTIVE`, `BACKGROUND`, `SUSPENDED`, `CLOSED`, `OFFLINE`, `REVOKED`), métricas direto × relay.

## 8. Etapa B entregue

### 8.1 Backend

Arquivos novos principais:

- Domínio: `NodeKind`, `BrowserChallengePurpose`, `BrowserNodeLimits`, `BrowserNodeRecord`,
  `BrowserDeviceKey`.
- Portas: `BrowserNodeRepository`, `BrowserNodeAuthRepository`.
- Persistência: `BrowserNodePersistenceAdapter`, `BrowserNodeAuthPersistenceAdapter`,
  `BrowserCredentialJpaEntity`, `BrowserChallengeJpaEntity`, repositórios Spring Data
  correspondentes.
- Aplicação/web: `BrowserNodeService`, `BrowserNodeController`.
- Migração: `V409__network_browser_nodes.sql` (9 colunas em `network_nodes`, índice único de
  thumbprint, índice `(node_kind, status)`, tabelas `network_browser_credentials` e
  `network_browser_challenges`).
- Testes: `BrowserDeviceKeyTests` (5), `BrowserNodesTests` (7).

Arquivos existentes ajustados:

- `NetworkNode` (campo `nodeKind`, construtores antigos continuam delegando para `SERVER`),
  `NetworkNodeJpaEntity`, `SpringDataNetworkNodeJpaRepository` (filtros `SERVER` em
  `listRecent`/`findCandidates`, `countServerByStatus`, consultas de BROWSER), `NetworkNodePersistenceAdapter`.
- `NetworkNodeService` e `NetworkParticipantService` (ofuscam/recusam BROWSER onde o contrato é de
  servidor), `NodeKeyService` (recusa emitir API key para BROWSER).
- `WriteRouteInterceptor` e `AutomatedWritePathsTests` (rotas públicas declaradas).
- `BrowserNodeController.heartbeat` usa o `Clock` injetado para `serverTime` (sem `Instant.now()`
  solto).

### 8.2 Frontend

- **Módulo `src/modules/cooperative-network/`** (sem React):
  - `identity/device-key.ts`: geração P-256 não exportável, JWK canônico, thumbprint, payload
    canônico, assinatura P1363, base64url.
  - `identity/indexeddb-identity-store.ts`: base `enois-cooperative-network`, store
    `browser-identities`, chave por conta; e `memory-identity-store.ts` para testes.
  - `capabilities/detect-capabilities.ts`: detecta as seis capabilities e exige WebCrypto +
    IndexedDB para identidade.
  - `api/http-browser-node-api.ts`: rotas públicas com `fetch`, `credentials: "omit"` e
    `X-Client-Origin`; heartbeat com Bearer; rotas de conta via `api` de sessão.
  - `runtime/browser-node-runtime.ts`: opt-in explícito e persistido; registro em duas fases;
    heartbeat apenas com aba visível; renovação antes de expirar ou após 401; PATCH de limites;
    desativação sem revogar (consentimentos zerados, PATCH best-effort); revogação local apagando
    chave/credencial; revogação descoberta no servidor travando novas operações até limpar dados
    locais; revogar outro dispositivo não apaga a identidade local.
  - `runtime/cooperative-network-runtime.ts`: singleton da aba.
  - `testing/fake-browser-node-api.ts`: servidor falso que verifica assinatura P1363 de verdade,
    consome desafios uma única vez, rotaciona credencial e respeita revogação.
- **Tipos** em `src/types/application/cooperative-network/` (16 arquivos, um tipo por arquivo).
- **Tela** `src/components/design-system/settings-cooperative-network-page.tsx` e rota
  `src/routes/configuracoes.rede-cooperativa.tsx`, com `routeTree.gen.ts` regenerado.
  - Categoria `cooperative` em `settings-shell.tsx` (`/configuracoes/rede-cooperativa`, ícone
    `Network`), textos em `src/texts.ts`.
  - A página mostra fase/estado do servidor, identificador, thumbprint, validade da credencial,
    último contato, capabilities detectadas, formulário de nome/limites/consentimentos, botões
    ativar/salvar/desativar/revogar, contadores zerados com explicação, lista de dispositivos da
    conta com “Este dispositivo” e diálogo de confirmação de revogação, estado desativado,
    carregando, sem suporte e erro explícito.
  - Nenhum registro ou chave nasce ao abrir a tela; só após clique explícito em
    “Ativar neste navegador”.
  - CSP não foi alterada (ainda não há workers/WASM).

### 8.3 Testes reais executados

Backend (worktree `feat/rede-cooperativa-browser-node`):

- `mvn -Dtest=BrowserDeviceKeyTests,BrowserNodesTests,AutomatedWritePathsTests test` → **14/14**
  (5 + 7 + 2), após o ajuste de `Clock`.
- Suíte relacionada de rede:
  `BrowserDeviceKeyTests,BrowserNodesTests,TaskTypeAuthorizationTests,NetworkNodesTests,NetworkParticipantCapacityTests,NetworkParticipantPauseTests,NetworkNodePauseOwnerTests,NetworkConfigServiceTests,NetworkNodeAuthRateLimitTests,AutomatedWritePathsTests,NetworkParticipantTrafficTests,NetworkJoinTests,NetworkNodeExecutorCapabilitiesTests,NetworkNodeReconnectionTests`
  → **118/118** em 14 classes, 0 falhas/erros/skip.

Frontend (worktree `feat/rede-cooperativa-browser-node`, Node 22):

- Testes novos/ajustados: `device-key.test.ts` (6), `detect-capabilities.test.ts` (3),
  `http-browser-node-api.test.ts` (5), `browser-node-runtime.test.ts` (18),
  `indexeddb-identity-store.test.ts` (1), `settings-cooperative-network-page.test.tsx` (10),
  `configuracoes.rede-cooperativa.test.tsx` (1), `texts.test.ts`,
  `settings-shell.test.tsx`, `settings-overview-page.test.tsx` e `formato-unico.test.ts` — todos
  verdes.
- Suíte completa: `vitest run` → **447 arquivos, 2648 testes, 0 falhas** (executada antes de
  acrescentar o teste isolado de IndexedDB ausente, que passou em seguida: 448 arquivos/2649
  testes no total da árvore final). `npm run build` concluiu; `npm run lint` terminou com 0 erros
  (warnings pré-existentes do repositório); `npm run test:eslint-rules` passou; `npx tsc --noEmit`
  limpo.

## 9. Limitações declaradas da Etapa B

- O navegador **não executa tarefas, não armazena fragmentos, não fala P2P e não participa da
  descoberta**. Os contadores “Tarefas executadas” e “Espaço usado” ficam em zero com nota explícita
  na tela.
- Não há runtime em Web Worker/WASM, fila local, cancelamento, timeout nem limites de CPU/memória em
  execução — é o conteúdo das etapas C/G. A CSP só deve ganhar `worker-src`/`wasm-unsafe-eval`
  quando isso existir.
- **Rate limit dedicado**: as três rotas públicas do navegador (`challenge`, `me/credential`,
  `me/heartbeat`) não usam `IpRateLimiter` nesta etapa; a mitigação atual é validação estrita, TTL
  curto e desafio de uso único. Entra na etapa D/E.
- A migração `V409` foi exercitada via Flyway no H2 da suíte; a validação de duplicação em
  **MariaDB 11.4** com o harness de migrações ainda não foi rodada para esta migração.
- A credencial bearer fica no IndexedDB junto da chave (a chave em si não é exportável); um XSS
  same-origin poderia usar o handle da chave e ler a credencial. A origem do app é a base de
  confiança desta etapa; CSP por nonce e ausência de execução de JS recebido continuam valendo.
- Nó BROWSER nasce `ACTIVE` sem aprovação administrativa (o consentimento é explícito do dono +
  prova de posse). Não há tela admin de moderação nem suspensão administrativa de Browser Nodes.
- Datas exibidas passam pelo helper único do app (`dataHora`), no fuso `America/Sao_Paulo`.
- `NodeKind` já isola `BROWSER` do scheduler, mas a política de tarefas e armazenamento específica
  de `BROWSER` ainda não existe; `TaskTypeAuthorizationTests` continua intocado.

## 10. Plano incremental A–I

| etapa | objetivo | escopo principal | critério de aceite | estado |
|---|---|---|---|---|
| **A — Auditoria** | entender e documentar antes de codar | diagnóstico, inventário, lacunas, arquitetura, ameaças, contratos, plano | este documento + revisão dos docs existentes | **entregue** |
| **B — Contratos + identidade Browser Node** | provar quem é o dispositivo sem compartilhar segredo de sessão | `NodeKind`, chave P-256 não exportável, desafio/prova, credencial curta rotativa, revogação, registro, limites/capabilities, tela de opt-in, runtime de lifecycle sem P2P | registro em 2 fases, replay/expiração/revogação/limites testados, UI sem auto-registro, testes backend/frontend verdes | **entregue** |
| **C — Runtime sem P2P** | executar com isolamento e limites no navegador | Web Worker dedicado (avaliar WASM), protocolo de mensagens, fila local, cancelamento, timeout, limites de memória/CPU/banda, recuperação; ajustar CSP | worker executa apenas contrato tipado, nunca JS arbitrário; limite/cancelamento/timeout testados; app continua funcionando sem Web Worker | planejado |
| **D — Security Plane e permissões** | transformar identidade em autorização verificável | capabilities como declaração × permissão temporária, escopos por operação, validação de capacidades/resultados, rate limit das rotas públicas, proteção replay/rollback | permissão temporária expira; capability não vira permissão; replay e rollback bloqueados; limites de taxa testados | planejado |
| **E — Registro e diretório** | Control Plane reconhece e cataloga BROWSER com política própria | estados e moderação admin de BROWSER, disponibilidade separada de capacidade, diretório/sinalização, listagem de dispositivos para descoberta | painel admin lista/atua em BROWSER sem misturar com SERVER; disponibilidade classificada; endpoints de descoberta autorizados | planejado |
| **F — P2P entre dois navegadores** | primeiro dado direto sem backend no caminho | WebRTC Data Channels com abstração substituível, sinalização via Control Plane, ICE/STUN/TURN, handshake mútuo, reconexão, multiplexação, fallback relay com métrica direto × relay | teste de integração com dois navegadores transfere dado direto; fallback relay medido; peer não autorizado e desconexão/reconexão cobertos | planejado |
| **G — Processamento cooperativo** | tarefa assíncrona validada entre pares | envelope de tarefa, idempotência, duplicidade, resultado inválido, timeout/cancelamento em worker, validação independente, ausência de JS arbitrário | tarefa executada em worker, duplicada não duplica efeito, resultado inválido rejeitado, limites respeitados, isolamento testado | planejado |
| **H — Storage cooperativo** | fragmentos cifrados com integridade e expiração | IndexedDB/OPFS conforme capability, fragmentos cifrados, SHA-256, manifesto, expiração/liberação, corrupção detectada, storage indisponível, reconciliação | fragmento criptografado armazenado/recuperado entre participantes; corrupção e indisponibilidade tratadas sem perda silenciosa | planejado |
| **I — Descoberta distribuída e descentralização progressiva** | reduzir dependência do Control Plane sem consenso desnecessário | anúncio/descoberta entre pares, logs replicados, IDs imutáveis, assinaturas, versionamento, reconciliação determinística; sem blockchain sem necessidade demonstrada | peer descobre outro sem backend no caminho de dados; divergências reconciliadas de forma determinística; critérios de testes obrigatórios cobertos | planejado |

### Matriz dos testes obrigatórios do pedido

| teste obrigatório | onde entra |
|---|---|
| registro, identidade/validação, revogação, expiração, replay | **B (coberto)** |
| peer não autorizado, transferência direta, fallback relay, desconexão, reconexão | F |
| tarefa duplicada, resultado inválido, limites, isolamento | C/G/D |
| corrupção, storage indisponível, reconciliação | H |
| ausência de OPFS/WebRTC, suspensão/encerramento de abas | B (capabilities/sem suporte e visibilidade/suspensão já testados; ausência de WebRTC/OPFS também em C/F/H) |
| cenários de falha e integração | C–I |

## 11. Próximo passo sugerido

Etapa **C — runtime sem P2P**: transformar o `BrowserNodeRuntime` atual em um runtime com worker
isolado e protocolo de mensagens (sem ainda abrir Data Channel), mantendo a identidade e o lifecycle
da Etapa B, adicionando fila local, cancelamento, timeout e limites, e só então ajustando a CSP para
`worker-src`/WASM. O critério de saída é um worker que executa apenas contratos tipados e nunca
código recebido da rede.
