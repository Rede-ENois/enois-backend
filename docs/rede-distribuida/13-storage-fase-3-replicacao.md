# Énóis Storage — fase 3: réplica, digest e varredura

Documento do que **existe** no código. A fase 1 (catálogo e rota de corpo) está em
[`12-storage-fase-1.md`](12-storage-fase-1.md).

## 1. O que está entregue

| item do brief (§ fase 3) | estado | onde está |
|---|---|---|
| **réplica** | entregue: o Control Plane designa nós e eles buscam o objeto na própria URL do CP | `StoragePlacementService`, `POST /network/storage/objects/{id}/replica` |
| **domínios de falha** | parcial: **nunca duas cópias no mesmo nó**; domínio maior que o nó (host físico, rack, operadora) não existe — ver §3 |
| **checksums** | entregue: o sha-256 medido no CP é a identidade da cópia; a confirmação da réplica é **conferida** contra ele | `StorageCatalogService.confirmReplica` |
| **scrubbing** | entregue: encontra objetos com menos cópias `OK` que o pedido e relê a **réplica 0** (tamanho + sha-256) — §4.1 | `StorageScrubber`, `GET /admin/network/nodes/storage/scrub` |
| **healing** | entregue como ato de operador (`POST /admin/network/nodes/storage/heal`), sem agendador — §5.1 | `StorageHealer` |
| **corpo servível do disco local** | entregue: a raiz do Control Plane e o diretório do nó local — §5.5 | `StorageCatalogService.readBody`, `NodeBodyStore` |
| **inventário do disco do nó** | entregue: o que o nó tem contra o que o catálogo promete, com poda só de órfão — §5.6 | `NodeStorageInventory`, `GET /network/storage/inventory` |
| **recuperação de objetos** | entregue no sentido de "buscar por conteúdo": `GET /network/storage/objects/by-digest/{sha256}` serve à réplica que conhece o digest e tem a cópia `OK` | `NetworkStorageController` |

## 2. Decisões que valem por si

**Designação não é durabilidade.** A linha nasce `PENDING_REMOTE`: o Control Plane disse "este nó
deve ter o objeto" e o nó ainda não tem. Só a confirmação — com bytes e sha-256 conferidos contra o
medido — vira `OK`. A varredura conta só `OK`. Um painel que contasse linhas diria que o objeto está
em três lugares quando está em um.

**A divergência sobrevive ao erro.** Se a réplica confirma com digest diferente do medido, a linha
vira `STALE` **e** a resposta é 409. Por isso `confirmReplica` não é transacional: com a confirmação
dentro de uma transação, o rollback do 409 desfazia a marcação e o nó que gravou lixo nunca aparecia
como `STALE` — a divergência ficava invisível justamente no registro dela.

**A réplica referencia pelo digest, não pelo id.** O id lógico (`sob_…`) vive no Control Plane; o nó
conhece o arquivo pelo sha-256. O download por digest só serve a quem tem a cópia `OK` — "tem a
linha" e "tem os bytes" são coisas diferentes. O nó busca na URL do Control Plane com a própria
chave: **nenhum IP ou hostname de storage node** é cadastrado (brief §17).

**A escolha é estável.** Ordem pela folga **cedida** (`declarado − ocupado`) e desempate por id — ver
[`17-storage-fase-4-dominios-e-equilibrio.md`](17-storage-fase-4-dominios-e-equilibrio.md) §2.1. O
mesmo objeto, reenviado, escolhe o mesmo conjunto enquanto a rede não mudar; um conjunto que mudasse
a cada retry espalharia réplicas e deixaria cópias órfãs.

**Nó sem teto cedido não recebe cópia.** Ceder é o número que só o participante pode dar; sem ele não
há limite a respeitar (brief §7) e a colocação não designa. O disco livre medido continua sendo régua
junto: ceder 50 GB num disco com 500 MB não é espaço.

## 2.1 Durabilidade efetiva (brief §9)

`StorageScrubber.durability` classifica cada objeto **servível** pelas cópias `OK`, olhando o
**domínio de falha** e não a contagem:

| nível | quando | o que significa |
|---|---|---|
| `SINGLE_DOMAIN` | todas as cópias no mesmo domínio (inclusive uma só) | perder aquele nó/região é perder o objeto |
| `CROSS_REGION_PARTIAL` | domínios distintos, cópias abaixo do alvo | sobrevive à queda de um domínio, não cumpre a política |
| `CROSS_REGION` | domínios distintos e cópias suficientes | é o que `rede.storage.replicas` pede |

**Por que a contagem não basta:** duas cópias na mesma região e duas em regiões distintas têm o
mesmo número e durabilidade diferente. O caso do §9 ("se existir somente um storage node ... sem
redundância externa") é `SINGLE_DOMAIN`, e agora aparece como tal em vez de "2 de 2 cópias".

A **réplica 0** é domínio próprio (o Control Plane): uma cópia no CP sobrevive à queda de qualquer
storage node, e uma no nó sobrevive à queda do CP. Nó **sem região** é domínio desconhecido e não se
funde com outro desconhecido (regra de `NetworkRegions`); nó fora do cadastro conta como desconhecido
e distinto — a rede sabe que ele tem cópia, não que ele está onde outro está.

O painel (`GET /admin/network/nodes/storage/overview`) devolve `objectsByDurability`, a contagem de
objetos por nível **efetivamente observado** — nunca a política pedida.

## 2.2 Replicação automática (`StorageReplicationWorker`)

Ligado por `REDE_STORAGE_REPLICATION_AUTO_HEAL_ENABLED=true`, o worker roda a cada `delay-ms` (15 min
de padrão) e faz uma passada:

1. **solta as designações vencidas** — `PENDING_REMOTE` sem confirmação por
   `rede.storage.replication.pending-max-age-minutes` (60) vira `GONE`. Antes, essa pendência durava
   para sempre e o healer a lia como "a lacuna tem dono" (`ALREADY_DESIGNATED`): o operador não
   conseguia curar aquele objeto nem manualmente, e a cópia "a caminho" nunca chegava. A idade é a de
   `verified_at`, que `savePlacement` grava como o instante da designação;
2. **cura** até 25 objetos por passada pelo mesmo `StorageHealer` (mesma colocação, mesmo teto de lote);
3. **despacha** cada objeto designado pelo `StorageReplicationDispatcher` — uma tarefa `OBJECT_PUT`
   por colocação, idempotente por `storage:<objectId>:<replica>`.

Ele **não** grava corpo, **não** apaga e **não** confirma cópia: a confirmação continua sendo do nó,
com bytes e sha-256 conferidos. `GONE` não é apagado — o histórico mostra que houve uma tentativa, e
o scrub segue contando a linha como réplica existente (o que ela é).

## 3. O que NÃO está entregue (e por quê)

| item | por que não |
|---|---|
| **healing automático ligado de fábrica** | o agendador **existe** (`StorageReplicationWorker`), mas nasce **desligado** (`rede.storage.replication.auto-heal-enabled`, padrão `false`): ligar é decisão de quem opera a rede, porque designar gera tráfego de corpo no disco e na banda do participante. Desligado, o comportamento é o de antes — só o ato de operador |
| **scrubbing que relê o corpo de OUTRO nó** | o Control Plane não inicia conexão para o nó (NAT e a proibição de cadastrar endereço). O que existe hoje é a releitura do que está **neste** CP: `GET /admin/network/nodes/storage/scrub?readBodies=true` compara tamanho e sha-256 do arquivo com o medido e devolve `divergent[]` — ver §4.1 |
| **domínio de falha maior que o nó** | o cadastro não tem host físico, rack nem operadora. Derivar isso de região/cidade seria deduzir topologia. "Mesmo nó" é o que o dado permite afirmar |
| **erasure coding** | da fase 4 do brief (§ distribuição inteligente), não da 3 |
| **via de entrega ao par (push do CP para o nó)** | o nó **puxa** o objeto na URL do CP, e o CP não inicia conexão para o nó — pelo mesmo motivo do §17: o CP não conhece o endereço do nó |

## 4. Verificação

| verificação | resultado |
|---|---|
| suíte completa | 3111 testes (R123) |
| `StoragePlacementServiceTests` (novo) | 8 — folga, não-repetição, nó pronto, disco, estável |
| `NetworkStorageReplicationTests` (novo) | 6 — designação ≠ durabilidade, confirmação conferida, digest, varredura |
| `StorageReplicationWorkerTests` (novo) | 3 — designação vencida vira `GONE` e volta a ser curável (com despacho), designação recente **não** é solta, desligado não toca em nada |
| `storage-migration-test` | **29** asserções em MariaDB 11.4 real, migrações 2× com dados |

Mutações conferidas: confirmação sem conferir digest derruba `designacaoNaoContaComoDurabilidade…`;
aceitar `PENDING_REMOTE` como confirmável derruba o mesmo teste; varredura contando
`PENDING_REMOTE` como cópia derruba `varreduraApontaObjetoComMenosCopiasQueOPedido`. No worker:
soltar toda `PENDING_REMOTE` sem olhar a idade derruba `designacao_recente_nao_e_solta`.

## 5. Migração

`V323__network_storage_placement_pending_sha.sql` — `sha256` passa a aceitar nulo, porque a
designação existe antes de haver cópia. Aditiva: nenhuma linha existente muda.

## 4.1. Releitura do corpo (implementada)

`GET /admin/network/nodes/storage/scrub?readBodies=true` vai além de contar linhas: lê de novo o
arquivo da **réplica 0** — a cópia que este Control Plane hospeda na própria raiz — e compara
**tamanho e sha-256** com o medido que o catálogo guarda. Cópia de outro nó não é relida daqui, e
por isso também não é acusada (§5.5). O relatório ganhou `bodiesRelidos` e `divergent[]` (objeto, réplica,
nó, digest esperado, digest encontrado); divergência é auditada como `STORAGE_SCRUB_DIVERGENT`.

Divergência é coisa diferente de lacuna: `underReplicated` diz "falta cópia", `divergent` diz "a
cópia que o catálogo promete existe e não confere". Um objeto ainda pode ser servido pela cópia
certa; o que não pode é o catálogo prometer durabilidade para um arquivo trocado.

O parâmetro é **opt-in**: reler disco de quem contribui é custo, e a contagem periódica não deve
carregá-lo por efeito colateral. Três casos têm asserção — corpo trocado com o mesmo tamanho
(comparação de comprimento passaria), corpo ausente (digest vazio = "não consegui ler", nunca um
digest calculado) e corpo intacto (relido, não reportado).

Provas: `StorageScrubberReadBackTests` 4 e `NetworkStorageReplicationTests` 7 (1 novo pela rota
admin). Mutações: aceitar divergência, comparar só o tamanho e ignorar corpo ausente — cada uma
derruba exatamente um teste.

**O evento de divergência fica na auditoria, e o que ele permite afirmar é isso — nada mais.**
Cada rodada com divergência grava `STORAGE_SCRUB_DIVERGENT` em `audit_logs` (`target_id` = bucket ou
`*`, `metadata` `{"copies":N,"at":…}`), aproveitando o índice por `target_id`. Ele é um **evento**, não
um estado: uma cópia corrigida pelo healing **não apaga** o registro, e por isso a consulta honesta
sobre ele é "houve divergência na janela N", nunca "há divergência agora". Quem quiser o estado pede
`/storage/scrub?readBodies=true` — que relê o disco e responde agora. Não há alerta no painel da rede
construído sobre esse evento hoje; um que o fizesse teria de dizer o que é (histórico) e carregar a
janela escolhida, para não afirmar divergência viva com base em uma linha antiga.

## 5.1 Healing: a lacuna que a varredura aponta tem quem a feche

Até aqui a varredura **apontava** a lacuna e nada a fechava. O defeito era de distância entre dois
serviços: `designReplicas` só roda **no instante do upload**. Objeto que ficou sem cópia — cluster
sem nó de armazenamento vivo naquele momento, réplica confirmada `STALE`, ou designação que nunca
foi puxada — ficava `underReplicated` **para sempre**, visível em `/storage/scrub` e sem chamador.

`POST /admin/network/nodes/storage/heal?bucket=&maxObjects=100&dryRun=false` (admin) lê a **mesma**
varredura do operador e, para cada lacuna, grava a designação `PENDING_REMOTE` num nó escolhido.
O nó continua sendo quem busca o corpo (`GET /network/storage/objects/{id}`), quem grava e quem
confirma (`POST .../replica`) — nada disso mudou.

| o que o healing não faz | por quê |
|---|---|
| reler corpo de nó | a origem confiável é a réplica 0 ou uma `OK`; uma `STALE` pode ter conteúdo trocado. `staleCopiesIgnored`/`STALE_COPIES_ONLY` separa "não há cópia boa" de "não há nó" — são pedidos de cura diferentes |
| escolher réplica | a diversidade de região é a de `StoragePlacementService`, a mesma do upload. Duas regras de colocação seriam duas chances de acreditar numa redundância inexistente |
| marcar a cópia como `OK` | a única prova de que a cópia existe é a confirmação do nó com os bytes/sha que ele mediu. Um healer que declarasse pronto seria a mesma mentira que o contrato evita |
| rodar sozinho | cada designação é tráfego de corpo. `dryRun=true` mostra o que seria feito sem gravar |

Motivos de `skipped[]`: `ALREADY_DESIGNATED` (a lacuna já tem dono esperando confirmação — designar
de novo só reinicia o relógio do retry), `NO_CANDIDATE` (nenhum nó livre com perfil, disco e região),
`STALE_COPIES_ONLY` (as cópias restantes não conferem) e `BODY_MISSING` (o objeto foi lapidado entre
a varredura e a cura, ou o CP não tem o arquivo).

O número da réplica continua depois do **maior existente**, nunca do 1: a chave é
`(object_id, replica)`, e reaproveitar um número sobrescreveria a cópia antiga de outro nó.

Cada objeto é uma transação própria: um nó que entra em quarentena no meio do lote não desfaz as
designações anteriores, que já são válidas.

### 5.1.1 A cópia que não confere volta a ser espaço

**Antes:** a cura só andava em `underReplicated`. A cópia `STALE` — o objeto existe e o conteúdo não
é o prometido — ficava assim **para sempre**: a cura a ignorava, ela continuava ocupando o espaço
cedido em `StoragePlacementService`, e cada rodada designava mais uma réplica ao lado da queimada.
A tela dizia "existe e não confere" e nada acontecia.

**Agora** a cura olha as duas testemunhas de divergência:

| testemunha | o que enxerga |
|---|---|
| `divergent[]` da varredura com releitura | o disco **desta** instalação: réplica 0 e o diretório do nó local |
| cópias `STALE` do catálogo | a cópia de **qualquer** nó que o próprio nó marcou (`409` na confirmação) ou que o nó reportou em `/network/storage/scrub` |

A segunda é a que fecha o buraco quando o Control Plane não hospeda corpo nenhum (é o caso da
instalação que não tem réplica 0): a varredura com releitura não tem o que comparar, `divergent`
volta vazio para sempre, e só o estado da colocação conta a história. As duas listas se somam sem
repetir (a chave é `objectId#replica`).

O que a cura faz com cada uma:

- **réplica 0 divergente** → **nada é apagado**. É o corpo do próprio Control Plane; reler em
  caminho de cura não pode escrever por cima nem marcar como perdida a única cópia que se sabe boa.
  Fica auditado (`STORAGE_REPLICA_ZERO_DIVERGENT`) e o relatório devolve `REPLICA_ZERO`;
- **cópia de nó** → vai para `GONE` (`STORAGE_REPLICA_REPLACED`), o que **devolve o espaço** na conta
  de folga cedida; a rodada seguinte designa uma réplica nova (número depois da maior) e o nó puxa
  o corpo do CP e confirma com o digest. O arquivo velho no disco dele deixa de estar atribuído a
  ele e a poda do nó (`/network/storage/inventory/purge`) o recolhe — a cura não apaga disco de
  terceiro.

O relatório ganhou `repostos[]` (`objectId`, `replica`, `nodeId`, `action`), porque a cura que
tratou uma cópia e a cura que não achou nada merecem respostas diferentes na tela de quem opera.

**Verificação:** `StorageHealerTests` **13** e `NetworkStorageHealTests` **5**. As asserções novas
são discriminantes — mutações: não olhar as `STALE` do catálogo, marcar `OK` em vez de `GONE`, tratar
a réplica 0 como as demais, varrer sem reler o disco — **4 de 4 derrubam** o teste correspondente.

## 5.2 O `OBJECT_PUT` tem produtor, e o `DONE` dele é conferido

Duas metades que não se conheciam:

1. **ninguém enfileirava `OBJECT_PUT`.** O tipo existia, exigia `NODE_STORAGE` e aparecia na config
   assinada — mas nenhum serviço criava a tarefa. O healing designava e parava ali.
2. **o Control Plane aceitava qualquer `DONE`.** O `*)` do `deploy/node-runtime/node-runtime.sh`
   responde `DONE` com um eco do `idempotencyKey` para todo tipo **sem executor** — inclusive
   `OBJECT_PUT`. A tarefa de réplica terminava "com sucesso" sem nada gravado: a colocação seguia
   `PENDING_REMOTE`, o `/storage/scrub` seguia apontando a lacuna e o painel mostrava a tarefa
   concluída. Verde por fora, durabilidade nenhuma.

### O produtor

`StorageReplicationDispatcher` transforma cada colocação `PENDING_REMOTE` num `OBJECT_PUT` com
`targetNodeId` = o nó da colocação (a réplica não pode rodar em nó que não é dono da linha), chave
`storage:<objectId>:<replica>` e payload `{objectId, bucket, key, sha256, bytes, replica}`.
Chamado por `POST /admin/network/nodes/storage/objects/{id}/dispatch` e por
`POST /admin/network/nodes/storage/heal?dispatch=true`. Não designa: já chama `dispatchPending()` na
mesma transação, senão a tarefa esperaria a próxima varredura periódica.

A **classe de dado é `PUBLIC_MEDIA`**, a mesma do transcode e a do conteúdo que a tarefa descreve.
`INTERNAL` seria errado no sentido oposto: a regra dura manda dado que não pode sair da infra para
nó `NODE_LOCAL`, e o Storage vive num participante `NODE_STORAGE` — a tarefa ficaria parada na fila
para sempre, sem erro, filtrada pela classe.

### O conferente

`StorageResultVerifier` (`StorageResultVerifierAdapter`) recusa o `DONE` de `OBJECT_PUT` quando:

| situação | status | retentável |
|---|---|---|
| sem cópia `OK` **deste** nó (inclui `PENDING_REMOTE` e `STALE`, e a cópia existir só em outro nó) | `STORAGE_REPLICA_NOT_CONFIRMED` | sim |
| `bytes` declarados diferentes do medido pelo CP | `STORAGE_REPLICA_MEASURE_MISMATCH` | não |
| `sha256` declarado diferente do medido pelo CP | `STORAGE_REPLICA_MEASURE_MISMATCH` | não |
| payload sem `objectId` | `STORAGE_TASK_PAYLOAD_INVALID` | não |

Os campos de medida no `output` são **opcionais**: exigir seria criar um segundo contrato de
confirmação ao lado do `POST .../replica`, que já é o contrato. O que se recusa é a **divergência**
— número declarado que o catálogo contradiz é afirmação falsa.

Com isto o eco do runtime passa a ser recusado pelo motivo certo, e a tarefa **continua na fila**
(recusa retentável), em vez de morrer com sucesso falso. Enquanto o executor de Storage no runtime
não existir, é este estado correto que se vê: réplica pendente, tarefa voltando, painel honesto.

**Verificação:** `StorageResultVerifierTests` 8 e `NetworkStorageResultAcceptanceTests` 4 (caminho
real: tarefa designada, nó posta o eco do runtime, `applied=false`; depois o nó confirma pelo
`POST .../replica` e o mesmo `DONE` é aceito). Mutação "sem conferência de `OBJECT_PUT`" (o código
anterior) derruba 2.

## 5.3 O runtime executa `OBJECT_PUT`

O `*)` do `deploy/node-runtime/node-runtime.sh` respondia `DONE` com um eco do `idempotencyKey`
para todo tipo **sem executor** — inclusive `OBJECT_PUT`. Com o conferente do §5.2 o eco passou a
ser recusado (o que já era correto), mas a réplica nunca acontecia. Agora existe `exec_object_put`:

| passo | o que faz |
|---|---|
| 1 | lê `objectId`, `sha256`, `bytes` e `replica` do payload; payload incompleto → `STORAGE_TASK_PAYLOAD_INVALID` |
| 2 | baixa por `GET /network/storage/objects/{id}` com a **mesma** chave de nó e `--limit-rate` do **menor** entre o teto da transferência (`bandwidthLimitMbps` do payload, quando existe) e a banda declarada |
| 3 | **mede o que veio** (`sha256sum` + `stat`) e compara com o medido pelo Control Plane. Divergência → `STORAGE_REPLICA_MISMATCH`, e **não confirma** |
| 4 | confere o teto de disco cedido **antes** de confirmar, em **duas** contas: o objeto sozinho contra o teto → `STORAGE_OBJECT_TOO_LARGE`; e o objeto **somado ao que o nó já guarda**, por `disk_make_room` → `STORAGE_NO_DISK_ROOM` (§5.4.1). O temporário sai nos dois casos; `diskMb=0` é "sem teto declarado", não "zero bytes" |
| 5 | confirma em `POST .../replica` com **as medidas que ele mesmo calculou** |
| 6 | posta `DONE` com `{objectId, replica, bytes, sha256}` — que o Control Plane confere de novo |

O corpo **não** fica em `$NODE_HOME/replica`: `disk_make_room` trata `replica/` como promessa não
evictável, e quem decide o que o nó hospeda é o catálogo por colocação. Guardar ali criaria duas
verdades sobre a mesma cópia. Este executor baixa, confere e confirma; retenção local entra quando
houver política de cache que o Control Plane consiga reconciliar. Como o arquivo temporário sai
logo após a confirmação, o nó não acumula conteúdo sem política — e não enche o disco de quem
contribui.

O `--silent` no `curl` do download não é decoração: sem ele o curl copia o corpo para a saída padrão
e o painel do nó receberia **bytes de conteúdo de usuário** como se fossem linha de log.

**Verificação:** 9 asserções novas em `scripts/tests/node-executor-test.sh` (177 → **186**):
caminho feliz (baixa → confere → confirma → `DONE` com o medido, e **sem** o eco), corpo divergente
(não confirma), e teto de disco menor que o objeto (não confirma). Mutações: sem a entrada no `case`
(volta ao eco), confiar no sha do payload, e confirmar sem checar o teto — cada uma derruba a sua.

## 5.4 O nó guarda o corpo no próprio disco

O §5.3 baixava, conferia, confirmava e **apagava**. O catálogo dizia "cópia `OK` neste nó" e o
arquivo não existia em lugar nenhum — a durabilidade era uma linha de banco. Agora o corpo fica.

**Onde:** `$NODE_HOME/objects/<objectId>.bin`, diretório próprio.

Por que não `$NODE_HOME/replica/`: `disk_make_room` trata `replica/` como **promessa não evictável**
e a poda dela é decisão do Control Plane. Um corpo de Storage no mesmo lugar confundiria duas
políticas de retenção — a do cache de projeção e a da colocação de objeto.

**Quando vira corpo:** depois da confirmação. O arquivo baixa como `objects/object-put.*` e só ganha
o nome final com `mv` quando o CP aceitou a cópia. Um processo morto entre as duas etapas deixa um
`.partial` — nunca um corpo servível que o catálogo não conhece. O `.partial` é varrido no ciclo
seguinte.

**O teto declarado conta.** `content_bytes` passou a somar `objects/*.bin`: sem isso o nó reportava
2 MB de uso enquanto guardava 40 GB de réplica local, e o teto que o participante cedeu não valia
nada.

## 5.4.1 O teto é do conjunto, não de um objeto (ciclo 75)

O passo 4 comparava **só** o tamanho do objeto com o teto. Dez réplicas de 700 MB passavam os dez
testes num disco cedido de 1 GB: cada uma "cabia no teto", e o nó terminava guardando sete vezes o
que o participante cedeu. O `content_bytes` do heartbeat mostrava o estouro, mas o nó **nunca
recusava** — o brief §7 diz "não permitir que o armazenamento do Énóis consuma espaço além do limite
configurado", e o limite é o do conjunto.

Agora o `OBJECT_PUT` usa o **mesmo** `disk_make_room` que a réplica de projeção, o cache e a borda já
usavam (`content_bytes` já contava `objects/*.bin` — o que faltava era cobrar a soma na hora de
aceitar). Teto estourado → `STORAGE_NO_DISK_ROOM`, o temporário sai e a cópia **não** é confirmada; o
Control Plane recebe a falha e designa outro nó.

Não há evicção aqui de propósito: `replica/` e `objects/` são promessa de catálogo, não cache. Apagar
uma cópia para caber outra quebraria a durabilidade em silêncio — quem cede pouco simplesmente
recebe menos objeto.

**Verificação:** `node-executor-test.sh` **+4** asserções (215 → **219**): o primeiro corpo de 700 KB
cabe no disco de 1 MB; o segundo, que só não cabe **somado**, falha com `STORAGE_NO_DISK_ROOM`, não
confirma a cópia, e o que está guardado continua dentro do teto. Mutação: sem o `disk_make_room` no
`OBJECT_PUT`, o cenário novo derruba — 1 de 1.

**No Control Plane, a confirmação também respeita o cede (ciclo 76).** O runtime recusa gravar
acima do teto (§5.4.1), mas isso protege o **disco** de quem cede — não a verdade do catálogo. Um nó
que recebeu a designação e depois teve o cede reduzido, ou um runtime antigo sem o `disk_make_room`,
gravava e confirmava: o catálogo passava a afirmar durabilidade numa cópia fora do limite que o
participante definiu, e o heal seguinte contava esse MB como ocupado sem nada devolver o espaço.

`confirmReplica` agora chama `StoragePlacementService.cedentHeadroomMb` — a **mesma** conta da
designação, não uma segunda régua. A colocação `PENDING_REMOTE` que está sendo confirmada já entra
como reservada (`reservadoEmMb`, arredondada para cima), então a folga é a que sobra para **esta**
cópia: negativa → `507 STORAGE_NO_CEDENT_SPACE`, e a colocação continua `PENDING_REMOTE`. Sem cede
declarado (`declaredDiskMb = 0`) não há teto a cobrar, e o caminho segue como antes.

**Verificação:** `NetworkStorageHealTests` **+1** (6 no total): o nó cede 1 MB, o objeto tem 2 MB, a
confirmação pela rota real é recusada com `507` e a cópia não vira `OK`; devolvido o cede, a **mesma**
confirmação passa — sem isso, "recusar tudo" passaria. Mutações: sem a checagem e recusando por
qualquer folga — **2 de 2 derrubam**.

**No Control Plane:** `NodeBodyStore` (`@ConditionalOnProperty rede.storage.node-body-root`) é a
mesma ideia do lado servidor — gravação atômica (temporário + `ATOMIC_MOVE`), validação de
`objectId` contra `..` e `/`, e `usedBytes()` que conta **só** `.bin` (temporário e lixo não inflam
o medido). Vazio = o processo não guarda corpo de nó, que é o caso do Control Plane puro e da suíte.

**`NODE_LOCAL` conta no painel.** `StorageOverviewNodes` filtrava por **nome** do perfil
`NODE_STORAGE`; o nó da infraestrutura própria (`NODE_LOCAL`) guarda objeto e cobria todos os
tipos, mas ficava fora da soma. O painel mostrava menos capacidade do que a rede tem e o operador
decidia colocação sobre um número que excluía as réplicas locais. O critério agora é o mesmo do
despacho: `OBJECT_PUT.allowedFor(profiles)`.

**Verificação:** `NodeBodyStoreTests` 7 (atômico, `..` não escapa, uso só de `.bin`, remoção
idempotente); `StorageOverviewTests` 9 (1 novo: nó local soma). Harness: 189 asserções, 3 novas.
Mutações: apagar após confirmar, `objects/` fora do `content_bytes`, escrita não atômica, id sem
validação, uso contando qualquer arquivo, filtro por nome de perfil — 6 de 6 derrubam.

## 5.5 O Control Plane serve o corpo do disco local

`GET /network/storage/objects/{objectId}` (e o `by-digest`) respondia **só** da raiz do Control
Plane (`rede.storage.root`). Objeto replicado para o nó que roda na mesma máquina respondia
`409 STORAGE_REPLICA_ELSEWHERE` mesmo com os bytes a um diretório de distância: o "guardar no
próprio disco" do §5.4 gravava, mas ninguém lia.

**A ordem de leitura** (`StorageCatalogService.readBody`):

1. `rede.storage.root/<objectId>` — a réplica 0, gravada pelo upload;
2. `<rede.storage.node-body-root>/<objectId>.bin` — o corpo do nó local, gravado pelo `OBJECT_PUT`;
3. nenhum dos dois: `409 STORAGE_REPLICA_ELSEWHERE` com o digest, como antes.

A raiz do CP vem primeiro porque é a réplica 0 — o arquivo que o upload mediu. O diretório do nó é
o mesmo `objects/` do §5.4; `rede.storage.node-body-root` aponta para ele. Sem a propriedade, o
processo não lê esse diretório (Control Plane puro e suíte). Propriedade **vazia** falha no boot:
`@ConditionalOnProperty` casa com presente-e-vazia, e sem a recusa `Path.of("")` gravaria no
diretório de trabalho.

**Tamanho conferido antes de servir.** O download responde com o `Content-Length` medido no upload.
Se o arquivo local tem outro tamanho, a resposta é `410 STORAGE_BODY_SIZE_MISMATCH` com os dois
números — um 200 com comprimento errado se rompe no fim, e o cliente não sabe se perdeu bytes da
rede ou do disco. Corpo do mesmo tamanho com outro conteúdo é o que a varredura encontra pelo
sha-256; o caminho de download não paga uma leitura inteira para descobrir.

**A varredura relê a réplica 0, não todas as cópias.** Antes ela percorria cada cópia `OK` e relia o
**mesmo** arquivo local uma vez por colocação: com a raiz vazia, acusava de divergente a cópia de
outro nó que está íntegra, e `bodiesRelidos` contava N leituras de um arquivo só. E, desde que o
corpo do nó local passou a ser servido, reler por `readBody` esconderia o sumiço da réplica 0 atrás
de um corpo que o catálogo não atribui a esta instalação. Agora `openReplicaZeroBody` não tem
fallback, e a divergência é atribuída à réplica 0 — a única que este processo pode reler.

**O que continua fora:** reler o corpo do nó local na varredura. O catálogo não diz qual id de nó
roda nesta máquina, então a cópia do diretório local não tem colocação a que atribuir a divergência.
Quem confere a cópia na gravação é o `confirmReplica` (bytes + sha-256 do que o nó mediu).

**A leitura não cria diretório.** `readBody` resolve `rede.storage.root` direto, sem o
`createDirectories` do `root()`: um GET num Control Plane que nunca recebeu upload não escreve em
disco, e uma falha de disco responde 409/410 em vez de virar 500 num download.

**Verificação:** `StorageLocalBodyServingTests` 7 (serve do nó local; 409 sem corpo; raiz do CP tem
prioridade; truncado é 410; sem nó local lê a raiz; réplica 0 não cai para o nó; leitura não cria o
diretório);
`StorageScrubberReadBackTests` 5 (1 novo: sumiço da réplica 0 não é escondido e a cópia de outro nó
não é acusada); `NetworkStorageReplicationTests` 8 (1 novo pela rota real). Mutações: sem fallback,
ordem invertida, sem conferência de tamanho, réplica 0 com fallback, varredura relendo todas as
cópias, `readBody` voltando a chamar `bodyPath` — 6 de 6 derrubam.

## 5.5.1 O download não serve cópia que o catálogo marcou como não-conferente

O §5.5 fez o `readBody` cair para o corpo do nó local. O `STALE` já existia antes (confirmação com
digest errado, poda de designação vencida) e ganhou mais um produtor nos §5.7/§5.8 (a varredura do
próprio disco). Ficava um buraco entre eles: a leitura local olhava **só o arquivo**. Um nó marcado
`STALE` — pela confirmação com digest errado, pela poda de designação vencida ou pela varredura do
próprio nó (§5.7/§5.8) — continuava servindo o corpo em `GET /network/storage/objects/{objectId}`, e é por
esse download que a réplica de **outro** nó recebe o objeto. O catálogo dizia "não confere" e a rota
entregava assim mesmo.

| situação da leitura local | antes | agora |
|---|---|---|
| réplica 0 (`rede.storage.root`), com ou sem corpo de nó | servia | **serve** (é o arquivo do upload; o CP é dono do disco) |
| corpo do nó, linha `OK` para o dono do disco | servia | serve |
| corpo do nó, linha `STALE`/`PENDING_REMOTE`/`GONE` | **servia** | **`409 STORAGE_REPLICA_STALE`** com o estado na mensagem |
| corpo do nó, sem linha de colocação para ele | servia | serve — o PUT autenticado grava o corpo antes de confirmar, e recusar por ausência transformaria essa janela em 409 |
| disco sem identidade de nó (`ownerNodeId()` nulo) | servia | serve — não há colocação a cobrar (instalação do CP, não um runtime) |
| corpo só na raiz do CP **e** cópia de nó ao lado | servia a raiz | serve a raiz, sem exigir a cópia do nó |

Quem decide é o dono do disco, não o id que veio na requisição: `exigirCopiaServivel` pergunta ao
`NodeBodyStore` de quem é este disco (`node.json` + `api-key` 0600, §5.6) e cobra a colocação **desse**
nó. O `409` não lista bytes nem digest: a cópia não é boa, e quem quer o objeto usa outro nó.

**O que continua fora:** a leitura da réplica 0 **não** é cobrada, porque a réplica 0 não tem linha de colocação de nó — quem
prova a integridade dela é a varredura (§4.1), que a relê.

**Verificação:** `StorageLocalBodyServingTests` **14** (4 novos: `STALE` não é servida e o `409` traz o
estado; `OK` continua servida; corpo sem linha continua servido; disco sem identidade não é cobrado).
Mutações: leitura local deixando de exigir cópia `OK`, só `GONE` recusado, ausência de linha recusando
— **3 de 3 derrubam**.

## 5.6 Inventário do disco do nó: o que ele tem contra o que o catálogo promete

O §5.4 fez o nó guardar, e o §5.5 fez o Control Plane servir do disco local. Faltava a pergunta que
liga os dois: **o que está de fato no disco deste nó, comparado com o que o catálogo diz que ele
deve ter?** Sem ela, três coisas ficavam invisíveis — colocação removida deixava o arquivo para
sempre no disco de quem contribui, a varredura só relia a réplica 0, e arquivo trocado no diretório
do nó não aparecia em relatório nenhum.

### Quem é "este nó"

O dono do disco sai das credenciais que o runtime **já** grava: `$NODE_HOME/node.json` (o id) e
`$NODE_HOME/api-key`. Não existe propriedade paralela `rede.storage.node-id`: dois lugares dizendo
de quem é o disco, e o segundo é o que ninguém atualiza. Quando `rede.storage.node-body-root`
aponta para `$NODE_HOME/objects`, as credenciais são lidas no pai; apontando para `$NODE_HOME`
direto, nele mesmo.

`api-key` legível por **grupo ou outros** anula o nó: `node.json` sozinho não prova nada, e uma
credencial legível por outro usuário é o que um atacante lê para se passar pelo nó. `node.json`
ilegível, id fora de `[A-Za-z0-9_-]{1,64}` ou credencial ausente também anulam.

### As rotas

| rota | o que devolve |
|---|---|
| `GET /network/storage/inventory` | `held`, `missing`, `divergent`, `orphan`, `orphanBytes`, `heldBytes` |
| `POST /network/storage/inventory/purge?dryRun=` | `removed`, `kept`, `freedBytes` |

As duas exigem credencial de nó (`X-Node-Id` + `X-Node-Key`) e o perfil de armazenamento. O serviço
ainda confere que **o nó autenticado é o dono do disco** — token válido de outro nó responde 403,
não lê o disco desta máquina.

### Órfão, ausente e divergente são coisas diferentes

| campo | significado | o que se faz |
|---|---|---|
| `orphan` | arquivo no disco que nenhuma colocação **viva** deste nó reivindica — sem linha nenhuma, ou com linha `GONE` (§5.6.1) | poda pode apagar (é o único caso) |
| `missing` | colocado e **ausente** do disco; `state` diz se era `OK` (perda) ou `PENDING_REMOTE` (a tarefa ainda não rodou) | re-replicar / esperar |
| `divergent` | no disco e o sha-256 **não confere** | re-replicar — **nunca** apagar aqui |

### 5.6.1 A cópia `GONE` continua ocupando o disco — a poda passa a recolhê-la (ciclo 77)

A coleta de lápides (§4) e a cura (§5.1.1) marcam a cópia `GONE` e **devolvem o espaço na conta de
folga cedida**. No disco do participante, nada acontecia: o protocolo só tem `OBJECT_PUT` e
`OBJECT_GET`, não existe tarefa de apagar, e a poda — que o doc dizia recolher — chamava de órfão
apenas o arquivo **sem** linha de colocação. `GONE` tem linha, então nunca entrava. O participante
cedia 100 GB, o objeto era excluído, o painel mostrava o espaço livre de volta e o disco dele seguia
cheio.

Agora o critério é **"nenhuma colocação viva reivindica o arquivo"**: `OK` e `PENDING_REMOTE` protegem
(o catálogo promete a cópia), `STALE` também protege (pode ser a única cópia possivelmente boa —
apagá-la antes de o Control Plane repor transformaria divergência em perda), e `GONE` não protege.
`freedBytes` continua medido com `Files.size` do que de fato saiu.

A poda continua sendo ato de **operador**, com `dryRun` como padrão (§5.1, mesmo critério do
healing): o nó mostra o que é reclamaível e quem opera decide. Automatizar isso num ciclo do runtime
seria apagar disco de quem contribui sem ninguém olhar.

**Verificação:** `NodeStorageInventoryTests` **+1** (12 no total): `GONE` aparece como órfão e a poda
o apaga; `OK` e `STALE` ficam no disco. Mutações: `GONE` voltando a ser intocável, e a lista intocável
invertida (poda apagando o que o catálogo promete) — **2 de 2 derrubam**.

A poda **só** apaga órfão. Cópia divergente é a única cópia possivelmente boa do objeto: apagá-la
antes de o Control Plane re-replicar transformaria divergência em perda. E `dryRun` é o padrão: o
operador vê o número antes de liberar disco de quem contribui.

`orphanBytes` é medido, não estimado. Sem instalação (`node-body-root` ausente ou sem credencial) a
rota responde `409 STORAGE_NODE_BODY_DISABLED` em vez de relatório vazio — vazio diria "nada falta,
nada sobra", que é uma afirmação.

`purge` é `POST` e por isso está na lista explícita de `WriteRouteInterceptor`: o nó não tem sessão
de navegador, e a credencial é conferida no controller (fail-closed, como `objects/*/replica`).

### O que NÃO está entregue

| item | por quê |
|---|---|
| o Control Plane **ler** o inventário de outro nó | o CP não inicia conexão para o nó (NAT; o brief proíbe cadastrar endereço). Quem chama é o nó, na própria URL do CP, e é o CP que responde |
| ~~a varredura reler o corpo do nó local~~ | entregue no §5.7 |
| conferir o disco de **outro** nó | o nó devolve o que mediu no próprio disco — §5.8 |
| poda automática por colocação | apagar disco de quem contribui é ato de operador, com o número na mão (§5.1, mesmo critério do healing) |

**Verificação:** `NodeStorageInventoryTests` **11** (conferido, ausente, designação pendente com
estado, divergente, órfão medido, poda seca, poda só de órfão, divergente preservado, outro nó não lê,
credencial legível anula o nó, sem instalação é 409) e `NetworkStorageInventoryTests` **4** pela
rota real (órfão + poda seca, poda real preservando o colocado, outro nó 403, sem chave 401).
Mutações: poda apagando divergente, sem checagem de dono, órfão incluindo o colocado, `dryRun`
ignorado, digest não conferido, credencial legível aceita, purge fora do interceptor — **7 de 7
derrubam**.

## 5.7 A varredura relê também o corpo do nó local

O §5.6 fez o processo saber de quem é o disco (`NodeBodyStore.ownerNodeId()`). Antes disso o
`StorageScrubber` só relia a réplica 0, e isso deixava um ponto cego: objeto replicado para o nó
local podia ser **trocado no disco dele** e a varredura continuava dizendo "conferido". O catálogo
prometia uma durabilidade que o arquivo não tinha.

Agora a varredura percorre as cópias confirmadas e relê **só** as que estão no disco desta
instalação:

| cópia | relida? | por quê |
|---|---|---|
| réplica 0 (raiz do Control Plane) | sim, por `openReplicaZeroBody` | é o arquivo do upload, nesta máquina |
| colocação cujo `nodeId` é o dono deste disco | sim, por `openNodeBody` | o diretório do nó local é local |
| qualquer outro nó | **não** | o CP não inicia conexão para o nó (NAT; o brief proíbe cadastrar endereço) |

O `openNodeBody` é simétrico ao `openReplicaZeroBody`: abre **só** o arquivo do diretório do nó
(`rede.storage.node-body-root`), **sem** cair para a raiz do CP. Sem essa separação, um corpo da
raiz esconderia a troca no diretório do nó — o mesmo sumiço-da-réplica-0 que o §5.5 já tinha
fechado do outro lado.

`bodiesRelidos` conta **uma leitura por cópia relida**. Antes o laço percorria todas as cópias OK e
relia o mesmo arquivo local para cada uma, contando N leituras de um arquivo só; e com a raiz
vazia acusava de divergente a cópia de outro nó que estava íntegra.

Quando este processo **não** guarda corpo de nó (`node-body-root` ausente), o `NodeBodyStore` é
nulo, `ownerNodeId()` não entra na conta e a varredura relê só a réplica 0 — comportamento
declarado, não uma dedução.

**Verificação:** `StorageScrubberReadBackTests` **8**, sendo **3 novos**: corpo do nó local com
digest diferente é reportado com a `replica`/`nodeId` certos; corpo do nó local intacto não vira
acusação; cópia de **outro** nó não é relida como se fosse deste disco. Mutações: nunca reler o
corpo do nó local (volta ao ponto cego), reler qualquer cópia como local, `openNodeBody` caindo para
a raiz do CP, dono do disco ignorado, contagem de `bodiesRelidos` sem a cópia do nó — **5 de 5
derrubam**.

## 5.8 O nó confere o próprio disco e devolve o que não confere

O §5.7 fechou a releitura do disco da instalação em que o Control Plane roda. Ficava de fora a
cópia de **todo outro nó**: ela está num disco que o Control Plane não alcança (NAT; o brief proíbe
cadastrar endereço), e a varredura do CP jamais a conferia. Um arquivo trocado lá continuava
contando como durabilidade.

Quem tem acesso ao disco é o dono dele. Agora o nó relê as próprias cópias e devolve o que mediu:

| rota | corpo | devolve |
|---|---|---|
| `POST /network/storage/scrub` | `[{ "objectId", "actualSha256" }]` | `{ "nodeId", "stale" }` |

Credencial de nó (`X-Node-Id` + `X-Node-Key`) e perfil de armazenamento, como as demais rotas de
Storage do nó. A rota está na lista explícita do `WriteRouteInterceptor` (o nó não tem sessão de
navegador) e o `AutomatedWritePathsTests` a conhece.

### O que o Control Plane aceita do relatório

**Só a cópia que é deste nó.** O serviço filtra por `node.id()` antes de qualquer escrita: um nó que
liste o `objectId` de outro não muda nada. Essa guarda não é detalhe — sem ela, qualquer participante
derrubaria a durabilidade do cluster com um `POST`, que é o ataque mais barato que a rede pode ter.

**Digest esperado vem do catálogo, nunca do relatório.** O nó declara só o que **mediu**
(`actualSha256`); tamanho, réplica e o digest esperado saem da colocação. Se o nó escolhesse o
esperado, faria o próprio conteúdo passar por íntegro.

**Idempotente.** Cópia já `STALE` ou `GONE` não é regravada nem re-auditada: um nó que reenvia o
mesmo relatório não infla a auditoria nem muda o estado de novo. O estado vai para `STALE` pelo mesmo
caminho `marcarDivergente` da confirmação divergente — a ação é a mesma (re-replicar, **nunca**
apagar), e o healing do §5.1 já sabe ler `STALE`.

### O que ainda não está entregue

O nó **roda** esta varredura por conta própria: `exec_storage_scrub` em `deploy/node-runtime/node-runtime.sh`
mede o próprio disco a cada ciclo, **depois do heartbeat e antes de pedir tarefa** (uma varredura
longa não pode atrasar o heartbeat, que é a única saída do nó), em lotes, e entrega por
`POST /network/storage/scrub`. Nó sem `OBJECT_PUT` na config assinada não manda relatório vazio. A
divergência que ele aponta agora **é tratada pela cura** (§5.1.1).

**Verificação:** `scripts/tests/node-executor-test.sh` cobre o runtime (entrega o sha medido, não
declara divergência por erro de I/O, não manda relatório de nó sem `OBJECT_PUT`). `StorageNodeScrubTests` **4** (cópia própria fica `STALE`; nó não rebaixa a cópia de
outro; já `STALE` não é regravada nem re-auditada; digest esperado vem do catálogo) e
`NetworkStorageNodeScrubTests` **3** pela rota real (cópia própria `STALE`; intruso não rebaixa a do
dono; sem chave é 401). Mutações: sem filtro por dono, sem idempotência, rota fora do interceptor,
relatório engolido (`stale` sempre zero) — **4 de 4 derrubam**.

## 5.9 Investigação: o resumo de bucket somava versão substituída (corrigido); a cota conta o que o download não entrega (pendente)

Duas contas do mesmo catálogo não fechavam. As duas foram medidas contra o SQL de verdade.

### 5.9.1 O resumo por bucket somava o que o download não entrega — corrigido

`summarizeBuckets` (§17, painel) usa `state <> 'DELETED' and superseded_by is null` — o que o
download entrega. `bytesOwnedBy` (cota, §2.3 do doc 12) **também**: foi escrito assim de propósito e
tem teste (`StorageOwnerQuotaTests`).

O que estava errado era a **explicação**: ela dizia que a conta da cota cobria o que o participante
ocupava. Não cobre — com versionamento, dez reescritas deixam nove versões no disco e só a corrente na
conta; e a versão corrente substituída só sai do disco pela coleta. A cota é do **conteúdo entregue**,
não do **espaço ocupado**. O doc 12 §2.3 diz isso agora.

**Consequência medida e aceita:** reescrever a mesma chave com um corpo novo **acrescenta** à conta e
não desconta a versão que saiu da corrente, então o PUT de reescrita pode receber 507 antes do objeto
que só ele ocupa. É o preço de conferir a cota onde o corpo é medido (`S3OwnerQuotaTests`, o teste de
reativação, registra o número).

### 5.9.2 O download de uma cópia remota, e o `respond` sem a checagem do `head` — pendente

Investigação registrada, não corrigida. O que está no código hoje:

| ponto | o que faz |
|---|---|
| `StorageContentService.respond` | exige `location` não vazia (há cópia `OK` em algum nó) e chama `storage.readBody(objectId)` |
| `StorageCatalogService.readBody` | lê o disco **desta** instalação (§5.5, §5.5.1); não busca no nó remoto |
| resultado quando a cópia é só de outro nó | **`409`**, embora o catálogo afirme cópia íntegra e o `HEAD` responda `200` com `Content-Length` |
| `StorageContentService.respond` × objeto vencido | o `respond` **não** filtra vencido; quem chama (`servable`) filtra. Chamada direta à rota pública de mídia já passa pelo `servable` antes, então hoje o 404 acontece — mas a regra mora em quem chama, não na resposta |

Não é regressão: é a fase 3 dizendo que o Control Plane serve o que está no próprio disco. O caminho
que falta — o CP pedir o corpo ao nó que tem a cópia — é o mesmo que o rebalanceamento ativo (§16)
pede, e depende da rota de leitura por chave de nó. Fica declarado aqui para não ser redescoberto.

**Como conferir sem adivinhar:** `StorageScrubberReadBackTests`, `NetworkStorageReplicationTests` e o

## 5.10 A cópia que só existe na réplica 0 ganha uma cópia de nó

A fase 3 tem a colocação, o `OBJECT_PUT`, a confirmação e o healing das cópias ruins. Faltava a
pergunta mais simples: **quem pede a primeira cópia de um objeto que acabou de ser gravado só na
réplica 0?** Quando o upload termina sem nó elegível — nenhum nó com folga cedida naquele instante,
nenhum ativo, ou o objeto é anterior à colocação — o objeto fica com a réplica 0 (o disco do Control
Plane) e nada volta a pedir a cópia. O painel de durabilidade mede cópia de nó: o objeto aparece como
"sem redundância" e ninguém tem a mão para resolver, e desde o §5.9.2 o download também responde 409
quando quem atende não é o dono da réplica 0.

| rota (admin) | o que faz |
|---|---|
| `GET /admin/network/storage/replica-zero` | lista o que hoje está **só** na réplica 0, com o motivo de cada objeto que ficou sem destino |
| `POST /admin/network/storage/replica-zero?dryRun=false` | designa **uma** cópia (réplica 1) para cada um, `PENDING_REMOTE` |

A designação criada aqui **reserva** a folga cedida do nó na colocação (doc 17 §2.2): um objeto
adotado não é escolhido por cima da folga que outro objeto já prometeu.

**Quem é candidato** (`StorageCatalogPersistenceAdapter.withOnlyReplicaZero`): `STORED`, corrente
(`superseded_by is null`), com `sha256` e `bytes`, não vencido, **sem nenhuma colocação de réplica
diferente de 0**. Objeto sem colocação nenhuma também entra — é o caso mais comum. Cópia `STALE`,
`GONE` ou `PENDING_REMOTE` o tira da lista: essas já têm o healing de cópia ruim (§5.1.1), e pedir
outra réplica por cima duplicaria a transferência.

**A régua do destino é a da colocação, não uma segunda.** `StoragePlacementService.chooseReplica`:
folga **cedida** medida, região/domínio de falha, preferência de tipo de nó. Nó sem teto de disco
cedido não é escolhido (é a mesma recusa do `store`, §2.1 do doc 17).

**Idempotente de dois jeitos.** O objeto com qualquer colocação de nó sai da lista; e dentro da
chamada a trava é `catalog.copies(objectId)` não vazio — que pega o caso de duas instâncias pedindo
ao mesmo tempo, ou o objeto repetido na página. Sem a segunda, duas chamadas concorrentes gravariam
duas `PENDING_REMOTE` com a réplica 1 e a confirmação da segunda cairia em "já foi confirmada".

**O que ela não faz:** não move réplica existente, não substitui cópia `STALE`/`GONE`, e não dispara
o `OBJECT_PUT` — quem manda gravar é o despacho da réplica, como em toda designação. O padrão da rota
é **seco**, e o que foi adotado é auditado (`STORAGE_REPLICA_ADOPTED`).

**Efeito medido (e aceito), do §5.9.2:** a adoção cria a **designação**, não a cópia. Até o nó
confirmar, o objeto continua sem cópia `OK` e o download de um Control Plane que não é dono da réplica 0
continua respondendo 409. Adotar alivia a durabilidade; o caminho de leitura remota continua pendente.

**Verificação:** `StorageReplicaAdoptionTests` **8** (objeto só na réplica 0 ganha nó; a segunda
chamada não pede outra; objeto que já tem cópia não é candidato; sem nó elegível aparece com o motivo;
dry run mostra o destino e não grava; vencido e lapidado ficam fora; a escolha é a da colocação e não
"o primeiro da lista"; objeto repetido na consulta já designado não ganha outra designação).
`StorageReplicaAdoptionPersistenceTests` **5** no SQL real (sem colocação é candidato; réplica 0 não
conta como cópia de nó; `OK`/`PENDING_REMOTE`/`STALE` tiram da lista; vencido/lapidado/PENDING ficam
fora e prazo futuro ainda vale; o limite é respeitado). `AdminStorageReplicaAdoptionTests` **3** pela
rota (conta comum é recusada na leitura e na adoção; admin vê {considered, adopted, skipped}; o seco
mostra o nome do objeto com `NO_NODE_ELIGIBLE` e nada é gravado). Mutações: sem a trava de `copies`,
`dryRun` gravando, a consulta contando a réplica 0 como cópia de nó, o filtro de vencido virando
no-op, a consulta com `cross join` — **5 de 5 derrubam**.

## 5.11 A designação que ninguém confirma pode ser solta sem ligar o auto-heal

A soltura de `PENDING_REMOTE` vencida existe desde o §2.2 — mas morava **dentro** do
`StorageReplicationWorker`, que nasce desligado (`rede.storage.replication.auto-heal-enabled=false`).
Na instalação de fábrica, uma designação cujo nó sumiu depois do despacho (tarefa perdida, disco
cheio, nó revogado) durava para sempre:

| quem pergunta | o que respondia |
|---|---|
| `StorageHealer` | `ALREADY_DESIGNATED` — "a lacuna tem dono" (o dono não existe mais) |
| adoção de réplica única (§5.10) | o objeto saía da lista, porque `PENDING_REMOTE` já conta como colocação de nó |
| operador | nada: não havia rota de leitura nem de escrita para essa linha |

O painel mostrava durabilidade baixa, o scrub apontava a lacuna e o qualificador da duplicidade
(§5.1.1, que desconta a reserva) segurava espaço para uma cópia que não vinha.

| rota (admin) | o que faz |
|---|---|
| `GET /admin/network/storage/pending?limit=` | as pendências, da mais antiga para a mais nova, com `objectId`, `bucket`, `key`, `replica`, `nodeId`, `designatedAt`, `ageMinutes` e `expired` |
| `POST /admin/network/storage/pending/release?dryRun=false&maxAgeMinutes=&limit=` | as vencidas viram `GONE`, uma linha de auditoria `STORAGE_PENDING_RELEASED` por designação solta |

**Uma regra só.** A varredura saiu do worker para `StoragePendingRelease`, e o worker passou a chamar
este serviço — não há segunda cópia da lógica nem segundo prazo. O prazo é o mesmo
`rede.storage.replication.pending-max-age-minutes` (60), e a rota aceita `maxAgeMinutes` para o ato
pontual (piso de 1 minuto). A idade é a de `verified_at`, que `savePlacement` grava como o instante da
designação. **Linha sem `verified_at` conta como vencida**: não dá para provar que é nova, e assumir
"nova" deixaria a pendência eterna exatamente quando o dado está incompleto.

**O que a soltura faz com a linha.** `GONE`, nunca apagada: o histórico continua mostrando que houve
uma tentativa, e a linha deixa de contar como ocupação, como reserva de folga (doc 17 §2.2) e como
dono da lacuna. O corpo no nó não é tocado — quem apaga arquivo de participante é a poda dele
(`/network/storage/inventory/purge`), não o Control Plane.

**O que a soltura não faz.** Não designa a cópia nova (isso é do `/storage/heal`, e da adoção de
réplica única quando não há nenhuma cópia de nó), não liga o auto-heal e não confirma nada. Uma
confirmação que chegue depois da soltura é recusada com `409 STORAGE_REPLICA_ALREADY_CONFIRMED`.

**O caminho do operador, inteiro, sem worker:** a pendência fica vencida → `GET /pending` mostra qual
é → `POST /pending/release?dryRun=false` a solta → `POST /nodes/storage/heal` volta a designar, com o
número de réplica depois do maior existente.

**Não há rota sem admin, e não é o controller que garante isso.** Toda rota `/admin/**` passa pelo
`AdminRouteInterceptor` global: sem sessão é `401`, sessão válida sem o papel é `403`. A chamada de
`requireAdmin` no controller continua como defesa em profundidade, como em todo controller de admin;
uma mutação que a remove **não derruba teste nenhum**, e é o comportamento certo — o discriminante de
autorização desta rota é o interceptor. O que os testes fixam é o `403` de sessão válida sem papel.

**Verificação:** `StoragePendingReleaseTests` **8** (vencida vira `GONE` e a lacuna fica sem
`PENDING_REMOTE`, com auditoria; recente não é solta; a leitura mostra as duas com a ordem e a idade,
e o prazo da chamada muda a mesma régua; o seco mostra sem gravar; linha sem `verified_at` conta como
vencida; o prazo da chamada vence o padrão; o teto limita o lote; a solta devolve a reserva de folga
ao nó). `AdminStoragePendingReleaseTests` **5** pela rota (conta comum é recusada na leitura e na
soltura; sessão válida **sem** o papel recebe `403` — não `401`; o seco mostra a vencida com `key` e
`nodeId` e não grava; leitura e soltura real devolvem a mesma lista; e o caminho completo: antes da
soltura o `/storage/heal` responde `ALREADY_DESIGNATED`, depois deixa de responder).
`StorageReplicationWorkerTests` **3** seguem verdes com o worker chamando o serviço.
Mutações (**8 de 8 derrubam**): soltar sem olhar a idade; `dryRun` gravando; soltar deixando a linha
`PENDING_REMOTE`; linha sem `verified_at` nunca vencendo; a leitura marcando tudo como vencido; o
`maxAgeMinutes` da chamada ignorado; o teto ignorado; a auditoria por linha removida.

harness `storage-migration-test` cobrem o caminho local; o caso remoto não tem teste porque o caminho
não existe.

## 5.12 A cópia de um nó revogado não é durabilidade

Revogar é a única transição de nó que **não tem volta**: as chaves caem na mesma transação
(`transitions` → `keyService.revokeAllForNode` + certificados) e o `approve` recusa o retorno
(`409 NODE_REVOKED`). O nó deixa de autenticar, de receber tarefa e de ser escolhido para réplica
(`StoragePlacementService.storageReady` exige `ACTIVE`).

**O que faltava era a leitura.** A varredura contava toda cópia `OK` — inclusive a de um nó revogado
— como durabilidade confirmada. Um objeto com a réplica 0 e uma cópia só no nó revogado respondia
"2 de 2": não entrava em `underReplicated`, o `healing` nunca recebia a lacuna, e o painel mostrava
uma durabilidade que existia apenas no catálogo. O objeto ficava a **uma perda do disco do Control
Plane** de sumir, e ninguém sabia.

### Agora

- **`GET /admin/network/nodes/storage/scrub`** não conta mais a cópia de nó revogado. O objeto aparece
  em `underReplicated` (e o healing pode repor) e a cópia que saiu da conta aparece num campo próprio,
  `onRevokedNode` (`objectId`, `replica`, `nodeId`) — é a explicação de um objeto que "tinha 2 cópias"
  e agora tem 1;
- **`GET /admin/network/nodes/{id}/removal-impact?planned=REVOKED`** diz, **antes** do ato, o que a
  revogação leva junto: `objectsHeld` (cópias `OK` no nó), `objectsLosingLastNodeCopy` e a lista
  `losesLastCopy` (`objectId`, `bucket`, `key`, `replica`, `bytes`). Teto de 500 objetos, com
  `truncated` quando bate.

As regras do impacto, e por quê:

| item | regra | motivo |
|---|---|---|
| o que o nó guarda | só cópia `OK` | `STALE`/`PENDING_REMOTE`/`GONE` não é corpo bom no disco dele |
| objeto contado | só `servable()` (não `DELETED`) | lápide não é algo que alguém baixe |
| "sobra alguma?" | cópia `OK` de **outro** nó, que não esteja revogado | cópia num nó já revogado também não serve; a pergunta é o que resta **depois** |
| réplica 0 | **não** conta como cópia de nó | o brief conta durabilidade por cópia de nó; o Control Plane é um domínio próprio, não um storage node |
| `warning` | só com `planned=REVOKED`, nó ainda não revogado e ao menos um objeto perdido | depois de revogado o dano está feito; avisar de novo não ajuda |

**Não é um passo da revogação.** Designar a cópia nova é do healing e da adoção, e o healing nasce
desligado de fábrica (§2.2). Fazer a revogação disparar designação ligaria, por efeito colateral,
transferência de corpo pela rede de quem participa. A ordem que o painel deve sugerir é: ler o
impacto → `POST /admin/network/nodes/storage/heal` para o que importa → revogar.

**Verificação:** `StorageDurabilityTests` (+3: cópia em nó revogado sai da conta e a lacuna aparece;
cópia em nó ativo continua contando; nó fora do cadastro é desconhecido, não revogado).
`NodeRemovalImpactTests` **10** pela rota (objeto sem outra cópia de nó aparece com `key` e `replica`;
com outra cópia viva não aparece; cópia no outro nó só conta se o outro não estiver revogado; `STALE`
não conta como guardada; lápide não entra; nó já revogado não avisa de novo; `SUSPENDED` não conta
como saída; a réplica 0 não substitui cópia de nó; sem admin é `401`/`403`; nó inexistente é `404`).
Mutações (**8 de 8 derrubam**): a cópia revogada voltar a contar; o nó revogado não ser detectado; a
cópia de outro nó revogado contar como saída; lápide entrar na conta; `STALE` contar como guardada;
réplica 0 contar como cópia de nó; `warning` sempre verdadeiro; `SUSPENDED` contar como saída.
Sem migração nova.

## 5.13 A cópia divergente é devolvida antes de a lacuna ser reposta (ciclo 94)

A cura fazia a lacuna primeiro e a divergência depois. No caminho da lacuna o
`StoragePlacementService.chooseReplicas` conta como **ocupado** todo nó com cópia `OK` — inclusive o
nó cuja cópia está divergente, porque ela ainda está `OK` no catálogo naquele instante. O resultado
de uma rodada que encontrava as duas coisas para o mesmo objeto era este:

1. a lacuna não achava candidato (o único nó livre estava "ocupado" pela cópia ruim);
2. a divergência virava `GONE` logo em seguida e o espaço era devolvido;
3. a rodada **terminava** com o objeto em uma cópia só e nada a caminho.

O objeto só era reposto na rodada seguinte — e rodada de healing é operada, não contínua. Entre as
duas ele ficava com a durabilidade de um disco só, que é exatamente o estado que o §9 do brief chama
de sem redundância externa.

### Agora

A divergência é tratada **antes** da lacuna, na mesma rodada e no mesmo `heal`. Devolver o espaço
primeiro tira o nó da conta de `chooseReplicas`, e a designação que vem logo depois já pode escolher o
nó que estava ocupado pela cópia ruim. O que **não** mudou:

- a cópia divergente vira `GONE`, nunca é apagada do disco de participante;
- a réplica 0 continua intocada quando é ela que diverge (`REPLICA_ZERO` só audita);
- a réplica nova entra `PENDING_REMOTE`: quem diz "a cópia existe" é o nó, com o digest que mediu;
- nada é removido antes de a cópia nova ser confirmada — a `GONE` só deixa de contar como espaço.

**Verificação:** `StorageHealerTests` **+1** — `nd_x` com cópia divergente e `nd_y` livre: a mesma
rodada grava `nd_x` → `GONE` **e** `nd_y` → `PENDING_REMOTE`, nessa ordem. Mutação: devolver a
lacuna para antes da divergência — **derruba**.

## 5.14 A réplica 0 divergente pára de servir — e de ser reescrita a cada cura (ciclo 97)

A réplica 0 é o disco do próprio Control Plane. A varredura relê esse disco (§5.7), acha o corpo
trocado e o healing só **auditava** `STORAGE_REPLICA_ZERO_DIVERGENT`: a linha continuava `OK` no
catálogo. Duas consequências:

1. **`StorageCatalogService.readBody` servia o corpo divergente.** A leitura da raiz do CP era
   decidida por `Files.isReadable`, sem olhar o estado da colocação. Essa rota é de onde o destino
   de uma replicação **puxa** o objeto (`GET /network/storage/objects/{id}`), então mandar replicar
   um objeto cuja réplica 0 não confere espalhava o corpo que o catálogo já negava. O `STALE` da
   cópia de nó já era cobrado ali (`exigirCopiaServivel`, §5.5.1); a réplica 0 ficava de fora
   porque não tem `NodeBodyStore`.
2. **A mesma linha seria reescrita em toda rodada.** A réplica 0 `STALE` entra em `copiasStale()`, e
   `repor` a gravaria `STALE` outra vez: uma escrita e um registro de auditoria por objeto por
   `heal`, sem mudar estado nenhum.

### Agora

- o healing da réplica 0 grava `STALE` — **nunca** `GONE`: o arquivo fica na raiz e a cura não apaga
  disco do Control Plane. O digest esperado fica na linha, que é contra ele que a próxima releitura
  compara;
- `readBody` passa a cobrar a linha da réplica 0 (`copies(...)` com `replica = 0`), seja qual for o
  dono — `control-plane` ou o id do nó que gravou. `STALE`/`GONE` → `409 STORAGE_REPLICA_STALE`.
  Sem linha, a leitura continua valendo: objeto gravado antes da colocação do Control Plane existir
  nunca foi declarado divergente por ninguém;
- a réplica 0 sai do laço de cura de `STALE`: ela não é designada e não tem nó para onde ir. Quem a
  resolve é reescrevê-la; a lacuna que o `STALE` abre já é tratada pela designação de cópia de nó no
  mesmo `heal`.

**Verificação:** `StorageLocalBodyServingTests` **+1** (réplica 0 `STALE` → `409` em vez do corpo);
`StorageHealerTests` **+1** e um reescrito (a réplica 0 divergente vira `STALE` com o digest do
catálogo; a réplica 0 já `STALE` não é reescrita nem re-auditada). Mutações: tirar a guarda do
`readBody` e devolver a réplica 0 ao laço de `STALE` — **2 de 2 derrubam**.

## 5.15 A varredura pagina por `(bucket, object_key)`, não só pela chave (ciclo 102)

A varredura de durabilidade sem bucket (`GET /admin/network/nodes/storage/scrub`) lê o catálogo
inteiro em páginas de até 200. A consulta ordenava por `(bucket, object_key)` e a página seguinte
pedia `object_key >= última_lida` — **sem o bucket**. A ordenação era total; o filtro não era.

O efeito: com `fotos` cheio de `gato-*.jpg`, o fim da página mandava a próxima procurar chave
`>= gato-…`, e `midia/a.mp4` (bucket posterior, chave menor) era **pulado para sempre**. A varredura
nunca o visitava, e um corpo corrompido ali nunca aparecia em `divergent` — a durabilidade que o painel
mostra para esses objetos era a do catálogo, sem ninguém ter relido o disco.

### Agora

- o cursor é o **par** `(bucket, object_key)`, na mesma ordem do `order by`, e é **exclusivo**: o item
  do cursor não volta (`>` no par; a primeira página é uma consulta sem cursor);
- `listAll(afterBucket, afterKey, limit)` — o port deixou de receber só a chave. O javadoc antigo
  afirmava "não perde nem duplica"; a ordenação era total, mas o filtro pulava;
- o `StorageScrubber` guarda `afterBucket` junto de `after`.

**Verificação:** `StorageCatalogBucketsPersistenceTests` **+1** no SQL real (páginas de 2 sobre
`fotos/m`, `fotos/z`, `midia/a`, `midia/b` devolvem cada objeto uma vez); `StorageScrubberReadBackTests`
**+1** com **201 objetos** (200 em `fotos` e `a.mp4` em `midia`), porque o scrubber lê páginas de 200 e
com menos objetos o cursor nem é usado. Mutações: cursor só por chave; cursor inclusivo (`>=` no par);
scrubber sem o bucket no cursor — **3 de 3 derrubam**.

Um cursor inclusivo não quebra uma asserção de conteúdo: ele **repete** o último item e a varredura
entra em laço. O teste de SQL tem guarda de iteração para falhar rápido em vez de estourar a memória.

## 5.16 A durabilidade conta só a cópia de nó que pode servir

O §5.12 tirou da conta a cópia em nó **revogado**. Ficou faltando o irmão: o nó que parou de
operar **sem** ser revogado. A colocação e a varredura faziam perguntas diferentes sobre o mesmo nó:

| situação da cópia | colocação (`storageReady`) | varredura (antes) |
|---|---|---|
| nó `ACTIVE` | designa | conta |
| nó `SUSPENDED` | **não** designa | **contava** |
| nó `QUARANTINED` | **não** designa | **contava** |
| nó `REVOKED` | não designa | saída (§5.12) |
| nó fora do cadastro | não designa | conta (desconhecido) |

O objeto com réplica 0 + uma cópia num nó suspenso aparecia como "2 de 3" — faltava uma cópia só —,
quando na verdade a única cópia de nó vinha de uma máquina que o placement já não usava. A lacuna
não chegava ao healing e o objeto ficava a **uma perda do disco do Control Plane** de sumir, sem o
painel dizer. É o §25.11 do brief: "a indisponibilidade de um nó não comprometer arquivos com
redundância saudável" — e não se pode chamar de saudável o que a colocação já descartou.

### Agora

- A régua da varredura é a **mesma** da colocação: `NodeStatus.canOperate()`. Um status novo que
  deixe de operar entra aqui de graça, sem tocar no código da varredura.
- Nó **fora do cadastro** continua contando como durabilidade: a rede não sabe se a cópia está viva.
  Declarar saída abriria lacuna falsa, e o healing pediria a transferência de um corpo inteiro sem
  motivo. A diferença só aparece com o objeto tendo outra cópia — com uma só, os dois critérios dão o
  mesmo número.
- A cópia que sai da conta continua sendo listada em `onRevokedNode` (o campo do relatório não mudou
  de nome; é "cópia fora da durabilidade", e o nome é histórico).

**Verificação:** `StorageDurabilityTests` **+4** (`copiaEmNoSuspensoNaoContaComoDurabilidade`,
`copiaEmNoEmQuarentenaNaoContaComoDurabilidade`,
`noForaDoCadastroContinuaContandoComoDurabilidadeAoContrarioDoSuspenso`,
`aReplicaZeroDoControlPlaneNaoSaiDaContaQuandoONoDelaNaoOpera`). Vermelho antes: os dois primeiros,
com `confirmed` 2 em vez de 1. Mutações **4/4**: voltar à régua só de `REVOKED`; contar todo nó
cadastrado; tratar ausência de cadastro como "não serve" (esta só cai com o objeto tendo duas
cópias de nó); estender a régua à réplica 0 — esta derruba o teste de integração do healing, e foi
o defeito da primeira versão deste ciclo: a linha da réplica 0 aponta para o nó que hospeda o
Control Plane, que pode estar suspenso enquanto o processo serve normalmente.

**Lição do ciclo:** a régua nova é mais larga que a antiga, e régua mais larga encontra linhas que
não são do domínio dela. A réplica 0 é do Control Plane, não de nó; filtrar "só `ACTIVE`" sobre
`copies` incluiu o CP. Antes de generalizar uma régua, perguntar **quais linhas ela alcança** — e o
teste que só olha o caso novo (nó suspenso com cópia de nó) não pega a regressão: quem pega é o teste
de integração que confirma a cópia e espera a lacuna fechar.

### Correção do ciclo 162: a pausa pode ser seguida de uma confirmação legítima

O §25.10 do `storage-acceptance.sh` exigia que a pausa de um nó de armazenamento fizesse o objeto
aparecer em `underReplicated` ou em `onRevokedNode`. Falhava cerca de **uma rodada em duas**, e a
causa não era a regra desta seção — foi medida com log no `scan` e `select` no banco no instante da
falha:

- o relatório vinha `objectsScanned 1` com `confirmed 2`, e o nó em questão estava `PAUSED` no
  cadastro naquele exato momento;
- a varredura lê as cópias `OK` por `object_id` e o status do nó na mesma transação, e ainda assim
  contava o nó pausado. Logo, o que ela leu é **consistente com o estado anterior à pausa**: a pausa
  é uma transação à parte, e o executável do nó no teste (`node-executor.py`, o mesmo passo que
  confirma a réplica em `POST /network/storage/objects/{id}/replica`) também corre em paralelo ao
  `pause` e pode ter confirmado a cópia depois dele — uma confirmação **legítima**, ainda em
  `ACTIVE`, que a varredura lê corretamente.

**O que mudou:**

| afirmação | antes | agora |
|---|---|---|
| §25.10 | a pausa abre lacuna para o objeto, sempre | mede a cena: a cópia do nó estava `OK` antes da pausa e o objeto continua legível com o nó pausado |
| §25.11 | a cura repõe a cópia até o alvo | **mais**: o nó está `ACTIVE` de fato antes da cópia ser reposta |

O §25.11 ganhou a medida que faltava porque a recuperação podia "passar" repondo a cópia com o nó
ainda fora de operação — o objeto voltaria a contar uma máquina que o participante mandou parar, e o
§25.10 não veria. Hoje o nó é `resumido` duas vezes e confirmado `ACTIVE`; se não voltar, a rodada
falha com o estado no texto.

**Por que a asserção antiga não podia ficar mais fraca — e não foi o que se fez.** Com alvo 2 e dois
nós (`ALVO = replicasExpected`, sem o harness fixar nada), as cópias contadas são sempre o CP e um
nó. `confirmed`, `byDurability` e `nodesWithCopy` não dizem **qual** nó é o terceiro: com o scrubber
mutado para contar o nó pausado (`filter(p -> false)`), a asserção que olhava esses campos ficou
**verde em duas rodadas** — não discriminava. Uma asserção que aceita o relatório lido antes da
pausa também seria verde com a regra desligada. O que ficou medido é o que a pausa de fato controla
no teste: o objeto continua sendo lido, e a recuperação só conclui com o nó em operação.

Provas: `storage-acceptance` **15 PASS / 0 FAIL em 5 rodadas seguidas** (antes: ~4 falhas em 11
rodadas).

## 5.17 O corpo sem dono no catálogo é coletado — e o de nó não é apagado (ciclo 167)

**O que estava errado.** `StorageCatalogService.store` grava o corpo em `rede.storage.root` e
**depois** marca o objeto. A ordem é a certa — registrar "tem cópia" antes de o arquivo existir daria
objeto servível sem bytes — e o preço é a queda no meio: o processo morto entre os dois passos deixa
um `.bin` cujo id o catálogo não descreve. Como o nome do arquivo é o id e a próxima gravação usa
outro id, o resíduo ficaria no disco do Control Plane para sempre. Os caminhos de exceção restauram
pelo backup; `Error` e morte do processo não passam por eles.

### Agora

| rota | o que faz |
|---|---|
| `GET /admin/network/storage/bodies/orphans` | lista, sem apagar: `orphansToRemove`, `keptNodeBodies`, `skippedRecent`, `failed` |
| `POST /admin/network/storage/bodies/orphans/collect?dryRun=false` | apaga o que a leitura listou como apagável |

Decisões:

- **Id de nó nunca é apagado.** `catalog.storageNodeExists` (nó `ACTIVE` com perfil de storage)
  separa os dois casos: com nó de mesmo id, o arquivo pode ser a cópia de uma colocação que o banco
  perdeu, e o nó é a fonte da verdade do que guarda — ele entra em `keptNodeBodies` e fica. Sem nó, o
  id é do Control Plane (`so_`) e o arquivo é resíduo de gravação.
- **Janela de seguro de uma hora** (`skippedRecent`): entre criar o arquivo e gravar a linha existe
  uma janela, e apagar dentro dela mataria o upload que o usuário está enviando agora.
- **Só `.bin` é corpo.** O temporário do upload (`createTempFile` gera `.upload-<id>.<rand>.part`)
  fica: apagá-lo esconderia o upload em andamento. Nome que sobra sem id (`.bin`) não vira pedido.
- **Sem raiz, `installed: false`** — nunca "nenhum órfão" sobre um disco que ninguém leu. Diretório
  ilegível devolve `RAIZ_ILEGIVEL` em `failed`.
- **Não roda sozinha:** é o operador que chama, como a coleta de lápides e a varredura de multipart.
  Cada passada grava `STORAGE_ORPHAN_COLLECT_RUN` na auditoria com as contagens.

**Verificação:** `StorageOrphanCollectorTests` **7** (resíduo velho sai e o corpo com colocação fica;
id de nó fica listado; arquivo novo não sai; a leitura não apaga; temporário de upload fica; nome
sobrando não vira pedido; sem raiz = `installed: false`). Mutações: não isentar id de nó (1), ignorar
a idade (1), apagar no `dryRun` (1), sem a guarda do nome vazio (1), sem a checagem de raiz (1).
