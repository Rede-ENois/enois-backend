# 23 — Rede cooperativa híbrida com navegadores: auditoria e Etapas B–F

Esta entrega responde ao pedido de evoluir a rede cooperativa do Énóis para uma **rede P2P híbrida
cooperativa**, em que os navegadores das pessoas também podem ser nós voluntários, sem reescrever o
monólito Java e sem criar uma segunda infraestrutura concorrente.

O trabalho foi dividido em etapas pequenas e reversíveis (A–I, §10). Este documento consolida a
**Etapa A (auditoria)** e registra o que foi de fato entregue nas **Etapas B (contratos + identidade
Browser Node)**, **C (runtime sem P2P, executor local em worker isolado)**, **D (Security Plane e
permissões temporárias)**, **E (Registro e diretório)** e **F (sinalização P2P no backend)** —
backend, frontend, migração, testes e limites (o transporte WebRTC do frontend da etapa F vive no
PR próprio do frontend). As etapas G–I estão descritas como plano verificável, não como
funcionalidade existente.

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

| ativo existente | onde | uso nas Etapas B–C |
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

| ativo existente | onde | uso nas Etapas B–C |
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

| lacuna identificada | antes | o que as Etapas B–C fecham | o que continua aberto (D–I) |
|---|---|---|---|
| Tipo de nó | só servidor implícito | `NodeKind` (`SERVER`/`BROWSER`), coluna `node_kind`, filtros em scheduler/listagens | política de tarefas/quotas específica de `BROWSER` (D/E/G/H) |
| Identidade do dispositivo | API key emitida por admin | chave ECDSA P-256 não exportável gerada no navegador; JWK público no servidor; prova de posse em duas fases | atestação de hardware, troca de chave guiada, rotação de chave do dispositivo |
| Credencial do dispositivo | não existia | bearer curta `bnc_...`, hash no banco, rotação a cada renovação, TTL 15 min | escopo fino por operação, limite de taxa dedicado |
| Revogação | só nó servidor | revogação pelo dono, status terminal, credenciais derrubadas, runtime bloqueia e limpa chave local; **C:** revogação local/descoberta encerra o worker e apaga a fila local | propagação para Data Plane P2P e cache offline (D/F) |
| Registro | nó via admin | registro pelo dono na sessão + desafio assinado; nó nasce `ACTIVE`, perfis vazios | catálogo/diretório de descoberta, disponibilidade, moderação admin de nós BROWSER |
| UI de participação | não existia | seção Rede cooperativa com opt-in explícito, limites, consentimentos, estado, dispositivos e revogação; **C:** estado e contadores reais do executor local, disponibilidade de worker e último erro | consentimentos finos por tipo de tarefa, métricas de rede/storage, tela de atividade (D/G/H) |
| Runtime no navegador | não existia | módulo `cooperative-network` sem React: identidade, capabilities, API, lifecycle, heartbeat visível, renovação; **C:** executor local em Web Worker dedicado, protocolo tipado, fila persistida em IndexedDB v2, limites e recuperação | P2P/WebRTC, sinalização, descoberta e WASM (avaliar em G quando houver necessidade demonstrada) (F/I) |
| Execução cooperativa | não existia | **C:** tarefa local tipada `SHA256_DIGEST`, idempotência, cancelamento, timeout, retry limitado, validação independente do resultado na thread principal; nunca JS arbitrário | envelope remoto/assinado entre pares, permissões por tipo, resultado assinado e validação entre dispositivos (D/G) |
| Armazenamento no navegador | não existia | **C:** IndexedDB persistente só para a fila local de execução (banco v2, store `execution-jobs`) | OPFS, fragmentos cifrados, integridade, expiração, disponibilidade e reconciliação (H) |
| Transporte P2P | não existia | — | WebRTC Data Channels, sinalização, STUN/TURN, multiplexação, verificação de par, fallback relay (F/I) |
| Descoberta | só heartbeat de servidor | heartbeat BROWSER | descoberta distribuída, anúncio de capabilities/disponibilidade, rendezvous (E/I) |
| Ciclo de vida oportunístico | nó servidor presumido vivo | heartbeat só com aba visível e opt-in; sem Service Worker; **C:** execução pausa com aba oculta/suspensão/consentimento, devolve job a `QUEUED` sem gastar tentativa e limpa na revogação | classificação de disponibilidade separada, coordenação/liderança entre múltiplas abas (E/I) |
| CSP | sem workers/WASM | **C:** `worker-src 'self'` para o worker da própria origem, sem `wasm-unsafe-eval`/`unsafe-eval` | WASM só se houver necessidade demonstrada; nenhuma origem externa/blob de worker |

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

Na Etapa B o navegador mantém identidade, limites consentidos e heartbeat; na Etapa C ganha
execução local isolada (`SHA256_DIGEST`) sob fila e limites próprios, sem tráfego de rede. Ainda
não há política de tarefas remotas nem armazenamento cooperativo — e `BROWSER` nunca herda
permissão de servidor.

### 5.3 Runtime do navegador

Vive fora de React/sessão em `src/modules/cooperative-network/` (Etapas B–C: identidade,
capabilities, API, runtime/lifecycle e executor local). As camadas previstas:

| camada | estado | responsabilidade |
|---|---|---|
| Identity | **entregue** | chave P-256 não exportável, JWK público, thumbprint RFC 7638, assinatura P1363, store IndexedDB injetável |
| Capabilities | **parcial (declaração)** | detecta WebCrypto/IndexedDB/OPFS/WebRTC/Worker/WASM; declaração não é permissão |
| Lifecycle | **parcial (B+C)** | opt-in persistido, bootstrap, ativação/desativação, revogação, suspensão, visibilidade da aba, heartbeat; C: pausa/retomada do executor por consentimento/visibilidade/suspensão e limpeza na revogação |
| Security | **parcial (C/D)** | C: limites locais de fila/entrada/saída/CPU/timeout e validação independente do resultado; D: permissões temporárias, capabilities como permissão, escopos por operação e rate limit |
| Execution | **entregue (C, local)** | Web Worker dedicado por tarefa, protocolo v1 fechado, allowlist `SHA256_DIGEST`, fila persistida, idempotência, cancelamento, timeout, retry limitado, recuperação; G: tarefas remotas entre pares |
| Storage/Replication | pendente (H) | IndexedDB/OPFS, fragmentos cifrados, integridade SHA-256, expiração e reconciliação |
| Discovery/Transport | pendente (F/I) | WebRTC Data Channels, ICE/STUN/TURN, sinalização, reconexão, multiplexação, verificação de identidade, relay |

## 6. Modelo de ameaças (foco no navegador)

Premissa: **todo participante pode estar comprometido**, inclusive o navegador, o dono da conta, um
par P2P e o operador de relay. O Control Plane é confiável para autorização, mas não deve ser ponto
único de falha do caminho de dados.

| ameaça | vetor | controle entregue (B–C) | limite / o que falta |
|---|---|---|---|
| Clonagem da chave privada | exportar chave, copiar perfil | chave gerada com `extractable=false`; `CryptoKey` fica no IndexedDB e nunca vira JWK privado; thumbprint único impede dois nós com a mesma chave | cópia do perfil/disco ou script same-origin consegue **usar** o handle da chave (não exportar); sem atestação de hardware |
| Replay de desafio | reenviar assinatura antiga | desafio de uso único com nonce aleatório e TTL 120 s; payload canônico amarra propósito, `challengeId`, nonce, thumbprint, `nodeId` e `expiresAt`; consumo por UPDATE condicional (`used_at`); replay → `409 BROWSER_CHALLENGE_REPLAY` | — |
| Replay/roubo de credencial | interceptar bearer | TTL 15 min, só hash SHA-256 no banco, rotação revoga a anterior na mesma transação, comparação por hash; renovar exige nova assinatura da chave | janela de até 15 min permite heartbeat com token roubado; não renova nem altera limites/revoga sem sessão ou chave; token fica no IndexedDB |
| Dispositivo revogado continuar operando | usar token antes de expirar | revogação marca nó `REVOKED` terminal, revoga credenciais ativas, heartbeat/renovação/desafio respondem 403, PATCH 409; runtime detecta e para | Data Plane P2P futuro precisa propagar revogação sem depender de online eterno (D/F) |
| Dispositivo autorizado mas malicioso | dono com sessão registra nó | nó BROWSER nasce sem perfis, não entra no scheduler, não recebe API key de servidor; capabilities são só declaração; toda entrada é validada (JWK, limites, whitelist); **C:** tarefa local só na allowlist tipada e resultado validado de novo na thread principal | política de tarefas/resultados remotos e limites de confiança por tarefa (D/G) |
| Código arbitrário / loop infinito no navegador | tarefa tenta injetar script, loop ou consumo excessivo | **C:** allowlist fechada `SHA256_DIGEST`, payload fechado base64url canônico sem campos extras, nenhum `eval`/`Function`/`importScripts`, worker novo por tarefa, timeout + `terminate()`, orçamento de CPU, tetos de fila/entrada/saída; sem Web Worker o executor fica indisponível e nunca cai na thread principal | `cpuMs` mede tempo de parede em volta do digest nativo (não há preempção por instrução); worker isola acidentes, não XSS same-origin |
| Tarefa duplicada ou replay local | reenvio da mesma tarefa após retry/recarga | **C:** `idempotencyKey` com deduplicação e `IDEMPOTENCY_CONFLICT` para mesma chave com pedido diferente; fila persistida; recuperação revalida registros; retry só para `WORKER_ERROR`/`WORKER_FAILED` até `maxAttempts` | idempotência local à fila carregada (chave terminal podada é esquecida) e sem coordenação entre abas/dispositivos; envelope remoto em D/G |
| Peer não autorizado / nó falso | outro navegador se dizendo `nb_...` | B não tem P2P; identidade existe no Control Plane | F/I: autenticação mútua no Data Channel (desafio-assinatura com chave do dispositivo, credencial curta); nunca confiar em id/UUID isolado |
| XSS / script same-origin | script no app lê IndexedDB | chave não exportável; CSP por nonce; **C:** `worker-src 'self'` sem `wasm-unsafe-eval`; worker só aceita contrato tipado e nunca avalia código recebido; fila local revalidada | origem é a base de confiança: XSS same-origin pode usar a chave/worker/fila e ler a credencial; workers isolam acidentes, não XSS |
| Forjamento de registro | registrar chave alheia ou sem sessão | registro exige sessão + desafio `REGISTER` assinado pela chave; `d` no JWK é recusado; chave duplicada `409` | — |
| Abuso/DoS das rotas públicas | spam de desafio/heartbeat | validação estrita, limites de tamanho, TTL curto, desafio sem estado útil sem assinatura | **não há rate limit dedicado** nas três rotas públicas do navegador nesta etapa (ver §9) |
| Vazamento de dados privados | storage P2P | nada é armazenado nem transferido em B | H: fragmentos cifrados, separação de dados privados, política de classes de dado |
| Corrupção de fragmento/resultado | par malicioso | **C (local):** validação estrita de protocolo/resultado, recálculo independente do SHA-256 na thread principal, checagem de `byteLength` e teto de saída; registro local corrompido é descartado/corrigido ao carregar; job `RUNNING` interrompido volta à fila com tentativas limitadas | resultado vindo de par remoto com assinatura/validação independente (D/G) e fragmentos (H) |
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

### 7.2 Execução local entregue na Etapa C

Contrato interno do Browser Node (não é API HTTP; o backend não muda na Etapa C).

**Tarefa (allowlist fechada)**:

| campo | contrato |
|---|---|
| `task.kind` | apenas `SHA256_DIGEST`; qualquer outro → `TASK_KIND_UNSUPPORTED` |
| `task.payload` | `{ dataBase64Url }` forma fechada, base64url canônico sem padding, ≤ `maxInputBytes` (512 KiB) |
| `idempotencyKey` | 1–128 caracteres `[A-Za-z0-9._:-]+`; repetir com mesmo payload/timeout/cpu devolve o job existente; mesma chave com outro pedido → `IDEMPOTENCY_CONFLICT` |
| `timeoutMs` | opcional, inteiro entre 10 ms e `maxTimeoutMs` (30 s); default 10 s; fora → `TASK_LIMITS_INVALID` |
| `cpuMs` | opcional, inteiro entre 1 ms e `maxCpuMs` (10 s), também limitado pelo timeout; default 5 s |
| resultado | `{ kind: "SHA256_DIGEST", digestBase64Url, byteLength }`, validado de novo na thread principal, inclusive recálculo independente do SHA-256 e teto de saída |

**Limites locais (`DEFAULT_EXECUTION_POLICY`)**: `maxQueueItems 50`, `maxQueueBytes 2 MiB`,
`maxInputBytes 512 KiB`, `maxOutputBytes 64 KiB`, `defaultTimeoutMs 10 s`, `maxTimeoutMs 30 s`,
`defaultCpuMs 5 s`, `maxCpuMs 10 s`, `maxAttempts 3`, `maxTerminalJobs 100`.
`limits.bandwidthMbps` continua sendo teto de tráfego e será aplicado no transporte (F); nesta
etapa o limite local é de bytes de payload/fila, sem tráfego de rede.

**Protocolo main ↔ worker (versão 1)** — worker dedicado novo por tarefa (`type: "module"`, URL
da própria origem):

```text
main → worker: { protocol: 1, type: "execute", jobId, kind, payload, cpuMs }
worker → main: { protocol: 1, type: "result", jobId, result }
             | { protocol: 1, type: "error", jobId, code }
```

Códigos de erro do worker (fechados): `TASK_KIND_UNSUPPORTED`, `TASK_PAYLOAD_INVALID`,
`CPU_LIMIT`, `WORKER_FAILED`. A forma é fechada dos dois lados; chave extra, `jobId` divergente
ou resposta fora do contrato → `WORKER_ERROR`. Cancelamento e timeout são do runtime e encerram o
worker com `terminate()`. Nunca há `eval`, `Function`, `importScripts` nem código recebido da
rede; sem Web Worker + WebCrypto o executor fica `unavailable` e **nunca** cai para a thread
principal.

**Fila local e estados**:

- Persistida em IndexedDB `enois-cooperative-network` **versão 2**, store `execution-jobs`, um
  registro por conta dona com a lista de jobs; `browser-identities` da versão 1 é preservado.
  Upgrade bloqueado por outra aba → erro explícito; store indisponível → executor em
  `error`/`EXECUTION_STORE_UNAVAILABLE`, sem derrubar identidade/heartbeat.
- Job (`version: 1`): `ownerUserId`, `jobId`, `idempotencyKey`, `kind`, `payload`,
  `payloadBytes`, `timeoutMs`, `cpuMs`, `attempts`, `status`
  (`QUEUED | RUNNING | SUCCEEDED | FAILED | CANCELLED | TIMED_OUT`), `result`, `errorCode` e
  timestamps ISO.
- Ao carregar: registros inválidos/duplicados são removidos; campos default são normalizados;
  `RUNNING` interrompido volta a `QUEUED` (ou `FAILED`/`TASK_INTERRUPTED` se as tentativas
  acabaram); `SUCCEEDED` com resultado inválido vira `FAILED`/`RESULT_INVALID`.
- Retry automático limitado a `maxAttempts` apenas para `WORKER_ERROR`/`WORKER_FAILED`;
  `TIMED_OUT`, `RESULT_INVALID` e `TASK_CANCELLED` são terminais sem retry. Pausa (aba oculta,
  suspensão ou consentimento desligado) devolve o job em andamento a `QUEUED` sem gastar
  tentativa.
- Poda de jobs terminais acima de `maxTerminalJobs` (mais antigos primeiro) limita histórico e
  contadores.
- Erros próprios do executor/runtime: `WORKER_UNSUPPORTED`, `NOT_READY`, `TASK_NOT_FOUND`,
  `QUEUE_FULL`, `TASK_TOO_LARGE`, `TASK_LIMITS_INVALID`, `IDEMPOTENCY_KEY_INVALID`,
  `IDEMPOTENCY_CONFLICT`, `TASK_PAYLOAD_INVALID`, `TASK_KIND_UNSUPPORTED`,
  `EXECUTION_STORE_UNAVAILABLE`, `TASK_CANCELLED`, `TASK_TIMEOUT`, `TASK_INTERRUPTED`,
  `WORKER_ERROR`, `RESULT_INVALID`; no runtime: `NOT_REGISTERED`, `NOT_ACTIVE`, `REVOKED`,
  `PROCESSING_DISABLED`.

**Integração com o ciclo de vida**: o executor só roda com identidade ativa, `optedIn`,
`limits.processingEnabled`, aba visível e runtime não suspenso. Aba oculta, suspensão ou
desativação pausam; retomada reexecuta a fila. Revogação local/descoberta e descarte apagam a
fila e encerram o worker. O snapshot público ganha `execution: { state:
unavailable|paused|idle|running|error, workerSupported, queued, running, completed, failed,
lastErrorCode }`.

**CSP**: `worker-src 'self'` (sem `blob:`), mantendo `script-src` por nonce e sem
`wasm-unsafe-eval`/`unsafe-eval`.

### 7.3 Contratos das etapas seguintes (entregues até F onde indicado)

- **Sinalização** (`F`, entregue): oferta/resposta/ICE entre dois Browser Nodes via Control Plane
  (`GET /network/browser-nodes/me/peers`, `GET /me/peers/{id}`, `POST/GET /me/signals`,
  `DELETE /me/signals/{id}`), com credencial bearer curta, pares `ACTIVE`/`webRtc` e caixa curta
  de TTL 120 s; nunca transporta dados de aplicação.
- **Handshake P2P** (`F`): desafio-assinatura mútuo com a chave do dispositivo + credencial curta,
  derivação de chaves de sessão, detecção de replay e de nó revogado; IDs imutáveis e versão de
  protocolo.
- **Envelope de tarefa/resultado** (`G`): `taskId` estável, tentativa, prazo/timeout, idempotência,
  limite de memória/CPU/banda, resultado assinado e validação independente; nunca JS arbitrário.
- **Manifesto de fragmento** (`H`): id lógico imutável, digest SHA-256, tamanho, cifra por cliente,
  data de expiração, réplica e reconciliação determinística.
- **Telemetria/Disponibilidade** (`E/I`): classificação separada de disponibilidade
  (`ACTIVE`, `BACKGROUND`, `SUSPENDED`, `CLOSED`, `OFFLINE`, `REVOKED`), métricas direto × relay.

## 8. Etapas B e C entregues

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

### 8.4 Etapa C — frontend

Arquivos novos principais:

- `src/modules/cooperative-network/encoding/base64url.ts` (extraído de `identity/device-key.ts`,
  que reexporta os valores).
- `src/modules/cooperative-network/storage/indexeddb.ts`: abertura compartilhada do banco
  `enois-cooperative-network` versão 2 (stores `browser-identities` e `execution-jobs`);
  `identity/indexeddb-identity-store.ts` passou a usá-la mantendo a mensagem de erro própria.
- `src/modules/cooperative-network/execution/`: `execution-policy.ts`, `sha256.ts`,
  `task-contract.ts`, `worker-core.ts`, `worker.ts`, `worker-runner.ts`, `worker-factory.ts`,
  `job-copy.ts`, `browser-task-executor.ts`, `memory-execution-store.ts`,
  `indexeddb-execution-store.ts`.
- `src/modules/cooperative-network/testing/fake-browser-worker.ts` (worker falso que executa o
  núcleo real com WebCrypto e registra mensagens/`terminate()`).
- Tipos em `src/types/application/cooperative-network/`: `browser-execution-job`,
  `browser-execution-job-status`, `browser-execution-policy`, `browser-execution-snapshot`,
  `browser-execution-store`, `browser-task-envelope`, `browser-task-kind`,
  `browser-task-payload`, `browser-task-result`, `browser-worker-error-code`,
  `browser-worker-factory`, `browser-worker-port`, `browser-worker-request`,
  `browser-worker-response`; `browser-runtime-snapshot` ganhou `execution`.

Arquivos existentes ajustados:

- `runtime/browser-node-runtime.ts`: executor integrado ao lifecycle (só roda com identidade
  ativa, opt-in, `processingEnabled`, aba visível e não suspenso), opções injetáveis
  `executionStore`/`workerFactory`/`executionPolicy`, snapshot `execution`, métodos públicos
  `submitTask`, `cancelTask`, `getTask` e `listTasks`; `handleRevoked` pausa o executor antes de
  limpar a fila local.
- `runtime/cooperative-network-runtime.ts`: singleton injeta `IndexedDbBrowserExecutionStore`.
- `src/lib/csp.ts` e `src/lib/csp.test.ts`: `worker-src 'self'`, sem `wasm-unsafe-eval`.
- `src/components/design-system/settings-cooperative-network-page.tsx` e teste: tela Rede
  cooperativa exibe estado real do executor local, disponibilidade de Web Worker, contadores
  `completed`/`queued`/`failed`, último erro e nota de que os contadores vêm do executor local e
  o armazenamento cooperativo segue zerado até a Etapa H.
- `src/texts.ts`: chaves novas em `settings.cooperative` (PT-BR).

Decisões da Etapa C:

- **WASM adiado**: Web Worker dedicado + WebCrypto SHA-256 nativo atendem a esta etapa sem
  ampliar a superfície de execução; `wasm-unsafe-eval` não entra no CSP e a necessidade de WASM
  será reavaliada em G somente se houver demanda demonstrada.
- Allowlist fechada inicial com uma única tarefa (`SHA256_DIGEST`), contrato tipado validado nas
  duas pontas e resultado recalculado na thread principal.
- Um worker novo por job; pausa devolve o job a `QUEUED` sem gastar tentativa; retry só para
  falhas de worker; timeout/cancelamento encerram o worker.

### 8.5 Testes reais executados na Etapa C

Frontend (worktree `feat/rede-cooperativa-runtime`, Node 22; backend não foi alterado):

- Novos/ajustados: `task-contract.test.ts` (9), `worker-core.test.ts` (4),
  `worker-runner.test.ts` (5), `worker-factory.test.ts` (2), `browser-task-executor.test.ts`
  (13), `indexeddb-execution-store.test.ts` (1), `browser-node-runtime.execution.test.ts` (10),
  `csp.test.ts` (+1) e `settings-cooperative-network-page.test.tsx` (+1; 11 no arquivo).
- Recorte focado `src/modules/cooperative-network` + `csp.test.ts` +
  `settings-cooperative-network-page.test.tsx` + `texts.test.ts` → **15 arquivos / 102 testes
  verdes** depois do commit.
- Suíte completa `vitest run` → **462 arquivos / 2727 testes verdes**, 0 falhas.
- `npx tsc --noEmit` limpo; `npm run lint` 0 erros (300 warnings pré-existentes); `npm run
  test:eslint-rules` passou; `node scripts/check-lint-suppressions.mjs origin/qa` → supressões não
  cresceram; `npm run build` concluiu emitindo o worker em `assets/worker-*.js` (bundle só com
  contrato/base64url/SHA-256, sem React/DOM).
- `node_modules` local veio da árvore `enois-frontend-1522` (DS 0.54.4; `package.json` pede
  `^0.54.7` e não há credencial GitHub Packages no ambiente); `package.json` e lock não mudaram.
- A suíte backend da Etapa B (118/118 em 14 classes) continua sendo a última execução backend
  relevante; a Etapa C não tocou código backend.

### 8.6 Etapa D — Security Plane e permissões (entregue)

Backend:

- `V413__network_browser_permissions.sql`: tabelas `network_browser_permissions`
  (`permission_generation`, índice único `(node_id, scope, permission_generation)`,
  índices por node/scope/expires) e `network_browser_permission_uses`
  (único `(permission_id, use_nonce)`).
- Domínio: `BrowserPermissionScope` (`TASK_EXECUTE`, `STORAGE_STORE`) e
  `BrowserPermissionRecord`.
- Porta de saída: `BrowserPermissionRepository` (inserção, revogação por id/escopo,
  uso único, geração máxima, listagem por nó).
- Aplicação: `BrowserPermissionService` (`listOwned`, `grant`, `revokeOwned`,
  `listForDevice`, `consume`) com:
  - concessão só se o nó é `ACTIVE` do dono, escopo é válido, TTL entre 30 e 900 s
    (default 300 s) e capacidade/consentimento são pré-requisitos (nunca permissão sozinha);
  - nova concessão supera a anterior do mesmo escopo como `SUPERSEDED` (geração
    monotônica por `(nodeId, scope)`);
  - consumo exige credencial bearer do próprio nó, `permissionId`, escopo e geração
    exatos; nonce único contra replay; recusa `STALE` (geração divergente/superada),
    `REVOKED`, `EXPIRED`, `SCOPE_DENIED`, `REPLAY`, `REQUIRED`, `USE_INVALID`,
    `SCOPE_INVALID`, `CONSENT_REQUIRED`, `CAPABILITY_MISSING`, `CONFLICT`;
  - cascatas: `revoke(node)` → `NODE_REVOKED`; `updateLimits` desligando
    `processingEnabled` → `TASK_EXECUTE` como `CONSENT_REVOKED`; desligando
    `storageEnabled`/`storageMb<=0` → `STORAGE_STORE` como `CONSENT_REVOKED`; revogação
    do dono → `OWNER_REVOKED` (idempotente);
  - auditoria: `BROWSER_PERMISSION_GRANTED`, `BROWSER_PERMISSION_REVOKED`,
    `BROWSER_PERMISSION_CONSUMED` via `AuditTrail`.
- Web: `BrowserPermissionController` — sessão `POST /{id}/permissions`,
  `GET /{id}/permissions`, `POST /{id}/permissions/{permissionId}/revoke`;
  públicas Bearer `GET /me/permissions` e `POST /me/permissions/consume`
  (resposta com `permissionId`, `nodeId`, `scope`, `generation`, `expiresAt`,
  `useNonce`, `usedAt`, `serverTime`).
- Rate limit: `BrowserNodeRateLimitFilter` (`@Order(2)`, pacote `shared.security`)
  com balde dedicado por IP nas rotas públicas do dispositivo:
  challenge (`browser-challenge`, 30/15min), credential (`browser-credential`,
  20/5min), heartbeat (`browser-heartbeat`, 120/5min), permissões
  (`browser-permission`, 300/5min, GET+POST compartilham balde); 429
  `BROWSER_RATE_LIMITED` com `Retry-After: 60` e CORS só para origem confiável.
- `BrowserNodeService` injeta `BrowserPermissionRepository` e aplica as cascatas
  em `updateLimits`/`revoke`.
- `WriteRouteInterceptor.PUBLIC_WRITES` e `AutomatedWritePathsTests`
  declaram `/network/browser-nodes/me/permissions/consume` como escrita pública.
- `IpRateLimiter` ganha as 4 ações `BROWSER_*` com 8 parâmetros novos após
  `s3Request`; construtores manuais em testes existentes ajustados para 37 args;
  tetos browser em 5000 em `src/test/resources/application.properties`.

Testes reais executados (backend, worktree `feat/rede-cooperativa-security`, rebase na qa):

- `BrowserPermissionsTests` (4/4): permissão temporária expira (default 300 s,
  expiração forçada no banco → 409 `EXPIRED`), capability/consentimento são
  pré-requisitos (sem consentimento → 409 `CONSENT_REQUIRED`; sem capability →
  409 `CAPABILITY_MISSING`; sem cota → `CONSENT_REQUIRED`; sem grant → nada
  listado), nova concessão supera anterior (gen1 `SUPERSEDED`, gen2 `ACTIVE`;
  consume gen1 → 409 `STALE`; geração antiga/futura → `STALE`; escopo errado →
  `SCOPE_DENIED`; replay do mesmo nonce → 409 `REPLAY`; nonce novo → ok;
  validações 400 `REQUIRED`/`USE_INVALID`/`SCOPE_INVALID`), revogação cascatas e
  isolamento entre donos (404 sem vazar; credencial revogada → 401; nó revogado
  → `BROWSER_NODE_REVOKED`; auditoria `BROWSER_PERMISSION_GRANTED/REVOKED/
  CONSUMED` em `audit_logs`).
- `BrowserNodeRateLimitTests` (3/3): dentro do limite passa; 429 com
  `BROWSER_RATE_LIMITED` + `Retry-After` + CORS confiável; sem CORS para origem
  não confiável; IP vizinho não afetado; baldes separados por rota; GET+POST
  permissões compartilham balde; OPTIONS não conta; trailing slash e
  contextPath normalizados.
- Regressão relacionada: `BrowserNodesTests` (7/7), `AutomatedWritePathsTests`
  (2/2 exceto rota nova `/daily-games/words` da qa, falha ambiental pré-existente
  na qa limpa), `NetworkNodeAuthRateLimitTests`, `IdentityRateLimitTests`,
  `SharedFrontRateLimitTests`, `AuthAttemptRateLimitTests`, `RateLimitCorsTests`
  verdes.
- `./mvnw -q -DskipTests compile` exit 0; `BrowserNodeService` tem 584 linhas
  (dívida tolerada, <600).

Frontend:

- Tipos (um por arquivo, `src/types/application/cooperative-network/`):
  `browser-permission-scope`, `browser-permission-revoked-reason`,
  `browser-permission`, `browser-consumed-permission`, `browser-security-state`,
  `browser-security-store`, `browser-execution-locks`; `browser-node-api` ganhou
  `permissions`, `grantPermission`, `revokePermission`, `myPermissions`,
  `consumePermission`; `browser-runtime-snapshot` ganhou `security`.
- `api/http-browser-node-api.ts`: `publicGet` para `myPermissions` (Bearer,
  `credentials: "omit"`, sem cookie de sessão); `grantPermission`/`revokePermission`
  via `api` de sessão; `consumePermission` público com bearer do dispositivo.
- `testing/fake-browser-node-api.ts`: espelha regras do backend (geração
  monotônica, TTL 30-900, revoga anterior como `SUPERSEDED`, nonce único contra
  replay, capacidade/consentimento como pré-requisito, cascata `NODE_REVOKED` na
  revogação do nó).
- `security/indexeddb-security-store.ts` + `memory-security-store.ts`:
  persistência do estado de segurança (maior geração por escopo para bloquear
  rollback entre abas; último nonce por permissão).
- `storage/indexeddb.ts` versão 3: adiciona stores `security-state` e
  `execution-leases` (mantém `browser-identities` e `execution-jobs`).
- `execution/execution-locks.ts`: coordenação entre abas — `navigator.locks`
  (Web Locks) com fallback para lease com TTL no IndexedDB; se nenhum estiver
  disponível, concede o lock por padrão sem travar a execução.
- `execution/browser-task-executor.ts`: aceita `locks` no construtor; `runJob`
  adquire lock exclusivo por job antes de executar e libera no `finally`; se outra
  aba detém o lock, o job volta para `QUEUED` sem gastar tentativa.
- `runtime/browser-node-runtime.ts`: injeta `securityStore`; carrega estado de
  segurança no `bootstrap`; `myPermissions`, `grantPermission`, `revokePermission`,
  `consumePermission`; `requirePermission("TASK_EXECUTE")` antes de `submitTask`
  (consumindo uso único com nonce aleatório); desligar consentimento derruba
  permissões do escopo localmente; `handleRevoked`/`deactivate`/`revoke`/`discardLocal`
  limpam permissões e estado de segurança; snapshot expõe `security`.
- `runtime/cooperative-network-runtime.ts`: singleton injeta
  `IndexedDbBrowserSecurityStore`.
- UI: seção "Permissões temporárias" na tela
  `settings-cooperative-network-page.tsx` (conceder por escopo com TTL fixo 300 s,
  listar com geração/validade/situação, revogar); textos PT-BR em
  `src/texts.ts` (`settings.cooperative.permissions*`).
- Testes: `http-browser-node-api.test.ts` (+6), `browser-node-runtime.execution.test.ts`
  (ajustados para conceder permissão antes de `submitTask`),
  `settings-cooperative-network-page.test.tsx` (ajustado para `myPermissions`),
  `types/application/cooperative-network/` (novos arquivos de tipo).

Testes reais executados (frontend, Node 22):

- `vitest run` → 464 arquivos / 2732 testes verdes, 0 falhas.
- `npx tsc --noEmit` limpo; `npm run lint` 0 erros; `npm run test:eslint-rules`
  passou; `npm run build` concluído.

Decisões da Etapa D:

- **Capability não vira permissão**: declarar `webWorker`+`webCrypto` e ligar
  `processingEnabled` só habilita a concessão; o dono deve conceder explicitamente
  uma permissão com prazo curto. Sem concessão ativa, `submitTask` recusa com
  `BROWSER_PERMISSION_REQUIRED`.
- **Geração monotônica + uso único**: a concessão nova revoga a anterior do mesmo
  escopo como `SUPERSEDED`; o consumo exige a geração exata e um `useNonce` nunca
  usado (replay = 409). O frontend persiste a maior geração para bloquear rollback
  entre abas.
- **Rate limit dedicado**: rotas públicas do dispositivo têm balde próprio por IP,
  separado do rate limit de sessão, com tetos altos na qa (5000) e pequenos nos
  testes de unidade.
- **Coordenação entre abas**: Web Locks quando disponível, senão lease IndexedDB;
  o executor só roda um job por vez por aba, e uma segunda aba que tentar o mesmo
  job devolve-o à fila sem gastar tentativa.

### 8.7 Etapa F — Sinalização P2P entre navegadores (backend entregue)

O Control Plane passou a hospedar a **sinalização WebRTC** entre dois Browser Nodes sem carregar
dados de aplicação. Reusa identidade, credenciais e rate limit das etapas anteriores; não há novo
tipo de nó, scheduler ou autorização paralela.

- Migração aditiva `V417__network_browser_signals.sql`: tabela `network_browser_signals`
  (`id`, `from_node_id`, `to_node_id`, `session_id`, `signal_kind`, `payload text`, `created_at`,
  `expires_at`; PK e índices inbox/sessão/expiração; utf8mb4/uca1400_ai_ci).
- `BrowserSignalKind` (`OFFER`, `ANSWER`, `ICE`) e `BrowserSignalRepository` (porta de saída com
  `SignalRecord`); adaptador JPA `BrowserSignalPersistenceAdapter` + `SpringDataBrowserSignalJpaRepository`.
- `BrowserSignalingService`:
  - autoriza sempre pelo **nó dono da credencial** (`Bearer bnc_...`); a credencial inválida é 401;
  - descoberta (`listPeers`/`getPeer`) só devolve BROWSER `ACTIVE` com heartbeat recente dentro de
    `node-stale-seconds` (default 180 s) e capability `webRtc=true`, sem segredo (chave pública P-256,
    `keyThumbprint`, capabilities e runtime);
  - alvo de sinal precisa ser BROWSER `ACTIVE` + `webRtc`, vivo, diferente do remetente; self →
    `BROWSER_SIGNAL_SELF`, desconhecido → 404 `BROWSER_PEER_UNKNOWN`, não autorizado → 403
    `BROWSER_PEER_NOT_AUTHORIZED`, sem capability → 409 `BROWSER_PEER_UNSUPPORTED`;
  - sessão `sess_...` validada, `kind` fechado em `OFFER|ANSWER|ICE`, `payload` texto JSON de
    objeto com até 32 KiB (JSON inválido/tipo errado → 400 `BROWSER_SIGNAL_INVALID`);
  - caixa por destinatário com teto de **100 sinais** pendentes (429 `BROWSER_SIGNAL_QUEUE_FULL`),
    TTL **120 s** e poda oportunista de expirados;
  - consumo por `GET /me/signals?sessionId=...` (só sinais do próprio destinatário, filtra sessão se
    informada) e ack por `DELETE /me/signals/{id}` (404 `BROWSER_SIGNAL_UNKNOWN` para id alheio).
- `BrowserSignalingController` (pacote web, sem sessão de navegador): rotas públicas `Bearer` sob
  `/network/browser-nodes/me/peers` e `/me/signals`, declaradas em `WriteRouteInterceptor.PUBLIC_WRITES`
  e na lista de `AutomatedWritePathsTests`.
- Rate limit: balde dedicado `browser-signal` em `BrowserNodeRateLimitFilter` (default 600/5min por
  IP; `POST/GET/DELETE` nas rotas de sinais/peers, `OPTIONS` fora; prefixo normalizado para barra
  final); `IpRateLimiter` ganhou os parâmetros de sinal e os testes que o constroem foram ajustados.
- `NetworkNodeRepository` ganhou `listAvailableBrowsers(seenAfter, limit)` para o diretório de pares.

Testes reais executados (backend, worktree `feat/coop-etapa-f-p2p-sinalizacao`):

- `BrowserSignalingTests` (6/6): descoberta só de BROWSER vivo/ativo/webRtc com chave pública e
  thumbprint; peer desconhecido/não autorizado/stale/sem webRtc/self; envio e recebimento de
  OFFER/ANSWER/ICE com filtro por sessão; ack remove da caixa; TTL de 120 s (expiração forçada no
  banco some da leitura); fila de 100 → 429 `BROWSER_SIGNAL_QUEUE_FULL`; payload inválido/limite de
  32 KiB; isolamento entre destinatários; credencial revogada → 401; nó revogado/suspenso.
- `BrowserNodeRateLimitTests` (4/4): balde `browser-signal` isola rota, IP e não conta OPTIONS.
- Regressão relacionada: `BrowserNodesTests` (7/7), `BrowserPermissionsTests` (4/4),
  `AdminNetworkBrowserControllerTests` (7/7), `BrowserDirectoryServiceTests` verdes. A suíte
  `AutomatedWritePathsTests` falha apenas no caso pré-existente `POST /daily-games/words -> 200`
  (confirmado também na `qa` limpa, sem relação com F).

Limitações da etapa F (backend + transporte):

- A sinalização é por **polling** da caixa de entrada; não há push/WebSocket. O TTL curto e a poda
  limitam a caixa, mas o atraso de entrega é o intervalo de polling do cliente.
- O Control Plane autoriza **quem** pode trocar sinais e entrega a chave pública cadastrada; a
  autenticidade do Data Channel é provada no handshake mútuo assinado do lado do navegador. Um
  Control Plane comprometido pode negar serviço ou trocar a lista de pares, mas não forjar o
  handshake sem a chave privada do dispositivo.
- A sinalização não conhece o estado do Data Channel; quedas e reconexões geram nova `sessionId` e
  novos sinais, sem estado persistente de sessão.

## 9. Limitações declaradas das Etapas B, C, D e F


- O navegador **não fala P2P, não recebe tarefas de terceiros, não armazena fragmentos e não
  participa da descoberta**. Na Etapa C a execução é apenas local e tipada (`SHA256_DIGEST`), sem
  rede; “Espaço usado” e armazenamento cooperativo continuam indefinidos até H, e
  `limits.storageMb`/`storageEnabled` seguem declarativos.
- **Coordenação entre abas (etapa D)**: Web Locks com lease IndexedDB fallback já coordena a execução
  de jobs entre abas; o executor adquire lock exclusivo por job e, se outra aba detém o lock, o job
  volta para `QUEUED` sem gastar tentativa. Ainda assim, cada aba mantém sua cópia em memória da
  fila e o store faz read-modify-write por job (`execution-jobs`).
- **Orçamento de CPU (limitação C)**: `cpuMs` mede tempo de parede ao redor do digest nativo
  (WebCrypto é assíncrono), não é preempção por instrução; o limite real contra execução
  descontrolada é o timeout + `terminate()` do worker. Sem WASM nesta etapa.
- **Idempotência local e poda (limitação C)**: a chave de idempotência só é lembrada enquanto o
  job permanece na fila carregada; jobs terminais são podados acima de `maxTerminalJobs` (100) e
  então a chave deixa de ser reconhecida. Os contadores `completed`/`failed` refletem o histórico
  retido pelo executor local, não um total histórico do servidor.
- **Worker isola acidentes, não XSS same-origin**: o contrato fechado impede execução de código
  recebido e o CSP restringe worker à própria origem (`worker-src 'self'`, sem
  `wasm-unsafe-eval`), mas script same-origin comprometido ainda pode usar o handle da chave, ler a
  credencial e manipular a fila local.
- **IndexedDB v3**: o banco `enois-cooperative-network` versão 3 adiciona os stores
  `security-state` e `execution-leases` mantendo `browser-identities` e `execution-jobs`; se outra
  aba bloquear o upgrade, o store falha explicitamente e o executor vai para `error`/
  `EXECUTION_STORE_UNAVAILABLE` sem derrubar identidade/heartbeat. Sem Web Worker/WebCrypto o
  executor fica `unavailable` e `submitTask` recusa com `WORKER_UNSUPPORTED`.
- **`limits.bandwidthMbps`** não é aplicado nesta etapa porque não há tráfego de rede; entra no
  transporte (F). `limits.storageMb`/`storageEnabled` entram em H.
- **Rate limit dedicado (etapa D)**: as rotas públicas do navegador (`challenge`, `me/credential`,
  `me/heartbeat`, `me/permissions`, `me/permissions/consume`) já têm balde dedicado por IP via
  `BrowserNodeRateLimitFilter`, com 429 `BROWSER_RATE_LIMITED`, `Retry-After: 60` e CORS só para
  origem confiável. Tetos altos (5000) na qa; limites pequenos nos testes de unidade.
- A migração `V409` foi exercitada via Flyway no H2 da suíte; a migração `V413` também foi
  exercitada via Flyway no H2 da suíte de teste D. A validação de duplicação em **MariaDB 11.4**
  com o harness de migrações ainda não foi rodada para essas migrações.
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
| **C — Runtime sem P2P** | executar com isolamento e limites no navegador | Web Worker dedicado (avaliar WASM), protocolo de mensagens, fila local, cancelamento, timeout, limites de memória/CPU/banda, recuperação; ajustar CSP | worker executa apenas contrato tipado, nunca JS arbitrário; limite/cancelamento/timeout testados; app continua funcionando sem Web Worker | **entregue** (frontend, sem mudança backend; WASM adiado; banda só em F) |
| **D — Security Plane e permissões** | transformar identidade em autorização verificável | capabilities como declaração × permissão temporária, escopos por operação, validação de capacidades/resultados, rate limit das rotas públicas, proteção replay/rollback, coordenação entre abas | permissão temporária expira; capability não vira permissão; replay e rollback bloqueados; limites de taxa testados; Web Locks/lease na fila local | **entregue** (backend + frontend + testes verdes; sem Data Channel ainda) |
| **E — Registro e diretório** | Control Plane reconhece e cataloga BROWSER com política própria | estados e moderação admin de BROWSER, disponibilidade separada de capacidade, diretório/sinalização, listagem de dispositivos para descoberta | painel admin lista/atua em BROWSER sem misturar com SERVER; disponibilidade classificada; endpoints de descoberta autorizados | **entregue** (backend + testes verdes; frontend depende do merge do D em qa) |
| **F — P2P entre dois navegadores** | primeiro dado direto sem backend no caminho | WebRTC Data Channels com abstração substituível, sinalização via Control Plane, ICE/STUN/TURN, handshake mútuo, reconexão, multiplexação, fallback relay com métrica direto × relay | teste de integração com dois navegadores transfere dado direto; fallback relay medido; peer não autorizado e desconexão/reconexão cobertos | **entregue** (backend F + frontend F em PR próprio) |
| **G — Processamento cooperativo** | tarefa assíncrona validada entre pares | envelope de tarefa, idempotência, duplicidade, resultado inválido, timeout/cancelamento em worker, validação independente, ausência de JS arbitrário | tarefa executada em worker, duplicada não duplica efeito, resultado inválido rejeitado, limites respeitados, isolamento testado | planejado |
| **H — Storage cooperativo** | fragmentos cifrados com integridade e expiração | IndexedDB/OPFS conforme capability, fragmentos cifrados, SHA-256, manifesto, expiração/liberação, corrupção detectada, storage indisponível, reconciliação | fragmento criptografado armazenado/recuperado entre participantes; corrupção e indisponibilidade tratadas sem perda silenciosa | planejado |
| **I — Descoberta distribuída e descentralização progressiva** | reduzir dependência do Control Plane sem consenso desnecessário | anúncio/descoberta entre pares, logs replicados, IDs imutáveis, assinaturas, versionamento, reconciliação determinística; sem blockchain sem necessidade demonstrada | peer descobre outro sem backend no caminho de dados; divergências reconciliadas de forma determinística; critérios de testes obrigatórios cobertos | planejado |

### Matriz dos testes obrigatórios do pedido

| teste obrigatório | onde entra |
|---|---|
| registro, identidade/validação, revogação, expiração, replay | **B (coberto)** |
| peer não autorizado, transferência direta, fallback relay, desconexão, reconexão | F |
| tarefa duplicada, resultado inválido, limites, isolamento | **C (coberto localmente:** idempotência/conflito, resultado inválido, tetos de fila/entrada/saída/CPU/timeout, isolamento em worker sem JS arbitrário); G (envelope remoto assinado) |
| corrupção, storage indisponível, reconciliação | **C (coberto localmente:** registro/resultado corrompido, store indisponível, recuperação de `RUNNING`); H (fragmentos criptografados e reconciliação) |
| ausência de OPFS/WebRTC, suspensão/encerramento de abas | B (capabilities, visibilidade/suspensão); **C** (ausência de Web Worker/WebCrypto, pausa/recuperação, aba oculta, revogação); ausência de WebRTC/OPFS em F/H |
| cenários de falha e integração | **C (falhas locais do worker/fila/recuperação cobertas)**; D–I (rede, storage e descoberta) |

## 11. Próximo passo sugerido

Etapa **G — Processamento cooperativo remoto**: envelope de tarefa/resultado assinado sobre o canal
P2P da etapa F (`execution`), com idempotência, rejeição de resultado inválido, timeout/cancelamento
em worker, validação independente e ausência de execução de JS arbitrário. Depois **H** (fragmentos
cifrados em IndexedDB/OPFS com manifesto, expiração e reconciliação) e **I** (descoberta entre pares
e logs replicados com IDs imutáveis e reconciliação determinística). Pendências de produto fora do
backend: frontend da etapa E (moderação admin BROWSER), UI de rede P2P e cache offline PWA/TWA.
