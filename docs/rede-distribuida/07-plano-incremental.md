# 07 — Plano incremental

Cada fase entrega algo **funcional, testável e utilizável**. Nada de meio-corte. A ordem respeita
dependência real: não existe scheduler antes de existir nó, não existe contingência antes de existir
modo operacional.

Tudo vive na branch de longa duração `feat/rede-distribuida`, criada de `origin/qa`. **Nada vai para
`qa` até o plano estar completo.**

## Fase 1 — Fundação

**Entrega:** o Énóis sabe o que é um nó, autentica um nó e revoga um nó.

| item | critério de aceite |
|---|---|
| tabelas `network_nodes`, `network_node_keys`, `network_provision_tokens` | migração nova, aditiva, idempotente, aplicada duas vezes em MariaDB 11.4 |
| módulo `network/` hexagonal | mesmo formato de `feed`, `media`, `outbox` |
| API key por nó gerada na tela de admin | `POST /admin/network/nodes/{id}/keys`; chave aparece uma vez; só hash no banco; teste cobre emissão, uso, revogação e rotação |
| token de provisionamento de uso único | segundo uso recebe 409; expirado recebe 400 |
| enroll | nó passa a existir com estado `PENDING_APPROVAL` |
| aprovação manual | admin aprova; estado vira `ACTIVE`; auditoria registrada |
| heartbeat | `POST /network/nodes/heartbeat` atualiza `last_seen_at` e capacidade observada |
| revogação | próxima requisição do nó recebe 401/403; nada mais executa |
| painel mínimo | lista de nós, estado, último heartbeat, botões de aprovar/suspender/revogar/gerar chave |
| primeiro `NODE_WORKER` | conecta, autentica, faz heartbeat, recebe tarefa trivial e devolve resultado |

**Prova:** teste de integração que sobe um nó falso (cliente HTTP), faz enroll, aprova, heartbeat,
recebe tarefa e devolve resultado; e outro que revoga no meio e exige o corte. Migração validada
duas vezes com dado antigo preservado.

**Não entra:** scheduler, fila distribuída, TLS real, painel completo.

## Fase 2 — Processamento distribuído

**Entrega:** tarefas rodam fora da infraestrutura principal, sem duplicar efeito.

| item | critério de aceite |
|---|---|
| scheduler como handler do outbox | reusa claim, backoff, DLQ e métrica; nenhum sistema paralelo |
| seleção de nó | usa capacidade observada, latência, saúde, perfis e `dataClass` |
| `taskId` estável + `attempt` | mesma tarefa redistribuída não duplica efeito no destino |
| retry com backoff exponencial + jitter | teste com falha programada mostra o intervalo crescente |
| DLQ | tarefa que esgota tentativas fica visível no painel com o erro |
| limites de concorrência por nó | nó não recebe mais do que declarou/observou — **entregue** (a rodada desconta o que já designou; antes, doze tarefas iam todas para um nó de quatro núcleos, porque cada escolha relia o heartbeat) |
| cancelamento e timeout | tarefa vencida não executa; resultado tardio é descartado |
| detecção de tarefa abandonada | claim expirado volta para a fila |
| controle de sobrecarga | sobrecarga vira `HIGH_LOAD`, medido |
| **teste de carga: a distribuição aumenta a capacidade de atendimento** | mesma carga e mesmo limite por nó, uma rede de um nó e uma de dois nós: a de dois atende o dobro, medido em tarefas concluídas — **entregue (R112)**: `NetworkLoadTests` mede a **vazão do ciclo real** (enfileirar → designar → `GET /network/tasks/next` → `POST /network/tasks/{id}/result`), não a soma de vagas declaradas — contar vagas provaria que a conta fecha, e o critério do contrato é quantas tarefas a rede **serve**. Nó de 4 núcleos atende **4** tarefas por rodada; dois nós de 4 núcleos atendem **8**, com a mesma carga; a carga inteira sai sem duplicar nem perder tarefa (soma de `attempt` = carga, `DONE` distinto = carga); sob sobrecarga (20 tarefas, 2 nós) cada rodada atende exatamente a capacidade e o resto fica `PENDING`, porque capacidade maior não pode ser fila empurrada para o nó cheio. Nenhum tempo é medido: milissegundos de um MockMvc em H2 diriam mais sobre a máquina de teste do que sobre a rede, e o critério é contagem |

**Prova:** teste que derruba o nó no meio da tarefa e mostra a redistribuição sem duplicar; contagem
de execução igual a 1 por efeito.

## Fase 3 — Infraestrutura distribuída

**Entrega:** tráfego e mídia podem ser servidos por nós.

| item | critério de aceite |
|---|---|
| **broadcast entre instâncias** (pré-requisito) | `MessageStreamHub` funciona com duas instâncias; cache invalida em todas — **entregue** (tabela de sinais com polling por instância, [ADR-007](../adr/ADR-007-broadcast-entre-instancias-por-tabela.md), V307): a escrita atendida numa instância limpa o cache dela e grava o sinal na mesma transação do efeito; cada instância lê `where seq > posição and origin_instance <> eu`, entrega no próprio estado (limpar cache, avisar o stream) e anuncia presença em `network_instance_readers`; sinal perdido é coberto pelo TTL e pelo reconnect. **Prova em duas camadas**: `InstanceBroadcastTests` exercita o consumidor desta instância (stream recebe o aviso da outra, cache limpa, chave única evita o resto, o próprio sinal não se reentrega); `TwoInstancesBroadcastTests` sobe um <b>segundo</b> emissor + poller + cache de verdade sobre a mesma tabela e fecha o lado que a simulação não cobria — a emissão de produção (`CacheInvalidator`) limpa em A, o sinal sai com o id de A, o poller de B limpa em B; instância não entrega o próprio sinal; cada poller registra a própria posição |
| `NODE_EDGE` | entrega conteúdo público com versão; nunca decide autorização de usuário — **parcial**: **gateway HTTP opcional entregue** (`node-gateway.py`, ADR-022): processo separado atrás do profile `gateway`, TLS obrigatório com o certificado do nó, só serve `GET|HEAD /gateway/content/{kind}/{id}` de `PROFILE`/`COMMUNITY` com `.version` e `.confirmed` iguais (marca gravada só após `/synced`), rate limit e bind padrão em loopback; o loop de tarefas continua pull-only; o cache está entregue no nó **e alimentado** (`node-runtime.sh` executa `EDGE_CACHE` consumindo `GET /network/content/changes`, baixa só o que mudou pelo mesmo `/network/content/{kind}/{id}`, guarda corpo+versão em `$NODE_HOME/edge/`, confirma `/synced`, trata `reset=true` como recarga do zero e 404 como remoção; o produtor existe em dois caminhos — `POST /admin/network/nodes/{id}/edge-cache` para o pedido imediato e `EdgeCacheWorker` a cada 2 min para todo nó de borda sem pedido aberto — e a tarefa nasce **com alvo**, `network_tasks.target_node_id` V316, porque o cursor é do disco daquele nó: alvo é filtro no despacho, então nó alvo fora dos candidatos deixa a tarefa na fila em vez de a mandar para o nó errado); **entrega entregue e verificada**: `EDGE_DELIVER` é a prova de que aquele nó entrega aquele conteúdo **agora** — não um ouvinte HTTP, porque o nó não expõe porta e o modelo é pull. O nó revalida com `?version=`, baixa o corpo quando a origem está à frente, grava **antes** de confirmar, reconfirma `/synced` e responde `{"kind","contentId","version","contentHash","deliverable","source"}`; versão positiva sem confirmação prévia é recusada, e versão/hash diferentes do snapshot do próprio nó viram `EDGE_DELIVER_MISMATCH` |
| `NODE_MEDIA` | transcode executa no nó; resultado verificado por hash e tamanho — **entregue**: o Control Plane já fixava a origem (tamanho/hash) e media o resultado recebido; o nó agora executa de fato a receita do `MediaTranscodeSpec` e devolve o arquivo (ver linha do instalador). **Miniatura entregue** (`MEDIA_THUMBNAIL`): `MediaThumbnailSpec` fixa a receita (JPEG até 320 px, primeiro quadro, demuxer fixo por tipo), o Control Plane mede o resultado no staging (`/network/media/{id}/thumbnail/source` e `/thumbnail/result`, tabela `network_media_thumbnails` V422) e recusa declaração divergente/arquivo idêntico à origem; o runtime baixa a origem designada, roda ffmpeg e declara o medido |
| cache distribuído | só conteúdo público; mutável com TTL curto e invalidação por evento — **entregue** (feed de mudanças V312: `GET /network/content/changes` com cursor `seq` monotônico, linha gravada na mesma transação da versão, poda em lote, cursor atrás da janela recebe `reset=true`) |
| balanceamento | nó com latência/erro perde prioridade; remoção temporária — **entregue** (saúde medida em `network_nodes`, filtro + ordem no scheduler, janela que expira sozinha, `NETWORK_NODE_QUARANTINED`/`RELEASED` na auditoria; **nota de carga por tarefa** com vagas, CPU, memória, disco, velocidade do disco, banda e saúde — `NodeLoadScorer` —, disco livre zero barrando tarefa que grava disco, claims em voo ocupando vaga no despacho e no modo, trava de linha dos candidatos coordenando instâncias concorrentes do Control Plane, e capacidade efetiva por `DataClass` no modo e no painel) |
| réplicas de leitura | projeção com `sourceVersion`; allowlist explícita; nunca tabela crua — **entregue** (`GET /network/replica/{kind}` enumera por chave `(criado em, id)`, devolve o @ do perfil e o id da comunidade; o corpo vem do mesmo `/network/content/{kind}/{id}`; allowlist `PROFILE`+`COMMUNITY` versionada no código; filtro da vitrine aplicado em lote; `NODE_READ_REPLICA` e `NODE_LOCAL` leem, `NODE_EDGE` não enumera; **o lado do nó também está entregue**: `node-runtime.sh` executa `READ_QUERY` percorrendo o catálogo por cursor, lendo só o que mudou com `?version=`, guardando corpo+versão em `$NODE_HOME/replica/` e confirmando `/synced`; 404 na origem descarta o guardado em vez de servir o que a vitrine esconde) |
| reconciliação | divergência vira alerta `SYNC_DIVERGENCE` — **entregue**, inclusive sem depender de o nó pedir (varredura periódica) |

**Prova:** transcode real em nó; comparação do resultado com o local; teste de balanceamento
removendo nó doente; teste de broadcast com duas instâncias.

## Fase 4 — Contingência local

**Entrega:** a infraestrutura do Énóis absorve pico com `NODE_LOCAL`.

| item | critério de aceite |
|---|---|
| `NODE_LOCAL` | perfil próprio, prioridade de escalonamento — **entregue**: o perfil já aceitava todo tipo e toda classe de dado (permissão existia); o que faltava era o ordenador, que ignorava a origem. Agora `choose()` prefere o nó local **entre os saudáveis**, depois do filtro de degradação e antes da folga: aplicada depois da folga, a prioridade só valeria quando o local já fosse o mais vago, ou seja, nunca no caso que importa (todos com vaga). O local continua sujeito a todos os filtros — vivo, não removido, com vaga, não saturado — e não ganha tipo de tarefa nenhum |
| modos operacionais | `NORMAL`/`HIGH_LOAD`/`DEGRADED`/`EMERGENCY`/`RECOVERY` com critérios medidos — **entregue**: `GET`/`POST /admin/network/mode`, motivo obrigatório, auditoria com ator/modo anterior/motivo, `RECOVERY` termina por número, despacho obedece ao modo e o heartbeat devolve `mode`/`acceptTasks`; **capacidade efetiva por classe de dado**: a fila pendente é contada por (tipo, `DataClass`) e a capacidade só soma vagas de nós que aceitam a classe (INTERNAL/PERSONAL só em `NODE_LOCAL`), zerando quando algum par tipo×classe não tem nó capaz; a mesma conta sai em `GET /admin/network/mode/capacity` e no campo `effectiveCapacity` do dashboard |
| escalonamento automático | transição registrada em auditoria com o número que a motivou — **entregue** (já existia para `NORMAL`/`HIGH_LOAD`; a saída de `RECOVERY` usa o mesmo número) |
| failover | função preparada assume quando a principal cai — **fase 6** para a parte distribuída: `TaskType` já declara que `NODE_EMERGENCY` não recebe tarefa até lá, porque preparar a função é diferente de autorizá-la. A parte local (o `NODE_LOCAL` absorver o pico) está entregue acima |
| recuperação gradual | drenagem sem derrubar o que está em andamento — **entregue**: suspender/quarentenar/revogar devolve à fila, na hora, o que estava designado ao nó (`findOnNonOperatingNodes` junta com `network_nodes` e pega `status <> 'ACTIVE'`). Antes, a tarefa esperava o claim vencer — dois minutos no padrão — por um nó que já não autentica. A varredura do scheduler drena **antes** de designar; o resultado do nó drenado, se chegar, é descartado pela regra de tentativa/status que já existia |

**Prova:** simulação de carga que entra em `HIGH_LOAD`, manda tarefa para o local, normaliza e drena;
o teste exige a ordem das transições.

## Fase 5 — Rede cooperativa

**Entrega:** terceiros autorizados entram, instalam e operam sozinhos.

| item | critério de aceite |
|---|---|
| onboarding externo | fluxo completo do token de provisionamento até `ACTIVE` — **parcial**: `POST /network/participant/join` (o participante solicita pela própria interface; token de uso único com o dono forçado à sessão, perfis negociados na aprovação, limite de 3 tokens vivos por conta, auditado `NODE_JOIN_REQUESTED`) → `enroll` → aprovação → `GET /network/nodes/me/config` assinado (Ed25519) estão entregues; o instalador está em `deploy/node-runtime/` (linha seguinte) |
| instalador | Docker Compose + script Linux; health check; atualização; rollback; backup de config; diagnóstico — **parcial**: enrol de três passos (`deploy/node-runtime/`: enroll → `--set-key` → `--start`), compose endurecido (`read_only`, `cap_drop: ALL`, `no-new-privileges`, limites, sem porta/socket), diagnóstico `node-doctor.sh` (PASS/WARN/FAIL, cenários em `scripts/tests/node-runtime-test.sh`), **backup da identidade entregue** (`install.sh --backup` arquiva node.json + api-key + pinning-key num tar.gz 600 com o nodeId no nome; `--restore` devolve em máquina nova, recusa pisa identidade existente e o nó restaurado autentica com a mesma identidade), **loop de execução entregue** (`node-runtime.sh`: heartbeat → drena sem pedir em modo sem despacho → config assinada conferida contra o pino → poll → executa só `allowedTasks`, recusa o resto com `TASK_NOT_ALLOWED` → resultado com a tentativa vigente), **pino TOFU entregue** (o pino da config assinada é gravado no enroll quando a config já tem `publicKey`, ou no primeiro `--start` com credencial provada — e nunca re-pinado depois, nem com o CP devolvendo chave rotacionada; sem pino o executor recusa toda config com instrução, e o doctor aponta o remédio), **executor de mídia entregue** (`node-runtime.sh` executa `MEDIA_TRANSCODE` e `MEDIA_THUMBNAIL` de verdade: baixa a origem designada, roda a receita do `MediaTranscodeSpec`/`MediaThumbnailSpec` — mesmos filtros/encoders/threads/formatos, `-protocol_whitelist file`, faststart no mp4 — envia o resultado e declara as medidas que o Control Plane devolveu ao medir o arquivo; falha com código próprio: `TASK_EXECUTOR_MISSING`, `TASK_PAYLOAD_INVALID`, `TRANSCODE_FAILED`/`THUMBNAIL_FAILED`; o rascunho vai para o volume do nó, não para o tmpfs de 64 MB de /tmp; tipo autorizado sem executor falha explícito com `TASK_EXECUTOR_UNSUPPORTED` em vez de postar `DONE` com eco, e só `ASYNC_JOB` mantém o eco de ciclo de vida; 270 asserções em `scripts/tests/node-executor-test.sh`), **executor de cache de borda entregue** (`node-runtime.sh` executa `EDGE_CACHE` consumindo o feed de mudanças: baixa só o que mudou, guarda corpo+versão em `$NODE_HOME/edge/`, confirma `/synced`, `reset=true` descarta o cache e recomeça do zero, 404 descarta a entrada, cursor só avança com a entrada em disco), **executor de entrega entregue** (`node-runtime.sh` executa `EDGE_DELIVER` revalidando a entrada com `?version=`, baixando o corpo quando a origem está à frente e gravando antes de confirmar, reconfirmando `/synced` para o veredicto atestar o estado atual; 404 descarta a entrada e devolve `deliverable:false` com `CONTENT_GONE`; o Control Plane compara o veredicto com o snapshot do nó e recusa `EDGE_DELIVER_UNCONFIRMED`/`EDGE_DELIVER_MISMATCH`; 163 asserções em `scripts/tests/node-executor-test.sh`), **executor de API entregue (R108)** (`node-runtime.sh` executa `API_REQUEST` de verdade: o payload carrega só o **nome** da rota e o destino sai da lista `allowedRoutes`, que entrou **assinada** na config no formato 4 — logo depois de `allowedTasks`, sem deslocar o último campo; rota fora da lista é recusada com `API_ROUTE_NOT_ALLOWED` e **nenhuma requisição sai**; só `GET`/`HEAD`; sem redirect (`-L` ausente) e sem a credencial do nó no destino; teto de 30 s e 1 MiB, medido no arquivo baixado porque o `--max-filesize` do curl só confia no `Content-Length`; o resultado é evidência — `{"route","status","bytes","digest"}` — e o corpo da rota não volta para a rede; a lista vem de `rede.network.config.allowed-routes` e é **vazia por padrão**, de modo que todo nó existente só ganhou uma lista vazia na assinatura; a entrada só é montada com nome em `[A-Za-z0-9._-]`, destino `http(s)` em ASCII sem `"`, `\` nem `]`, e nome único; a vírgula da query string **não** corta o destino — `https://api.exemplo/x?ids=1,2` é uma rota só, e cortá-la daria ao nó um caminho que ninguém assinou; ADR-020), **atualização/rollback com código verificado entregue** (o `bootstrap.sh` obtém o runtime do **release oficial** — tar.gz + `SHA256SUMS` conferidos com `sha256sum -c` contra o arquivo baixado, `VERSION` no formato `<fonte>@<sha8>` obrigatório — ou, sem release, do **git** na fonte de verdade, e **constrói a imagem nesta máquina**: `enois-node-runtime:qa-<sha8>`; a fonte é lista fechada `qa|main`, recusa branch/fork no parse, e `--update` sem `--source` mantém a gravada; `install.sh --update/--rollback` delegam ao bootstrap — dois caminhos seriam duas regras sobre o que o nó executa; fail-secure: sha divergente, sums sem o asset, VERSION inválido ou build quebrado abortam antes de gravar e o runtime atual continua; a versão vai para `runtime-version` com o anterior em `runtime-version.previous` e o `--start` sobe `NODE_RUNTIME_TAG`; `--rollback` exige a imagem anterior ainda nesta máquina e não troca a fonte; o heartbeat declara `<fonte>@<sha8>`, o que deixa o painel ver divergência de runtime entre nós; 79 asserções no instalador); o **produtor** de `API_REQUEST` no Control Plane está entregue (R109: `POST /admin/network/nodes/{nodeId}/api-request?route=<nome>` enfileira a task com alvo, conferindo o nome contra a mesma lista assinada que o nó recebe, de modo que nenhuma task nasce fadada a `API_ROUTE_NOT_ALLOWED`); falta o pipeline que publica/assina as imagens |
| ensaio de campo do nó | primeiro nó real contra um Control Plane de dev — **entregue (R114)**: o fluxo completo (token de provisionamento → bootstrap → imagem local → enroll → aprovação → chave → `--start` → heartbeat) rodou contra um Control Plane de perfil dev, e o que o harness não pegava apareceu: (1) o gate de origem recusava `POST /network/nodes/enroll` com `403 ORIGIN_REQUIRED` — o nó fala por curl, sem navegador, e a instalação culpava a chave do participante; (2) `--start` não exportava `NODE_HOME` para o compose; (3) `CONTROL_PLANE_URL` era exportada **sem valor**, e o compose abortava mesmo com `--control-plane`; (4) o container (uid 10001) não lia a identidade gravada como 1000. Prova: `NetworkNodeNoOriginTests` (4 testes, Q0 com 3 falhando em `403`) e 6 asserções novas no `node-runtime-test.sh` (85) com Q0 em duas mutações |
| distribuição do runtime | release + sha256 — **entregue**: a tag `slave-v*` dispara `.github/workflows/slave-release.yml` (sem tocar o CI/CD de deploy), que empacota `deploy/node-runtime/` num tar.gz achatado com `VERSION` (`<fonte>@<sha8>`, conferido tag↔commit↔ancestral da fonte) e publica o tar.gz + `SHA256SUMS` no GitHub Releases; o `bootstrap.sh` do participante confere o sha256 contra o arquivo baixado e constrói a imagem local |
| gestão de permissões | participante define limites; a rede respeita — **parcial**: CPU (concorrência) e memória declarada respeitadas; **disco agora é respeitado por quem escreve** (`limits.diskMb` assinado vira teto do estado de conteúdo no runtime: borda evicta a entrada mais antiga, réplica para com `diskFull`/`complete:false` sem avançar o cursor, identidade fora da conta, `0` = sem teto), provado em 3 cenários novos do harness; **config assinada agora é verificada, não só comparada**: o runtime reconstrói a linha canônica e confere a assinatura Ed25519 contra o X.509 do pino (`openssl pkeyutl -verify -rawin`), então `allowedTasks`/`limits`/`profiles` injetados no corpo por um Control Plane comprometido ou um proxy no caminho não passam — a assinatura da permissão nova não existe; provado em 2 cenários novos (assinatura que não é do pino e corpo adulterado após assinado) com Q0 por mutação da verificação; **banda agora é respeitada por quem transfere** (`limits.bandwidthMbps` assinado vira `curl --limit-rate` em toda transferência de corpo do nó — réplica, cache de borda, entrega e as duas pontas do transcode; `Mbps × 125` kB/s, `0` = sem teto, controle de heartbeat/poll/config fora do limite), provado em 2 cenários novos com 2 Q0 independentes; **as rotas que o nó pode chamar também são permission assinada** (R108): a lista `allowedRoutes` entrou na linha canônica no formato 4, e é ela que diz ao executor de `API_REQUEST` para onde ir — o payload só nomeia a rota, de modo que trocar o destino por outro não é mais "injetar um campo no corpo", é adulterar a assinatura (doc 03 §3b-bis, ADR-020) |
| painel "Énóis Network" | todos os agregados e a página por nó com as ações administrativas — **parcial**: `GET /admin/network/nodes/dashboard` devolve os agregados do topo (total, ativos, indisponíveis, quarentena, vivos, degradados, capacidade declarada e vagas livres, médias de CPU/memória com contagem de amostras, distribuição por região/perfil/versão); página por nó com as ações de ciclo de vida, chave, **alterar capacidade** (`POST /{id}/capacity`) e **modificar perfis** (`POST /{id}/profiles`) — ambas compostas `configVersion`, então o runtime aplica na próxima leitura da config assinada; **histórico por nó entregue** (`GET /{id}/history` lê a trilha de auditoria de volta, mais nova primeiro, sobre o índice `(target_id, created_at)` da V315); **front no design system entregue** (`feat/rede-nodes-admin`): faixa de agregados, lista de nós e painel lateral por nó com a chave de API gerada/revogada, capacidade, perfis e histórico — e **o pedido de rota_signed entregue** (R110): a página por nó oferece as rotas pelo **nome** (`GET /admin/network/api-routes`, a mesma lista assinada que o nó recebe), enfileira a requisição com alvo (`POST /admin/network/nodes/{id}/api-request?route=<nome>`) e lista as requisições em aberto com o nome da rota, o estado, a tentativa e o prazo; não há campo de URL para digitar e a URL não aparece em lugar nenhum do painel; falta o pipeline de imagem OCI assinada |
| interface do participante | solicitar, instalar, consultar estado e contribuição, desconectar — **parcial**: consultas entregues (`GET /network/participant/nodes` e `/{id}`: estado, capacidade declarada ao lado da observada, último heartbeat, versão do runtime e `tasksDone` — a contribuição medida em tarefas concluídas) e desconexão voluntária (`POST /{id}/disconnect`: SUSPENDED reversível, chaves caem na mesma transação, auditada `NODE_DISCONNECTED` com o participante como ator; nó alheio é 404); **a solicitação de ingresso pela interface está entregue** (o participante pede pela própria tela `/rede`: botão, diálogo e token de uso único exibido uma vez — `POST /network/participant/join`, dono forçado à sessão, auditado `NODE_JOIN_REQUESTED`) e o front no design system traz a listagem dos nós do participante; falta o instalador guiado de ponta a ponta pela interface (o `install.sh`/`node-runtime.sh` existem como script) |
| distribuição geográfica | região declarada e considerada no escalonamento — **entregue**: região no enroll (duas formas aceitas, como a doc documenta) e `region` opcional na tarefa (V314) entram como **afinidade de ordenação** (degradação → origem → região → folga → jitter, ADR-012), e a região **fora de operação** entra como filtro (fase 6, ADR-015): um nó de região evacuada não recebe tarefa, não conta vaga e não pede trabalho, e o que estava na mão dele volta à fila na hora |

**Prova:** instalação limpa em máquina nova, do zero, sem conhecer a arquitetura interna.

## Fase 6 — Resiliência avançada

**Entrega:** a rede sobrevive à perda de uma região.

| item | critério de aceite |
|---|---|
| Control Plane redundante | promoção controlada com term; sem quórum, ninguém promove — **entregue (R101)**: `term`/`authority_id`/`promoted_at` em `network_state` e eleitorado em `network_authorities` (V317), CAS na promoção, quórum de maioria do DECLARADO com vivacidade de `network_instance_readers`, `POST /admin/network/authority/promote` auditado, e `term` na linha assinada do formato 2 (`executor` recusa termo menor) |
| recuperação regional | região afetada sai; nós de outras regiões atendem o que podem — **entregue (R103)**: `network_region_states` (V318) guarda a declaração humana (região normalizada, ator, motivo, desde quando) por `POST /admin/network/regions`, com `DELETE` para a volta e `GET` para o painel. Declarada a região, **quatro portas** fecham: `choose()` filtra o nó (filtro, não afinidade — ADR-015), `availableCapacity`/painel não contam a vaga do nó, o heartbeat responde `acceptTasks=false` (e `nextFor` devolve lista vazia), e `drainEvacuatedRegions` devolve o que estava na mão dos nós à fila **na hora**, sem esperar o claim TTL. Antes disso a tarefa presa voltava por claim vencido e era designada ao mesmo nó da região caída, em loop, até morrer de tentativas. Tarefa com alvo não roda em outra região (alvo é vínculo, V316). `awaitingEvacuation` no `/overview` e `outOfServiceRegions` no dashboard mostram o incidente antes da drenagem rodar |
| replicação geográfica | só o que pode replicar; divergência detectada — **entregue (R104)**: a replicação era toda por nó, e a dimensão geográfica faltava nas duas pontas. (1) A fila da reconciliação (05 §7) filtrava só `n.status = 'ACTIVE'`, então o nó da região declarada fora de operação (V318, R103) era conferido e gravava `CONTENT_STALE` — acusando nó saudável por uma decisão do Control Plane no meio do incidente; agora a fila exclui as regiões evacuadas (guarda normalizada, e o nó volta à fila sozinho quando a região volta). (2) `GET /admin/network/content/coverage` mede, por tipo da allowlist, quantas **regiões distintas** têm cópia utilizável (`regionsWithCopy`) contra quantas a rede tem (`totalRegions`), mais as cópias (`copies`) — "operável" = `ACTIVE` + heartbeat recente + região não evacuada; nó sem região conta como região própria. Prova: `NetworkReplicationGeographicTests` (10 testes; Q0 — sem a guarda, 4 falhas; contando nós, 1; ignorando heartbeat, 1) |
| anti split-brain | dois controladores → nó em quarentena — **entregue (R102)**: o nó reporta o termo aceito no heartbeat (`observedTerm`); termo MAIOR que o da autoridade vigente põe o nó em `QUARANTINED` com motivo `TERM_CONFLICT`, auditoria com os dois termos, `acceptTasks=false` na mesma resposta. Sem prazo de relógio (divergência não se resolve esperando): a volta é reaprovação administrativa. Depois de `QUARANTINED` o heartbeat segue 200 para o termo continuar subindo; quarentena manual segue 403 |
| testes de desastre | cada cenário da lista de testes obrigatórios da doc 06 §7 — **entregue (R105 + R106)**: revogação durante processamento (`NetworkDisasterTests.revogacaoNoMeioDaTarefaDescartaOResultadoEAudita`, ADR-017) e Control Plane fora por mais que o TTL de config (R106, ADR-018). O segundo exigia expiração na config assinada antes de virar teste: o formato 3 leva `ttlSeconds` na linha canônica, o runtime guarda a última config verificada com o instante da verificação e, passado o prazo sem conseguir revalidar, para de pedir tarefa e drena; recusa HTTP do Control Plane **nunca** cai no cache (revogação não é ressuscitada por arquivo local); o cache é reconferido contra o pino e fica fora do backup. Antes disso, a última permissão valia para sempre e um blip de 5s derrubava nó saudável. Prova: 6 cenários bash novos (133 asserções no total) com 4 Q0 independentes, 2 testes Java novos e 50 testes de alvo verde |
| chaos engineering | falha injetada com resultado previsível — **entregue (R107)**: primeiro cenário, falha de **relógio** injetada no runtime (stub de `date`, sem tocar no código do nó para o teste passar). Relógio atrás do instante de verificação da config deixava `agora - verificado_em` negativo, e negativo é menor que qualquer TTL: o prazo do §6 **desaparecia** e o nó seguia executando com permissão de validade desconhecida — reproduzido no harness com o nó concluindo a tarefa e logando `seguindo com a última config verificada (-400s de 300s)`. Agora idade não medível é idade não provada: drena, diz há quanto o relógio está atrás, e volta sozinho ao revalidar. O sentido oposto (relógio à frente) já cai no caminho de "config vencida". Prova: cenários 32–34 no harness (139 asserções) com Q0 independente, 6 asserções novas no `node-runtime-test.sh` (49) para o doctor distinguir "relógio torto" de "config vencida"; ADR-019 |

## Sequência de branches

```
origin/qa
└── feat/rede-distribuida            ← longa duração, commits por fase
    ├── feat/rede-distribuida-f1     (opcional, merges na longa)
    ├── feat/rede-distribuida-f2
    └── ...
```

Quando o conjunto estiver completo: PR (ou PRs empilhados por fase) para `qa`, com a declaração do
que mudou e o que não mudou. Merge é decisão humana.

## Critério de "pronto" do plano inteiro

1. Todos os itens das fases 1–6 com teste passando.
2. Suíte completa do backend verde.
3. Migrações validadas duas vezes em MariaDB 11.4 com dado antigo preservado.
4. Nenhum comportamento existente alterado sem declaração explícita.
5. ADRs registradas para cada decisão arquitetural relevante.
6. Instalação do runtime reproduzível em máquina limpa.

## Énóis Storage — fase 0 entregue

Diagnóstico em [`10-storage-fase-0.md`](10-storage-fase-0.md): o Storage reusa identidade,
provisionamento por token de uso único, API key por nó, config assinada, heartbeat, modos, fila de
tarefas, aceite por evidência (`MediaResultVerifier`) e auditoria — sem criar segundo sistema.
`TaskTypeAuthorizationTests` fixa o mapa perfil → tarefa e **falha** se armazenamento for autorizado
por um perfil existente antes de existir `NODE_STORAGE` com o tipo próprio (Q0 provado mutando
`TaskType`). O que o brief pressupõe e o código não tem — mTLS por certificado individual, CSR e
reverse tunnel — está declarado como trabalho da fase 2, não como reuso. **V319 segue livre**: a fase
0 não cria tabela; o catálogo do Storage nasce na fase 1.

## Énóis Storage — fase 1 entregue (núcleo)

Detalhe em [`12-storage-fase-1.md`](12-storage-fase-1.md). O catálogo nasceu em **V319**
(`network_storage_objects`) e a colocação em **V320** (`network_storage_placements`), com identidade
lógica própria (`sob_…`), lápide em vez de `delete` e a chave primária `(object_id, replica)` já
pronta para a replicação da fase 3 — a fase 3 **insere** linhas, não altera a tabela. O nó grava e
lê o corpo por `PUT`/`GET /network/storage/objects/{id}` com a mesma API key da rede e o perfil
`NODE_STORAGE` (disco não dá permissão); o tamanho e o sha-256 que entram no catálogo são os que o
Control Plane **mede enquanto grava**, nunca os declarados. Rota registrada em
`WriteRouteInterceptor` porque escrita de nó não tem sessão de navegador. O gateway S3 público,
multipart, URLs assinadas e o upload direto ao nó ficam declarados como **não entregues** (§3 do
doc), com a razão de cada um. Verificado em `StorageCatalogServiceTests` (10), `NetworkStorageTests`
(6) e `scripts/tests/storage-migration-test.sh`: **26 asserções** contra MariaDB **11.4.13** real,
aplicando as migrações **duas vezes** com dados no meio — e foi esse harness que achou o `ERROR
1071` (índice de 4096 bytes em utf8mb4) que o H2 aceitava em silêncio.

## Énóis Global Cooperative — fase 0 entregue

Diagnóstico em [`11-global-coop-fase-0.md`](11-global-coop-fase-0.md). O cooperativismo global reusa
autoridade única do Control Plane, a malha de sinais entre instâncias (V307), modos operacionais,
região/cobertura, auditoria e o change feed de conteúdo (V283). O ponto crítico do brief, a captura
única por **binlog** com checkpoint de réplica, **não existe** no código — o change feed é escrito
pela aplicação, não observa o banco, e não cobre alteração feita por SQL direto ou outro módulo.
Ligar CDC é decisão de infraestrutura do mantenedor (`log_bin`, `binlog_format=ROW`, usuário com
`REPLICATION SLAVE`), não efeito colateral de código.

## Observabilidade — disco livre medido (fase 1 do Cooperative, primeiro item)

O heartbeat já levava CPU, memória e tarefas em execução, e o disco só existia como
`declared_disk_mb` do enroll: o que o participante **prometeu** ceder. A medida chegou em `V321`
(`observed_disk_free_mb`, `bigint null`) e `node-runtime.sh` a obtém com `df -P -m "$NODE_HOME"`.

Decisões que o código e o teste fixam:

- **declarado e medido convivem** — a medida não sobrescreve o contrato; a divergência entre os dois
  é diagnóstico (nó que perde disco sem avisar), não erro de configuração;
- **`null` ≠ `0`** — `null` é "não reportou" (runtime anterior ou `df` que não respondeu), zero é
  "sem espaço livre". A primeira versão do runtime mandava `0` quando não conseguia medir; agora o
  campo simplesmente não sai, e `NetworkNodeObservedDiskTests` recusa a troca;
- **o último reportado vale** — heartbeat novo sobrescreve o anterior.

Provas: `NetworkNodeObservedDiskTests` (4), cenário 5g de `node-executor-test.sh` (que agora tem um
`df` stub falho para provar que o campo não é inventado). Mutações conferidas: sem a coluna no
`update`, 3 dos 4 testes caem; `null` virando `0` no controller derruba exatamente o teste do nulo.
Ainda **não existe** uso dessa medida no escalonamento de armazenamento — é o próximo passo do
Storage (fase 2).

### Disco medido usado no Storage (fase 1, passo 2)

A medida de `V321` deixou de ser só observação: `StorageCatalogService.store` recusa com **507
`STORAGE_NO_DISK_SPACE`** antes de ler o corpo quando o nó reporta menos de `MIN_DISK_FREE_MB`
(1 GiB). `declared_disk_mb` continua sendo a promessa e não participa da decisão. Nó sem medida
(`null`) **não** é recusado — não medir não é estar sem espaço.

Provas: `StorageCatalogServiceTests` 13 (3 novos: abaixo do piso recusa sem escrever, exatamente no
piso grava, sem medida grava) e `NetworkStorageTests` 7 (1 novo pelo caminho real: heartbeat com
disco apertado → PUT 507; heartbeat com espaço → PUT 200). Mutações: remover a checagem derruba o
teste do piso; `null` tratado como zero derruba 6; `<` virando `<=` derruba o teste do piso exato.

### Disco medido chega ao nó pela config assinada (formato 5)

`limits` ganhou `diskFreeMb` — o disco livre **medido** no heartbeat, ao lado do `diskMb` que o
participante **declarou**. Sem isso o nó só conhecia a promessa: cache e réplica decidiam contra um
teto que pode não existir, enquanto o Control Plane já recusava corpo pelo medido (507). Os dois
lados passam a decidir com o mesmo número.

O formato subiu para **5** (`FORMAT_VERSION`), com `diskFreeMb` no **fim** da linha canônica, depois
do termo: campo novo nunca desloca o último. Não medido entra como a palavra `ausente`, nunca como
`0` — zero é "sem espaço", ausente é "não mediu", e assinar os dois igual tornaria os casos
indistinguíveis para quem verifica.

Provas: `NetworkConfigSignerTests` 8 (`discoLivreMedidoAssinaSeparadoDoNaoMedido`), `NetworkNodesTests`
26 (`configLevaODiscoLivreMedidoNoHeartbeatAoNo`, ponta a ponta heartbeat → config), e o harness
`node-executor-test` reconstruindo a linha em shell no formato 5. Mutações: a config ignorando o
medido derruba o teste ponta a ponta; `null`→`0` derruba o teste do não medido; no runtime, `ausente`
virando `0` e o disco fora de posição derrubam o harness.

## Rede cooperativa com navegadores — Etapas A, B, C, D e E

O plano próprio da rede P2P híbrida com navegadores (nós `BROWSER` oportunísticos, workers, WebRTC,
storage em fragmentos) está no [doc 23](23-rede-cooperativa-navegadores.md), com as etapas A–I.

- **Etapa A — auditoria (entregue):** diagnóstico do que existia, inventário reutilizável, mapa de
  lacunas, arquitetura proposta, modelo de ameaças, contratos e plano incremental A–I no doc 23.
- **Etapa B — contratos + identidade Browser Node (entregue):** `NodeKind` separado de
  `NodeProfile` (`BROWSER` nunca herda perfil de servidor nem entra no scheduler, V409); chave
  ECDSA P-256 não exportável no navegador; desafio de uso único (TTL 120 s) e assinatura P1363;
  credencial bearer curta (`bnc_...`, hash no banco, TTL 15 min, rotação a cada renovação);
  revogação terminal derrubando credenciais; limites e capabilities declaradas; runtime de lifecycle
  sem P2P no frontend; tela **Rede cooperativa** em `/configuracoes/rede-cooperativa` com opt-in
  explícito, limites, consentimentos, contadores zerados e lista/revogação de dispositivos.
  Provas: `BrowserDeviceKeyTests` (5) + `BrowserNodesTests` (7) + `AutomatedWritePathsTests` (2) e
  suíte relacionada 118/118 no backend; no frontend, testes de device-key, capabilities, API HTTP,
  runtime, página e rota, além da suíte completa.
- **Etapa C — runtime sem P2P (entregue no frontend; backend inalterado):** executor local em
  Web Worker dedicado por tarefa, protocolo de mensagens tipado e fechado (allowlist inicial
  `SHA256_DIGEST`), fila persistida em IndexedDB v2 (`execution-jobs`), idempotência,
  cancelamento/timeout com `terminate()`, limites de fila/entrada/saída/CPU/timeout, retry
  limitado, recuperação após recarga/suspensão, validação independente do resultado na thread
  principal e CSP `worker-src 'self'` sem `wasm-unsafe-eval` (WASM adiado). Prova: suíte completa
  do frontend **462 arquivos / 2727 testes verdes**, recorte focado 15/102, tsc/lint/build verdes
  e worker emitido sem React/DOM no bundle.
- **Etapa D — Security Plane e permissões (entregue):** permissões temporárias de escopo fechado
  (`TASK_EXECUTE`, `STORAGE_STORE`) com TTL 30-900 s (default 300 s); capability e consentimento são
  pré-requisitos, nunca permissão sozinha; geração monotônica por `(nodeId, scope)` que supera a
  concessão anterior como `SUPERSEDED`; consumo único com `useNonce` contra replay; cascatas por
  revogação do nó (`NODE_REVOKED`) e desligamento de consentimento (`CONSENT_REVOKED`); auditoria
  `BROWSER_PERMISSION_GRANTED/REVOKED/CONSUMED`; `BrowserNodeRateLimitFilter` com balde dedicado
  por IP nas rotas públicas do dispositivo (429 `BROWSER_RATE_LIMITED`, `Retry-After`, CORS só para
  origem confiável); migração `V413` (`network_browser_permissions` + `network_browser_permission_uses`).
  Prova: `BrowserPermissionsTests` (4/4) + `BrowserNodeRateLimitTests` (3/3) + regressão relacionada
  verdes no backend; no frontend, tipos, `HttpBrowserNodeApi` (grant/revoke/list/consume),
  `fake-browser-node-api`, security store IndexedDB v3, Web Locks/lease no executor, gate
  `TASK_EXECUTE` em `submitTask`, UI de permissões na tela Rede cooperativa, suíte completa
  **464 arquivos / 2732 testes verdes**, tsc/lint/build/eslint-rules verdes.
- **Etapa E — Registro e diretório (entregue):** Control Plane reconhece e cataloga BROWSER com
  política própria. Painel de moderação admin lista e atua em BROWSER sem misturar com SERVER
  (`GET /admin/network/browsers`, `POST /{id}/suspend`, `POST /{id}/resume`,
  `POST /{id}/quarantine`, `GET /admin/network/browsers/discoverable`). Disponibilidade classificada
  separada da capacidade (ativa/background/offline/revogada) via janela de "vivo" e último heartbeat;
  endpoint de descoberta devolve só navegadores ativos. Migração não necessária (reusa colunas
  existentes de `network_nodes`). Prova: `BrowserDirectoryServiceTests` (9/9) +
  `AdminNetworkBrowserControllerTests` (7/7) + regressão relacionada verdes no backend.
- **Etapa F — P2P entre dois navegadores (backend entregue; frontend em PR próprio):** sinalização
  WebRTC pelo Control Plane com credencial bearer curta do dispositivo e caixa curta de sinais por
  destinatário (`network_browser_signals`, V417; TTL 120 s; teto 100; payload JSON ≤32 KiB; tipos
  `OFFER|ANSWER|ICE`; sessão `sess_...`). Descoberta de pares só devolve BROWSER `ACTIVE` vivo e com
  capability `webRtc`, incluindo chave pública P-256 e thumbprint (nunca segredo). Rotas
  `GET /network/browser-nodes/me/peers`, `GET /me/peers/{id}`, `POST/GET /me/signals`,
  `DELETE /me/signals/{id}`, todas públicas com Bearer, com rate limit dedicado `browser-signal`
  (600/5min por IP). Erros estáveis: `BROWSER_PEER_UNKNOWN` (404), `BROWSER_PEER_NOT_AUTHORIZED`
  (403), `BROWSER_PEER_UNSUPPORTED` (409), `BROWSER_SIGNAL_SELF`, `BROWSER_SIGNAL_INVALID`,
  `BROWSER_SIGNAL_UNKNOWN`, `BROWSER_SIGNAL_QUEUE_FULL` (429). Dados de aplicação nunca passam pelo
  Control Plane: o Data Channel WebRTC entre navegadores (com handshake mútuo assinado, ICE/STUN/TURN,
  multiplexação e métrica direto × relay) mora no frontend. Prova: `BrowserSignalingTests` (6/6) +
  `BrowserNodeRateLimitTests` (4/4) + regressão relacionada verde; `AutomatedWritePathsTests` falha
  só no caso pré-existente `/daily-games/words` da `qa`.
- **Etapas G–I (planejadas):** processamento cooperativo remoto, storage cooperativo e descoberta
  distribuída. O doc 23 lista critérios de aceite e os testes obrigatórios de cada etapa.
