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
