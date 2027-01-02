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
