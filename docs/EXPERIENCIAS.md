# Experiências — fundações dos jogos persistentes (R5)

Base backend para os jogos de longa duração de `/experiencias` (Taverna Idle, Mina Infinita,
Crônicas de Énóis, Última Fortaleza e Pescaria de Bolso), sem UI própria ainda. Tudo usa a
carteira/ledger oficial de Faíscas; **não existe moeda ou ledger paralelo**.

## 1. Estado persistente por jogo

- Migração: `V433__experiencia_persistent_states.sql`
  (`experiencia_persistent_states (user_id, game, version, state, updated_at, created_at)`).
- Jogos aceitos (`ExperienciaPersistente`): `taverna`, `mina`, `cronicas`, `fortaleza`,
  `pescaria`. Minigames de rodada continuam usando `POST /experiencias/rodada` e `/resultado`.
- `GET /experiencias/{game}/estado` (sessão obrigatória): devolve
  `{ game, version, state, updatedAt }`; sem linha ainda, `version = 0` e `state = {}`.
- `PUT /experiencias/{game}/estado` (sessão obrigatória) com
  `{ "expectedVersion": n, "state": { ... } }`: grava com **concorrência otimista** e responde
  `{ game, version: n+1, state, updatedAt }`. `expectedVersion` velha ou corrida de criação →
  `409 EXPERIENCIA_ESTADO_CONFLITO`; estado que não é objeto JSON ou acima de 32 KB →
  `400 EXPERIENCIA_ESTADO_INVALIDO`; jogo fora do catálogo → `400 EXPERIENCIA_PERSISTENTE_DESCONHECIDA`.
- O `state` é um documento JSON opaco para esta camada. Cada jogo futuro valida as próprias
  regras de transição (custos, tempos, limites offline) antes de chamar o salvamento.

## 2. Orçamento de emissão de Faíscas

- Migração: `V434__experiencia_emissions.sql` (`experiencia_emissions` + trava por jogo
  `experiencia_emission_locks`).
- `ExperienciaEmissionService.grant(userId, game, amountMf, ref, message)`:
  - Idempotente por `ref` (referência completa `experiencias:<game>:emissao:<userId>:<ref>`),
    com o crédito saindo pelo `CoinService.reward` (`REWARD` no ledger oficial) na mesma transação.
  - Tetos padrão (`EmissionLimits.DEFAULT`): **10 faíscas/dia** por jogador/jogo,
    **40 faíscas/semana** (janela de 7 dias) por jogador/jogo, **2.000 faíscas/dia** globais por
    jogo e no máximo **10 faíscas por concessão**. Valores são `mf` inteiros (1 faísca = 1.000 mf).
  - Estouro de qualquer teto → `429 EXPERIENCIA_ORCAMENTO_ESGOTADO` sem lançar no ledger;
    valor/ref inválidos → `400 EXPERIENCIA_EMISSAO_INVALIDA`.
  - A checagem é serializada por jogo (`SELECT ... FOR UPDATE` na linha de trava) para impedir
    duas requisições concorrentes de passarem pelo mesmo orçamento.
- `budget(userId, game)` devolve usado/limite de cada período para telas e regras dos jogos.
- Os limites da economia mais ampla continuam no ledger/orçamento global de emissão; esta camada
  é o teto específico de experiências e será usada por toda recompensa de Faíscas dos jogos
  persistentes.

## 3. Loja cosmética na carteira oficial

- `ExperienciaCosmeticShopService` + endpoints:
  - `GET /experiencias/loja/cosmeticos` (público): catálogo fechado no servidor com
    `{ id, game, priceMf, name }` (5 itens iniciais, de 10 a 20 faíscas).
  - `GET /experiencias/loja/cosmeticos/minhas` (sessão): ids cosméticos já possuídos.
  - `POST /experiencias/loja/cosmeticos/{itemId}/comprar` (sessão): compra direta usando
    `CoinService.purchase` (saída da conta + retorno à tesouraria, sem alterar o supply).
- A posse é derivada do próprio ledger (`PURCHASE` com ref determinística
  `experiencias:loja:<userId>:<itemId>`), então repetir a compra devolve `alreadyOwned: true`
  sem cobrar de novo; saldo insuficiente → `400 INSUFFICIENT_SPARKS`; item desconhecido →
  `404 EXPERIENCIA_COSMETICO_DESCONHECIDO`. Tudo é cosmético: nenhum item altera força,
  pontuação ou ranking.

## 4. Testes

`ExperienciaFoundationTests` (integração com H2/flyway, `TestAuthHelper` e `CoinService`):
estado persistente (401, 400, 409 de concorrência, limite de tamanho, isolamento entre contas),
loja cosmética (catálogo, posse, compra, retry idempotente, saldo insuficiente, item inválido)
e orçamento de emissão (idempotência, teto diário do jogador, semanal com reabertura após 7 dias,
global diário por jogo, orçamento separado por jogo e limites por concessão).

# Taverna Idle (R6 — backend)

Jogo persistente nº 16 (gerenciamento incremental). O estado vive em
`experiencia_persistent_states` (game `taverna`), com concorrência otimista pela versão e todo o
progresso calculado no **relógio do servidor** (nada de confiar no relógio do cliente). Moedas e
reputação da taverna são recursos internos de jogo: não são transferíveis nem convertíveis em
Faíscas; a única saída em Faíscas são os objetivos diários, pagos pelo orçamento oficial de
emissão.

## Endpoints

- `GET /experiencias/taverna` (sessão): cria o estado na primeira leitura (versão 1) e devolve a
  prévia do tick sem gravar nem mudar a versão. Resposta: `game`, `version`, `servidorEm`,
  `ultimaSincronizacao`, `moedas`, `moedasPorHora`, `reputacao`, `reputacaoPorHora`,
  `producaoLimitadaOffline`, `melhorias[]` (`id`, `nivel`, `nivelMax`, `proximoCusto`,
  `producaoPorHora`), `funcionarios[]` (`id`, `contratado`, `custo`, `requisitoMelhoria`,
  `requisitoNivel`, `bonusProducaoPercentual`, `bonusReputacaoPorHora`), `receitas[]` (`id`,
  `desbloqueada`, `requisitoCozinha`, `bonusProducaoPercentual`), `dia` e `objetivos[]` (`id`,
  `progresso`, `alvo`, `recompensaMf`, `concluido`, `resgatado`).
- `POST /experiencias/taverna/melhorar` `{ "expectedVersion", "melhoriaId" }` (sessão): compra a
  próxima melhoria com moedas da taverna; devolve o snapshot atualizado.
- `POST /experiencias/taverna/contratar` `{ "expectedVersion", "funcionarioId" }` (sessão):
  contrata um funcionário se o requisito e as moedas permitirem; devolve o snapshot.
- `POST /experiencias/taverna/resgatar` `{ "expectedVersion", "objetivoId" }` (sessão): resgata
  um objetivo diário concluído e credita Faíscas via `ExperienciaEmissionService` (ledger
  oficial); devolve `{ amountMf, alreadyGranted, taverna }`. Repetir o resgate devolve
  `alreadyGranted: true` sem cobrar orçamento de novo.

## Regras

- **Tick offline:** acumula `produção/hora × tempo decorrido` desde `lastTickAt` (com resto
  inteiro em milissegundos para não perder frações entre requisições), com **teto de 8 h** por
  sincronização (`producaoLimitadaOffline: true` quando o tempo excedeu o teto; o relógio não
  anda para trás e timestamp futuro é tratado como zero). Reputação acumula
  `12/h` base + `6/h` com o bardo. Ações materializam o tick e gravam `lastTickAt = agora`.
- **Melhorias:** `mesas` (inicial 1, máx 25, custo base 15 × 1,6^nível, +60/h por nível),
  `cozinha` (inicial 0, máx 20, custo base 40 × 1,7^nível, +45/h por nível) e
  `adega` (inicial 0, máx 20, custo base 60 × 1,75^nível, +30/h por nível).
- **Funcionários:** `criado` (120 moedas, +15% produção), `cozinheira` (260 moedas, exige
  cozinha ≥ 2, +25% produção) e `bardo` (600 moedas, exige mesas ≥ 3, +10% produção e +2
  reputação/h). Bônus de produção são aditivos sobre a produção base.
- **Receitas:** desbloqueadas por cozinha ≥ 1 (`sopa_raizes`), ≥ 3 (`ensopado_viajante`) e ≥ 5
  (`assado_casa`), cada uma +5% de produção.
- **Objetivos diários** (dia no fuso `America/Sao_Paulo`, resetam na virada): `melhorias` (2
  melhorias → 2 faíscas), `moedas` (300 moedas produzidas → 2 faíscas) e `reputacao` (4 de
  reputação → 1 faísca), totalizando 5 faíscas/dia dentro dos tetos de emissão (10/dia,
  40/semana). Ref idempotente `experiencias:taverna:emissao:<userId>:obj:<dia>:<objetivo>`.
- **Erros:** `401` sem sessão; `400 TAVERNA_REQUISICAO_INVALIDA`,
  `TAVERNA_MELHORIA_DESCONHECIDA`, `TAVERNA_FUNCIONARIO_DESCONHECIDO`,
  `TAVERNA_OBJETIVO_DESCONHECIDO`, `TAVERNA_MOEDAS_INSUFICIENTES`; `409
  EXPERIENCIA_ESTADO_CONFLITO` (versão velha), `TAVERNA_MELHORIA_MAXIMA`,
  `TAVERNA_FUNCIONARIO_BLOQUEADO`, `TAVERNA_FUNCIONARIO_CONTRATADO`,
  `TAVERNA_OBJETIVO_INCOMPLETO`; `429 EXPERIENCIA_ORCAMENTO_ESGOTADO` (orçamento de emissão).

## Testes

`TavernaIdleTests` (5 testes de integração com relógio mutável no contexto Spring e H2/Flyway):
estado inicial e prévia sem gravar, teto offline de 8 h, virada de dia/reset de objetivos,
primeiras melhorias/objetivos com pagamento idempotente na carteira, funcionários/receitas com
requisitos e bônus, nível máximo, bloqueio por orçamento de emissão sem perder o objetivo,
validação de requisições/401 e concorrência otimista cobrando uma única vez.

# Mina Infinita (R8 — backend)

Jogo persistente nº 17 (clicker incremental de mineração). Estado em
`experiencia_persistent_states` (game `mina`) com concorrência otimista pela versão, relógio só do
servidor, minério e cristais como recursos internos não transferíveis e não convertíveis em
Faíscas. Faíscas só saem pelos **marcos de profundidade**, pagos pelo orçamento oficial de emissão.

## Endpoints (sessão obrigatória)

- `GET /experiencias/mina`: cria o estado na primeira leitura (versão 1) e devolve a prévia do tick
  sem gravar. Resposta: `game`, `version`, `servidorEm`, `ultimaSincronizacao`, `minerio`,
  `minerioPorHora`, `cristais`, `profundidade`, `profundidadeMax` (50), `poderPorClique`,
  `bonusPercentual`, `producaoLimitadaOffline`, `chefeHp`, `chefeMaxHp`, `melhorias[]` (`id`,
  `nivel`, `nivelMax`, `proximoCusto`, `usaCristais`, `desbloqueada`, `requisitoProfundidade`,
  `producaoPorHora`), `reliquias[]` e `marcos[]` (`id`, `profundidade`, `recompensaMf`,
  `alcancado`, `resgatado`).
- `POST /experiencias/mina/minerar` `{ expectedVersion, cliques }` (cliques 1..25): soma
  `cliques × poderPorClique` de minério.
- `POST /experiencias/mina/melhorar` `{ expectedVersion, melhoriaId }`: compra o próximo nível de
  `picareta`, `aprendiz`, `duende` ou `forja` (ver catálogo).
- `POST /experiencias/mina/escavar` `{ expectedVersion }`: paga o custo da próxima profundidade e
  avança; quando a próxima profundidade é múltipla de 5 (5, 10, …, 50), ela para numa
  **rocha-chefe** com `chefeHp = 25 × profundidade` sem avançar até ser quebrada.
- `POST /experiencias/mina/golpear` `{ expectedVersion, cliques }` (1..25): causa
  `cliques × poderPorClique` na rocha-chefe ativa; ao zerar, avança para a profundidade do chefe e
  concede cristais (`1 + profundidade/10`) e a relíquia daquele andar (`reliquia_<profundidade>`).
- `POST /experiencias/mina/resgatar` `{ expectedVersion, marcoId }`: resgata um marco de
  profundidade já alcançado, pagando Faíscas via `ExperienciaEmissionService` (ref idempotente
  `marco:<id>`); devolve `{ amountMf, alreadyGranted, mina }`. Retry devolve
  `alreadyGranted: true` sem nova cobrança nem mudança de versão.

## Catálogo e fórmulas

- **Picareta** (nível 1..20, custo em minério `round(15 × 1,55^(nível−1))`): +1 de poder base por
  nível; `poderPorClique = max(1, floor(nível × percentual / 100))`.
- **Aprendiz** (0..25, custo `round(30 × 1,55^nível)`): +180 minério/h por nível.
- **Duende** (0..15, exige profundidade ≥ 5, custo `round(300 × 1,65^nível)`): +720 minério/h por
  nível.
- **Forja** (0..10, custo `nível + 1` cristais): +25% de bônus por nível.
- **Relíquias:** uma a cada chefe vencido (`profundidade / 5`, até 10), +5% cada.
- `percentual = 100 + 25 × forja + 5 × relíquias`; `minerioPorHora = floor((180×aprendiz +
  720×duende) × percentual / 100)`.
- **Profundidade:** custo em minério `round(20 × 1,32^(profundidade−1))`; máximo 50.
  `chefeHp` máximo 1250 no andar 50.
- **Tick offline:** acumula desde `lastTickAt` com resto inteiro em ms e **teto de 8 h** por
  sincronização (`producaoLimitadaOffline`), sem andar para trás; ações materializam o tick.
- **Marcos:** `profundidade_5` (2 faíscas), `profundidade_10` (3 faíscas) e `profundidade_20`
  (5 faíscas), uma vez por conta; o resgate respeita o orçamento oficial (10 faíscas/dia e 40/semana
  por jogador; 2.000/dia globais por jogo). Estouro → `429 EXPERIENCIA_ORCAMENTO_ESGOTADO` sem
  gravar estado nem creditar.
- **Erros:** `400 MINA_REQUISICAO_INVALIDA`, `MINA_CLIQUES_INVALIDOS`,
  `MINA_MELHORIA_DESCONHECIDA`, `MINA_MINERIO_INSUFICIENTE`, `MINA_CRISTAIS_INSUFICIENTES`,
  `MINA_MARCO_DESCONHECIDO`; `409 EXPERIENCIA_ESTADO_CONFLITO`, `MINA_MELHORIA_MAXIMA`,
  `MINA_MELHORIA_BLOQUEADA`, `MINA_CHEFE_ATIVO`, `MINA_SEM_CHEFE`, `MINA_PROFUNDIDADE_MAXIMA`,
  `MINA_MARCO_NAO_ALCANCADO`; `401` sem sessão.

## Testes

`MinaIdleTests` (5 testes de integração com relógio mutável e H2/Flyway): estado inicial e
primeiros cliques/melhorias; teto offline de 8 h sobre a produção do aprendiz; escavação até o
chefe do andar 5, golpes, relíquia, cristais, forja e bloqueio do duende; marcos pagando Faíscas
pelo ledger oficial com retry idempotente e orçamento apertado (429 sem perder o marco); validação
de requisições/401 e concorrência otimista cobrando uma única vez.

# Crônicas de Énóis (R10 — backend)

Jogo persistente nº 18 (RPG de aventura com combate por turnos resolvido no servidor). Estado em
`experiencia_persistent_states` (game `cronicas`) com concorrência otimista pela versão. Ouro,
itens, materiais e equipamentos são recursos **internos do jogo**, não transferíveis e não
convertíveis em Faíscas. Faíscas só saem pelas **conquistas de chefe** (2+2+2+3 = 9 faíscas, uma
vez por conta) e pela **caçada diária** (1 faísca/dia), sempre pelo orçamento oficial de emissão:
teto de 10 faíscas/dia por jogador, então o total máximo diário é exatamente o teto.

## Endpoints (sessão obrigatória)

- `GET /experiencias/cronicas`: cria o documento na primeira leitura (versão 1, ainda sem classe) e
  devolve a view. Campos: `game`, `version`, `servidorEm`, `classe` (`guerreiro`/`arcanista`/
  `ladino` ou `null`), `iniciado`, `nivel` (1..20), `nivelMax` (20), `xp`, `xpProximo`,
  `pontosAtributo`, `atributos { forca, agilidade, intelecto, vitalidade }`, `hp/hpMax`, `mp/mpMax`,
  `ataque`, `defesa`, `criticoPercent`, `esquivaPercent`, `ouro`, `equipamento { arma, armadura,
  acessorio }`, `inventario[{ id, qtd }]`, `habilidades[{ id, custoMp }]`, `zonas[{ id,
  desbloqueada, chefeDerrotado, requisitoChefeId, chefeId }]`, `expedicao` (ou `null`),
  `veneno { turnos, dano }` (ou `null`), `missoes[{ id, tipo, progresso, alvo, concluida,
  resgatada, recompensaOuro, recompensaItemId, recompensaItemQtd }]`, `conquistas[{ id,
  recompensaMf, alcancada, resgatada }]`, `receitas[{ id, itemId, ouro, materiais[{ id, qtd }],
  disponivel }]`, `loja[{ id, precoOuro }]`, `diaria { dia, abates, alvo, concluida, resgatada,
  recompensaMf }` e `log[]` (eventos estruturados das ações; vazio no GET).
- `POST /experiencias/cronicas/iniciar` `{ expectedVersion, classe }`: escolha única de classe;
  define atributos-base, HP/MP cheios, 15 de ouro, `arma_graveto` equipada e 2 `pocao_pequena`.
- `POST /experiencias/cronicas/atributo` `{ expectedVersion, atributo }`: gasta 1 ponto de
  atributo ganho ao subir de nível (`409 CRONICAS_SEM_PONTO_ATRIBUTO` se não houver).
- `POST /experiencias/cronicas/expedicao/iniciar` `{ expectedVersion, zona, apostaOuro?,
  confirmarRisco? }`: abre uma expedição na zona desbloqueada com 4 passos (3 monstros sorteados
  + chefe). `apostaOuro` é opcional, entre 10 e 100, exige `confirmarRisco: true` e é descontada
  do ouro interno no início; vencer o chefe paga 2× a aposta, derrota ou fuga perdem a aposta.
  Nunca envolve Faíscas; bloqueada em zona trancada (`409 CRONICAS_ZONA_BLOQUEADA`).
- `POST /experiencias/cronicas/acao` `{ expectedVersion, acao, itemId? }`: resolve um turno
  completo no servidor. Ações: `atacar`, `habilidade` (custa mana da classe), `defender` (reduz o
  próximo dano inimigo em 60% e recupera +2 de mana), `item` (consumível do inventário) e `fugir`
  (só fora de chefe; encerra a expedição). A resposta traz o novo estado e o `log` do turno.
- `POST /experiencias/cronicas/descansar` `{ expectedVersion }`: restaura HP/MP cheios fora de
  expedição (bloqueado durante expedição).
- `POST /experiencias/cronicas/equipar` `{ expectedVersion, itemId }` e
  `POST /experiencias/cronicas/desequipar` `{ expectedVersion, slot }`: troca equipamento fora de
  expedição; o item substituído volta ao inventário.
- `POST /experiencias/cronicas/loja/comprar` `{ expectedVersion, itemId }`: compra item vendido na
  loja com o ouro interno.
- `POST /experiencias/cronicas/forjar` `{ expectedVersion, receitaId }`: consome materiais + ouro
  e cria o item da receita (conta para a missão de artesão).
- `POST /experiencias/cronicas/missao/resgatar` `{ expectedVersion, missaoId }`: paga a recompensa
  (ouro e item) de missão concluída; devolve `{ alreadyGranted, ouroGanho, itemId, itemQtd,
  cronicas }` e é idempotente no retry.
- `POST /experiencias/cronicas/conquista/resgatar` `{ expectedVersion, conquistaId }`: paga
  Faíscas pelo orçamento oficial (ref `conquista:<id>`); devolve `{ amountMf, alreadyGranted,
  cronicas }`; `429 EXPERIENCIA_ORCAMENTO_ESGOTADO` não marca a conquista.
- `POST /experiencias/cronicas/diaria/resgatar` `{ expectedVersion }`: paga 1 faísca quando a
  caçada do dia (3 criaturas abatidas) foi cumprida (ref `diaria:<AAAA-MM-DD>` no fuso de São
  Paulo); retry idempotente; vira o dia zera abates e resgate.

## Catálogo e regras

- **Classes:** `guerreiro` (força 6, agilidade 3, intelecto 2, vitalidade 6; `golpe_firme`, 3 MP,
  dano físico ×1,8); `arcanista` (2/3/7/4; `faisca_arcana`, 4 MP, `round((intelecto×2 + nível) ×
  1,3)` ignorando defesa e esquiva, sem crítico); `ladino` (3/7/3/4; `punhal_sombrio`, 3 MP,
  `round(ataque×1,3) + agilidade` ignorando metade da defesa).
- **Derivados:** `ataque = 2 + forca + nivel + bônus de equipamento`; `defesa = vitalidade/2 +
  bônus`; `hpMax = 18 + vitalidade×3 + nivel×2 + bônus`; `mpMax = 4 + intelecto×2 + nivel +
  bônus`; `critico% = min(45, 5 + agilidade×2 + bônus)` (dano ×1,5); `esquiva% = min(30,
  agilidade + bônus)`. XP para o próximo nível `40 + (nível−1)×35`; subir de nível concede +1 ponto
  de atributo e restaura HP/MP; nível máximo 20.
- **Combate por turnos:** o jogador age, depois o inimigo (se vivo) e o veneno (3 de dano por 2
  turnos) causa dano no fim do turno. Dano básico `max(1, ataque − defesa inimiga)`; dano inimigo
  `max(1, round(ataque × mult) − defesa)` e, se o jogador defendeu, `max(1, round(dano × 0,4))`.
  Cada inimigo publica `intencao` para o próximo turno:
  - `basico`: ataca sempre;
  - `investida`: turno 2 `carregando` (sem dano), turno 3 `golpe_pesado` (×1,8), repetindo;
  - `regenerador`: a cada 3º turno cura 10% do HP máximo em vez de atacar (`curando`);
  - `furia`: abaixo de 50% de HP ataca com ×1,5 (`enfurecido: true`);
  - `venenoso`: a cada 2º turno ataca e aplica veneno (`veneno`);
  - `esquivo`: 25% de chance de esquivar ataques do jogador (`esquivo: true`, exceto
    `faisca_arcana`).
- **Zonas e progressão:** `clareira` (livre; `slime_verde`, `javali_bravo`; chefe
  `guardiao_clareira` 60 HP, regenerador) → `bosque` (libera após o 1º chefe; `lobo_cinzento`,
  `aranha_teia`; `loba_alfa` 130 HP, fúria) → `ruinas` (libera após a loba; `esqueleto_guardiao`,
  `espectro_faminto`; `golem_escoria` 200 HP, investida) → `forja` (libera após o golem;
  `constructo_falho`, `demonio_brasa`; `senhor_forja` 300 HP, venenoso). Cada passo normal sorteia
  um monstro da zona (RNG xorshift64 persistido no estado) e o 4º passo é o chefe; vitória em
  passo normal avança para o próximo encontro, vitória no chefe encerra a expedição. Derrota
  encerra a expedição, perde a aposta e devolve o jogador com metade do HP máximo.
- **Itens:** 4 armas, 4 armaduras, 3 acessórios, 4 consumíveis (poção pequena 15 HP, média 35 HP,
  grande 70 HP, tônico de mana 8 MP) e 11 materiais; 13 itens na loja (ouro interno). Equipamento
  soma ataque/defesa/HP/MP/crítico/esquiva. Pilha máxima 99, até 60 tipos no inventário.
- **Receitas:** `receita_cota_malha` (2 pele_curtida + 1 teia_seda + 25 ouro), `receita_adagas_
  sombrias` (osso_antigo + teia_seda + 30), `receita_cajado_arcano` (essencia_arcana + osso_antigo
  + 30), `receita_amuleto_faisca` (essencia_arcana + broto_radiante + 20), `receita_pocao_grande`
  (nucleo_brasa + essencia_arcana + 15), `receita_armadura_forjada` (2 lingote_escoria +
  nucleo_golem + 40) e `receita_lamina_forjada` (2 lingote_escoria + nucleo_brasa + 40).
- **Missões:** principais por chefe (`principal_guardiao` 30 ouro + poção pequena,
  `principal_loba` 60 + poção média, `principal_golem` 100 + tônico de mana, `principal_senhor` 180
  + poção média) e secundárias (`secundaria_cacada` 5 abates → 25 ouro, `secundaria_artesao` 1
  item forjado → 20 ouro, `secundaria_veterano` nível 5 → 40 ouro).
- **Conquistas (Faíscas):** `conquista_guardiao` (2 faíscas), `conquista_loba` (2),
  `conquista_golem` (2), `conquista_senhor` (3) — uma vez por conta, ref `conquista:<id>`.
- **Diária (Faíscas):** 3 abates no dia → 1 faísca, ref `diaria:<dia>`.
- **Eventos do `log`:** `inicio`, `expedicao`, `encontro`, `dano` (`atacar`/`habilidade`/`inimigo`/
  `golpe_pesado`/`furia`, com `critico`/`esquiva`), `habilidade`, `defesa`, `item`, `cura`, `mana`,
  `veneno` (`aplicado`/`dano`), `carregando`, `vitoria`, `nivel`, `atributo`, `equipar`,
  `desequipar`, `compra`, `forja`, `missao`, `conquista`, `diaria`, `fuga`, `derrota`,
  `aposta_ganha`, `aposta_perdida` e `descanso`. Todo evento é `{ tipo, alvo, valor,
  valorSecundario, critico, esquiva, ref }`.
- **Erros:** `400 CRONICAS_REQUISICAO_INVALIDA`, `CRONICAS_CLASSE_DESCONHECIDA`,
  `CRONICAS_ATRIBUTO_DESCONHECIDO`, `CRONICAS_ZONA_DESCONHECIDA`, `CRONICAS_APOSTA_INVALIDA`,
  `CRONICAS_RISCO_NAO_CONFIRMADO`, `CRONICAS_OURO_INSUFICIENTE`, `CRONICAS_ACAO_INVALIDA`,
  `CRONICAS_MP_INSUFICIENTE`, `CRONICAS_ITEM_DESCONHECIDO`, `CRONICAS_ITEM_NAO_USAVEL`,
  `CRONICAS_ITEM_NAO_EQUIPAVEL`, `CRONICAS_ITEM_NAO_VENDIDO`, `CRONICAS_SLOT_DESCONHECIDO`,
  `CRONICAS_RECEITA_DESCONHECIDA`, `CRONICAS_MATERIAIS_INSUFICIENTES`,
  `CRONICAS_MISSAO_DESCONHECIDA`, `CRONICAS_CONQUISTA_DESCONHECIDA`; `409
  EXPERIENCIA_ESTADO_CONFLITO`, `CRONICAS_JA_INICIADO`, `CRONICAS_NAO_INICIADO`,
  `CRONICAS_EM_EXPEDICAO`, `CRONICAS_SEM_EXPEDICAO`, `CRONICAS_ZONA_BLOQUEADA`,
  `CRONICAS_SEM_PONTO_ATRIBUTO`, `CRONICAS_ATRIBUTO_MAXIMO`, `CRONICAS_ITEM_AUSENTE`,
  `CRONICAS_INVENTARIO_CHEIO`, `CRONICAS_SLOT_VAZIO`,
  `CRONICAS_FUGA_BLOQUEADA`, `CRONICAS_MISSAO_NAO_CONCLUIDA`,
  `CRONICAS_CONQUISTA_NAO_ALCANCADA`, `CRONICAS_DIARIA_INCOMPLETA`; `429
  EXPERIENCIA_ORCAMENTO_ESGOTADO`; `401` sem sessão.
- Sem migração nova: reusa `V433` (`experiencia_persistent_states`) e `V434`
  (`experiencia_emissions`).

## Testes

`CronicasRpgTests` (5 testes de integração com relógio mutável e H2/Flyway): estado inicial,
escolha de classe, expedição e ação por HTTP (401 em todos os endpoints, 400/409, habilidade
arcana); combate por turnos contra o chefe regenerador com níveis/XP/loot/conquista e atributos,
além dos padrões investida, fúria, veneno e esquivo; inventário/equipamento/loja/forja/descanso e
missões idempotentes; risco opcional em ouro (confirmação obrigatória, fuga, aposta ganha 2×,
derrota com perda da aposta e meia vida, bloqueios); orçamento de emissão apertado com retry
idempotente e 429 sem marcar conquista, diária com reset de dia e concorrência otimista em ação
de combate.

# Última Fortaleza (R13 — backend)

Jogo persistente nº 19 (tower defense estratégico por ondas, com simulação autoritativa no
servidor). Estado em `experiencia_persistent_states` (game `fortaleza`), concorrência otimista pela
versão. Ouro de partida, torres e pontuação são internos do jogo e não convertíveis em Faíscas.
Faíscas só saem pelo **orçamento oficial de emissão**: conquistas de campanha (7 faíscas no
total, uma vez por conta) e prêmio do desafio diário (2 faíscas; entrada opcional de 1 faísca
confirmada antes, perdida em derrota/abandono). Migração aditiva `V435__fortaleza_scores.sql`
(tabela `experiencia_fortaleza_scores` para o ranking por mapa/dificuldade).

## Endpoints (sessão obrigatória, exceto o ranking)

- `GET /experiencias/fortaleza`: cria o estado na primeira leitura (v1) e devolve a view:
  `game`, `version`, `servidorEm`, `situacao` (`ocioso`/`ativa`/`vitoria`/`derrota`), `partida`
  (`mapa`, `dificuldade`, `modo` `campanha`/`desafio`, `vida`, `vidaMax`, `ouro`, `onda`
  concluídas, `ondasTotais`, `proximaOnda`, `pontuacao`, `entradaPaga`, `torres[]` com `id`,
  `tipo`, `x`, `y`, `nivel`, `nivelMax`, `especializacao`, `custoMelhoria`,
  `custoEspecializacao`, `especializacoesDisponiveis[]`, `dano`, `tipoDano`, `cadenciaTicks`,
  `alcance`, `areaRaio`, `slowPercent`, `bonusDanoPercent`, `bonusCadenciaPercent`, `vendaValor`),
  `ultimoResultado` (`mapa`, `dificuldade`, `modo`, `pontuacao`, `ondas`, `ondasTotais`, `vida`,
  `vitoria`, `recorde`), `mapas[]` (`id`, `ondas`, `vidaBase`, `ouroBase`, `colunas` 9, `linhas` 9,
  `caminho[{x,y}]`), `desafio` (`dia`, `mapa`, `dificuldade`, `ondas` 8, `entradaMf` 1000,
  `premioMf` 2000, `entradaPaga`, `venceu`, `resgatado`), `conquistas[]` (`id`, `recompensaMf`,
  `alcancada`, `resgatada`) e `melhorOnda`.
- `POST /experiencias/fortaleza/partida` `{ expectedVersion, mapa, dificuldade }`: inicia partida
  de campanha (exige nenhuma partida ativa → 409 `FORTALEZA_PARTIDA_ATIVA`). Sorteia a seed da
  onda com o RNG persistido do estado; vida e ouro iniciais vêm do mapa × dificuldade.
- `POST /experiencias/fortaleza/desafio/iniciar` `{ expectedVersion, entradaFaiscas?,
  confirmarEntrada? }`: inicia o desafio diário (mapa `serpentina`, dificuldade `normal`, seed
  fixa do dia em São Paulo, 8 ondas, 20 de vida, 180 de ouro). `entradaFaiscas` aceita 0 (treino
  grátis, sem prêmio) ou 1 (paga 1 faísca via `CoinService.loseToTreasury`, ref
  `experiencias:fortaleza:desafio:<dia>:entrada:<userId>`, exige `confirmarEntrada: true`; saldo
  insuficiente → 400 `FORTALEZA_FAISCAS_INSUFICIENTES`). A entrada é cobrada uma vez por dia;
  repetir no mesmo dia não cobra de novo. Derrota ou abandono não devolvem a entrada.
- `POST /experiencias/fortaleza/onda/iniciar` `{ expectedVersion }`: simula a próxima onda no
  servidor e devolve `{ relatorio, fortaleza }`. `relatorio`: `onda`, `abates`, `vazamentos`,
  `ouroGanho`, `pontuacaoGanha`, `danoTotal`, `curas`, `invocacoes`, `vidaRestante`,
  `ondaConcluida`, `vitoria`, `derrota`, `eventos[]` (`tick`, `tipo`, `ref`, `valor`; tipos
  `abate`, `vazamento`, `cura`, `invocacao`, limitado a 300). Onda limpa não final avança `onda`
  e mantém a partida ativa; a última onda vira `vitoria` (bônus de pontuação `vida × 30`);
  vazamentos até zerar a vida viram `derrota`. Ambos registram o resultado no ranking e limpam
  `partida`.
- `POST /experiencias/fortaleza/torre` `{ expectedVersion, tipo, x, y }`: constrói torre no
  tabuleiro 9×9 (célula fora do caminho, livre e dentro do grid; máximo 40 torres).
- `POST /experiencias/fortaleza/torre/melhorar` `{ expectedVersion, torreId }`: sobe o nível
  (1→2→3) pagando o custo do nível atual.
- `POST /experiencias/fortaleza/torre/especializar` `{ expectedVersion, torreId, especializacao }`:
  no nível 3 e sem especialização, escolhe uma das duas especializações da torre.
- `POST /experiencias/fortaleza/torre/vender` `{ expectedVersion, torreId }`: remove a torre e
  devolve 60% do total investido (base + melhorias + especialização).
- `POST /experiencias/fortaleza/abandonar` `{ expectedVersion }`: encerra a partida ativa sem
  registrar resultado (entrada do desafio, se paga, é perdida).
- `POST /experiencias/fortaleza/conquista/resgatar` `{ expectedVersion, conquistaId }`: paga a
  conquista alcançada pelo `ExperienciaEmissionService` (ref `conquista:<id>`); devolve
  `{ amountMf, alreadyGranted, fortaleza }`. Retry é idempotente; 429 não marca nem grava.
- `POST /experiencias/fortaleza/desafio/resgatar` `{ expectedVersion }`: paga 2 faíscas se o
  desafio do dia foi vencido com entrada paga (ref `desafio:<dia>`); devolve o mesmo formato.
  Sem entrada paga → 409 `FORTALEZA_DESAFIO_SEM_ENTRADA`; sem vitória → 409
  `FORTALEZA_DESAFIO_NAO_VENCIDO`. O dia vira no fuso de São Paulo e zera entrada/vitória/resgate.
- `GET /experiencias/fortaleza/ranking?mapa=&dificuldade=` (público): top 20 por
  `pontuacao desc, achieved_at asc, user_id asc` com `rank`, `username`, `name`, `pontuacao`,
  `ondas`, `vitoria`; mapa/dificuldade inválidos → 400.

## Catálogo e regras

- **Mapas (9×9):** `vau_do_rio` (12 ondas, 20 de vida, 120 de ouro, chefe `chefe_capitao`),
  `serpentina` (14 ondas, 18 de vida, 130 de ouro, chefe `chefe_colosso`) e `ultima_muralha`
  (15 ondas, 16 de vida, 140 de ouro, chefe `chefe_arquimago`), cada um com um caminho próprio de
  células adjacentes.
- **Dificuldades:** `facil` (+5 vida, 120% ouro, 80% vida inimiga, 90% velocidade, 110%
  recompensa), `normal` (100%) e `dificil` (−4 vida, 90% ouro, 135% vida inimiga, 110%
  velocidade, 90% recompensa).
- **Torres (nível 1→2→3, especialização no nível 3):**
  - `arqueira` (custo 50, melhorias 45/70, especialização 85, dano físico único; dano 14/19/25,
    cadência 8/8/7 ticks de 100 ms, alcance 26/27/28): `arqueira_precisa` (dano ×1,6, alcance +4)
    ou `arqueira_rajada` (dano ×0,8, cadência ×0,57).
  - `morteiro` (custo 80, melhorias 65/95, especialização 110, dano físico em área; dano
    26/34/44, cadência 20/20/19, alcance 34/35/36, área 12/12/13): `morteiro_metralha` (dano
    ×1,15, cadência ×0,95, área +4) ou `morteiro_pesado` (dano ×1,7, cadência ×1,37, alcance +1,
    área +1).
  - `gelo` (custo 60, melhorias 50/75, especialização 95, dano mágico em área com lentidão;
    dano 6/9/12, cadência 14/13/12, alcance 28/29/30, área 14/15/16, lentidão 35%/40%/45% por 20
    ticks): `gelo_permafrost` (lentidão 60% por 26 ticks, área +1) ou `gelo_fragmentos` (dano
    ×2,3, cadência ×0,9, área −1).
  - `estandarte` (custo 70, melhorias 55/80, especialização 100, suporte sem ataque; alcance
    25/27/30, bônus de dano +20%/28%/36% para torres de ataque no alcance): `estandarte_guerra`
    (+55% dano) ou `estandarte_tambor` (+25% dano e −25% cadência). Bônus acumulam entre
    estandartes com teto de +100% dano e −60% cadência.
- **Inimigos comuns:** `batedor` (45 vida, velocidade 30, 5 ouro, 10 pts), `soldado` (90, 20,
  resistência física 15% e mágica 10%, 8 ouro, 15 pts), `espectral` (110, 24, 70% físico, imune a
  lentidão, 13 ouro, 22 pts), `blindado` (160, 13, 60% físico, 14 ouro, 25 pts), `curandeiro`
  (120, 16, 20%/20%, cura 10 de vida a cada 12 ticks em aliados num raio de 1,8 célula, 15 ouro,
  25 pts) e `brutamontes` (260, 12, 30%/30%, 22 ouro, 40 pts). Desbloqueio por onda: batedor 1,
  soldado 2, espectral 3, blindado 4, curandeiro 5, brutamontes 7.
- **Chefes (onda final):** `chefe_capitao` (900 vida, 14 vel., 25%/15%, invoca 2 batedores ao
  chegar a 50% da vida, 60 ouro, 150 pts), `chefe_colosso` (1600, 10, 60%/10%, imune a lentidão,
  80 ouro, 200 pts) e `chefe_arquimago` (1300, 13, 15%/55%, cura 14 a cada 10 ticks num raio de
  2 células, 75 ouro, 180 pts).
- **Ondas:** composição determinística por mapa/dificuldade/onda/seed; orçamento de peso cresce
  `3 + 2×onda + onda/3` (chefe à parte, com adds `6 + onda`), intervalo de spawn
  `max(6, 18 − onda)` ticks (+ jitter 0..3), vida dos inimigos `100% + 5%×(onda−1)` (até +80%)
  vezes o percentual da dificuldade, velocidade e recompensa conforme a dificuldade.
- **Combate simulado:** ticks de 100 ms; torre ataca o inimigo mais avançado no alcance; área
  atinge todos num raio ao redor do alvo; dano `danoEfetivo × (100 − resistência)/100` mínimo 1;
  lentidão aplicada por dano mágico em quem não é imune; suporte amplia dano/cadência das torres
  de ataque no seu alcance; `curandeiro`/`arquimago` curam aliados periodicamente; `capitao`
  invoca batedores ao cruzar 50%; vazamentos tiram 1 de vida; fim de onda quando todos os spawns
  saíram e não restam inimigos vivos.
- **Conquistas (Faíscas):** `conquista_onda_10` (concluir 10 ondas em qualquer partida de
  campanha, 1 faísca), `conquista_vitoria_vau` (2), `conquista_vitoria_serpentina` (2),
  `conquista_vitoria_muralha` (2) e `conquista_lenda` (vencer no `dificil`, 1) — total 7 faíscas
  uma vez por conta. O desafio diário paga 2 faíscas (entrada de 1), então o máximo diário é 10
  faíscas (teto do orçamento oficial).
- **Erros:** `400 FORTALEZA_REQUISICAO_INVALIDA`, `FORTALEZA_MAPA_DESCONHECIDO`,
  `FORTALEZA_DIFICULDADE_DESCONHECIDA`, `FORTALEZA_TORRE_DESCONHECIDA`,
  `FORTALEZA_ESPECIALIZACAO_DESCONHECIDA`, `FORTALEZA_POSICAO_INVALIDA`,
  `FORTALEZA_OURO_INSUFICIENTE`, `FORTALEZA_LIMITE_TORRES`, `FORTALEZA_ENTRADA_INVALIDA`,
  `FORTALEZA_ENTRADA_NAO_CONFIRMADA`, `FORTALEZA_FAISCAS_INSUFICIENTES`,
  `FORTALEZA_CONQUISTA_DESCONHECIDA`; `409 EXPERIENCIA_ESTADO_CONFLITO`,
  `FORTALEZA_PARTIDA_ATIVA`, `FORTALEZA_SEM_PARTIDA`, `FORTALEZA_TORRE_NAO_ENCONTRADA`,
  `FORTALEZA_TORRE_NIVEL_MAXIMO`, `FORTALEZA_TORRE_SEM_NIVEL`,
  `FORTALEZA_TORRE_JA_ESPECIALIZADA`, `FORTALEZA_CONQUISTA_NAO_ALCANCADA`,
  `FORTALEZA_DESAFIO_SEM_ENTRADA`, `FORTALEZA_DESAFIO_NAO_VENCIDO`; `429
  EXPERIENCIA_ORCAMENTO_ESGOTADO`; `401` sem sessão.

## Testes

`FortalezaTests` (5 testes de integração com relógio mutável, H2/Flyway e `TestAuthHelper`):
estado inicial/HTTP/validação de caminhos, partida, construção, melhorias, especialização e venda
com reembolso, abandono; ondas simuladas com vitória contra o chefe invocador (eventos, bônus,
conquistas, ranking público), derrota com abates e registro sem vitória e onda intermediária
limpa; conquistas com emissão idempotente e orçamento apertado (429 sem marcar); desafio diário
com treino grátis, entrada confirmada de 1 faísca debitada no ledger, retry sem cobrança, prêmio
de 2 faíscas idempotente, exclusão das conquistas de campanha e virada de dia no fuso de São
Paulo; validações 401/400, fluxo HTTP completo e concorrência otimista em construção simultânea.
