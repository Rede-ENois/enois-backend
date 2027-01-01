# Economia da faísca — cotação por uso e emissão escalada

A faísca é um **token de utilidade** com supply fixo de 2.000.000 (gênese). Nada é emitido além
disso: os ganhos saem da tesouraria e as transferências apenas movem saldo entre contas. Este
documento descreve o cálculo automático da **cotação de referência** (BRL) e a conversão da
**emissão automática** por essa cotação.

> A cotação é uma referência interna para remunerar criadores, exibir a mini bolsa e precificar a
> **compra de faíscas com Pix**. **Não é câmbio**: a plataforma não recompra faíscas nem mantém
> mercado secundário, e não há promessa de valor (Termos, item 13).

## Compra de faíscas com Pix

A única porta de entrada de dinheiro real na economia: a pessoa escolhe um valor fixo
(R$ 5, R$ 10, R$ 25, R$ 50 ou R$ 100), paga um BR Code próprio e recebe faíscas na carteira. A
compra sai do **cofre** (`GENESIS_TREASURY`), nunca de emissão nova — o supply de 2.000.000
continua fechado.

- **Taxa:** 5% do valor pago (`rede.coin.purchase.fee-bps`, padrão `500`) sai antes da conversão;
  o líquido vira faíscas pela cotação vigente.
- **Impacto por volume:** quanto maior a fatia do cofre comprada, maior o preço efetivo por
  faísca (`impact-full-bps`, padrão `15000` = 15.000 bps no limite de 100% do cofre). Há um teto
  de fatia por compra (`max-share-bps`, padrão `2000` = 20% do cofre) para não esvaziar o cofre
  de uma vez.
- **Preço efetivo:** a compra confirmada publica a cotação de referência quando o preço efetivo
  pago é maior que a vigente; a próxima compra já parte desse patamar.
- **Aprovação:** o Pix pode ser confirmado por webhook HMAC (`/webhooks/coin/purchases/payments`)
  ou por chamado de suporte (categoria `SPARKS`) com **print do comprovante** anexado. Admins e
  moderadores recebem notificação no app que abre o chamado direto no painel para aprovar.
- **Sem venda de volta:** a plataforma não recompra faíscas; o gasto dentro do site (loja,
  marketplace) devolve faíscas ao cofre. Faísca é token de utilidade, não investimento.

## Como o cálculo roda

`CoinEconomyService` executa a cada 6 horas (`rede.coin.economy.cron`, padrão `0 10 */6 * * *`):

1. Mede, na janela (`window-days`, padrão 30 dias), os fluxos do ledger:
   - **Uso em escrow** (`ESCROW_HOLD`): compras no marketplace e contratos de serviço pagos em
     faíscas.
   - **Transferências P2P** (`TRANSFER_IN`): o giro entre pessoas.
   - **Retorno ao cofre** (`PURCHASE` + `FEE_IN`): faíscas que voltam para a tesouraria em compras
     da loja e taxas de marketplace.
   - **Compra de faíscas com Pix** (`SPARK_PURCHASE`): nova procura por utilidade; entra no giro
     com o valor efetivamente comprado do cofre.
   - **Gasto na loja** (`PURCHASE`): utilidade de consumo, somada à compra de faíscas.
   - **Emissão automática** (`REWARD`): presença, sequência, jogos diários, bônus de
     microprojeto e prêmios.
2. Compara o giro com a **meta** (`target-turnover`, padrão 5% do estoque em circulação no
   período) e multiplica pela **escassez** do cofre: quanto menos faíscas restam no cofre em
   relação ao total, mais cada faísca vale. Emissão dilui e empurra para baixo.
3. Aplica um passo **multiplicativo e assimétrico**: sobe até **8%** (`max-up-step`) e cai até
   **5%** (`max-down-step`) por publicação, com `sensitivity` padrão **0,5** sobre o índice. O
   preço nunca cai abaixo do piso: um **piso evolutivo** de 5% do maior preço já atingido
   (`floor-fraction`, nunca abaixo de R$ 0,01) que só sobe; e, quando a faísca encosta em
   **R$ 1,00** (`boost-trigger-micros`), o piso vai para **R$ 0,10** (`boost-floor-micros`) por
   **30 dias** (`boost-days`) — renovando se voltar a R$ 1,00 — para não despencar de uma vez.
   Expirado o prazo, volta a valer o piso evolutivo normal. Teto de R$ 1,00
   (`max-micros`).
4. Se o valor mudou **e o período já fechou**, publica uma nova linha em `coin_rate_history` — a
   mini bolsa mostra o histórico. Sem mudança, nada é gravado. Piso normal, pico e fim do reforço
   ficam na linha única de `coin_economy_state` (V431).

**Cadência: uma publicação por período.** O período é `period-hours` (padrão 6h) contado da
última publicação. O cron de 6h em 6h e o botão `POST /admin/carteira/economia/recalcular` obedecem
à mesma regra: fora do período, nada é publicado e o valor não se move — clicar repetidamente não
equivale a vários períodos de mercado. Diferente de um passo proporcional ao tempo decorrido, a
cotação anda um passo inteiro por período, sempre para cima ou para baixo conforme o movimento
medido; quem decide é a janela, não o relógio do clique.

### A rodada completa mensal (validação de referência)

No **1º dia de cada mês** (`rede.coin.economy.monthly-cron`, padrão `0 40 3 1 * *`) roda o cálculo
COMPLETO: o preço é recalculado **do zero** — âncora (`anchor-micros`, padrão a cotação inicial de
1 centavo) × índice da janela de 30 dias — **sem partir do último valor publicado** e **sem o
limite de passo**. É a validação de referência da cotação: o controle de passo curto de 6 h pode
se acumular fora do rumo, e a rodada mensal corrige o preço inteiro de uma vez (piso e teto
continuam valendo, inclusive o reforçado). Publica mesmo que o período de 6 h não tenha fechado —
a trava do período é do controle suave, não da validação mensal; só não publica se o resultado
for igual ao vigente.

```
cotaçãoCompleta = clamp(âncora × índice, min, max)
```

**Economia parada derruba o preço:** sem uso, sem P2P e sem retorno ao cofre o índice vai a zero e
a cotação cede um passo por execução (até o piso). O cofre precisa continuar recebendo faíscas
para a economia não secar.

### Fórmula

```
giro          = escrow + p2p × p2p-weight + comprasPix + gastoLoja   (p2p-weight padrão 0,5)
giroEfetivo   = min(giro, circulação × max-usage-ratio)
escassez      = 1 + scarcity-weight × (1 − cofre / (cofre + circulação))
razão         = (giroEfetivo / (circulação × target-turnover)) × escassez
diluição      = 1 + emissão / circulação
índice        = razão / diluição
variação      = clamp((índice − 1) × sensitivity, −max-down-step, +max-up-step)
pisoNormal    = max(pisoNormalAnterior, max(min-micros, picoHistórico × floor-fraction))
pisoEfetivo   = max(pisoNormal, boost-floor-micros se o reforço estiver ativo)
novaCotação   = clamp(cotaçãoAtual × (1 + variação), pisoEfetivo, max-micros)
picoHistórico = max(picoHistórico, novaCotação)
reforço       = ativa/renova boost-until = agora + boost-days quando novaCotação ≥ boost-trigger-micros
```

- **Sem circulação**, o preço não é reavaliado.
- **P2P entra com peso menor** porque é circulação, não consumo.
- **Teto de giro por janela** limita ping-pong entre contas (lavagem) a uma volta do estoque.
- **Escassez**: cofre cheio ⇒ fator 1×; cofre vazio ⇒ 1× + `scarcity-weight` (padrão 1,5×).

## Emissão automática: valor fixo em faíscas

A emissão automática (presença, sequência, jogos, ajuda, bônus de microprojeto) tem valor **fixo
em faíscas**. A cotação da faísca **não** entra nessa conta: subir ou cair a cotação não infla nem
encolhe recompensa que a plataforma decide pagar pelo comportamento. Valores vigentes:

| Emissão | Valor |
| --- | --- |
| Presença diária | 3 faíscas |
| Bônus de sequência (dia 7, 14, 21…) | 3 faíscas (somadas à presença) |
| Jogo diário (qualquer posição) | 1 faísca |
| Resposta aceita numa dúvida | 20 faíscas |
| Bônus de microprojeto concluído (até 3/mês) | 200 faíscas |

Recompensas já pagas nunca são recalculadas: mudar um valor vale só para as próximas. A conversão
`CoinService.scaledReward(base)` continua existindo só para preço **definido em reais** (serviço
pago), não para emissão automática.

- Reação recebida não paga mais faísca (#330): pagar por popularidade incentiva caça a curtidas,
  e a Énóis não é um mercado de atenção. O que se recompensa é ajudar. As entradas antigas
  (`reacoes:*`) continuam no ledger como histórico.

### Jogos diários

Cada posição do jogo diário paga **1 faísca**: jogar é diversão, não fonte de renda. Os prêmios só
vão para contas com identidade verificada e fora da janela de conta nova (7 dias) no início do dia
do desafio, o mesmo critério da resposta aceita e do teto de envio. Partidas marcadas como mais
rápidas do que uma pessoa consegue jogar ficam fora do ranking. Detalhes em
[`MODULES.md`](MODULES.md#25-dailygames-jogos-diários).

### Ajuda: resposta aceita numa dúvida

A recompensa vai para quem **ajudou**, não para o que ficou popular. Quando quem perguntou aceita
uma resposta (`POST /api/feed/posts/{postId}/accepted-answer`), quem respondeu recebe
20 faíscas fixas (`QuestionAnswerService.HELP_REWARD`) com ref `resposta:{postId}`:

- **Uma vez por dúvida, para sempre.** Trocar a resposta aceita (ou desfazer e aceitar de novo) não
  paga outra vez, nem para outra pessoa: não há como girar a torneira alternando a escolha.
- **Sem conta nova:** se quem responde ou quem pergunta tem menos de 7 dias de conta
  (`CoinService.NEW_ACCOUNT_WINDOW`, a mesma janela do teto de envio), a resposta é aceita mas não
  paga. Uma conta extra perguntando não vira fonte de faíscas.
- **Não paga a si mesmo:** a própria resposta não pode ser aceita.
- **Efeito colateral:** o pagamento roda depois do commit, numa transação própria; se falhar, a
  resposta continua aceita (fica só o log `answer_reward_failed`).

**Não são escalados:** o airdrop inicial (distribuição do gênese), o comunicado histórico de
desculpas e os prêmios concedidos manualmente pela administração — são valores decididos na hora,
não emissão recorrente.

## Presença diária e sequência

A presença do dia (3 faíscas fixas, separada do RBU) é paga na **primeira ação real do dia**, não só ao abrir a
carteira. Contam: publicar um post (direto, no blog ou agendar), comentar, reagir a post ou
comentário, terminar um jogo diário (vitória, derrota ou fim de partida), enviar mensagem (inclusive
resposta citando outra), reagir a mensagem, entrar numa comunidade ou grupo (inclusive pedir entrada)
e abrir a carteira (`GET /carteira`). A publicação automática de um post agendado **não** conta: não
é a pessoa presente naquele dia. Conteúdo que a moderação automática põe em quarentena **conta**: a
pessoa agiu, e a quarentena é revisão posterior, não punição; quem tem sanção que bloqueia escrita já
é barrado antes da ação e por isso não registra presença.

- **Dia em `America/Sao_Paulo`**, pelo `Clock` injetado. Ref idempotente: `presenca:{conta}:{dia}`.
- **Barato e à prova de falha:** `CoinService.recordPresence(userId)` roda depois do commit da ação,
  em transação própria, e nunca lança (só registra um aviso sem dado pessoal). Se a pessoa já foi
  contada hoje, é uma leitura por chave primária e nada mais.
- **On its own executor:** after the commit the presence is handed to `presenceExecutor` (one
  thread, bounded queue; a full queue drops it with a `presence_record_dropped` warning). Running it
  in the action's `afterCommit` took a second pooled connection while the request still held its own
  (see [`CONCURRENCY.md`](CONCURRENCY.md), rule 7).
- **Movements lock the account row:** each entry reads the balance with `select ... for update`
  (`CoinLedgerRepository#lockAccount`) before checking and writing it. The treasury pays every
  reward, so concurrent rewards used to fail the optimistic version check (`COIN_CONCURRENCY`, or a
  silently lost reward when the caller swallowed it); now they queue on the row.
- **Sequência guardada** em `user_streaks` (V212): `current_days`, `longest_days`, `last_day` (último
  dia coberto, ativo ou congelado) e `last_frozen_day`.
- **Congelamento semanal:** 1 por semana ISO (segunda a domingo), sem acumular. Se faltou
  **exatamente ontem** e a semana desse dia ainda não usou o congelamento, ele é consumido sozinho na
  próxima ação: a sequência continua e o dia congelado não soma. Faltar uma segunda vez na mesma
  semana, ou dois dias seguidos, zera a sequência. Tudo é aplicado de forma preguiçosa, sem job.
- **Bônus de sequência:** a cada 7 dias seguidos (dia 7, 14, 21...) a presença paga também o bônus
  (3 faíscas fixas, dia 7 fecha com 6); nos outros dias, só a presença. O múltiplo de 7 é contado sobre a sequência
  guardada (`current_days`): o dia congelado não soma, então o descanso adia o bônus em um dia e
  nunca o paga duas vezes. Sequência zerada recomeça a contagem.
- **Quem já tinha presença:** sem backfill. Na primeira ação (ou leitura) depois do deploy, a
  sequência é reconstruída a partir das presenças dos últimos 60 dias no ledger.

## Unidade

A cotação é guardada em **micro-reais por faísca** (`brl_micros`; 1 centavo = 10.000 µ) para
permitir passos fracionários. A API expõe:

- `brlMicros` — precisão real (novo);
- `brlCents` — leitura arredondada, mantida para compatibilidade.

## Parâmetros (env)

| Propriedade | Env | Padrão |
|---|---|---|
| `rede.coin.economy.enabled` | `COIN_ECONOMY_ENABLED` | `true` |
| `rede.coin.economy.cron` | `COIN_ECONOMY_CRON` | `0 10 */6 * * *` |
| `rede.coin.economy.zone` | `COIN_ECONOMY_ZONE` | `America/Sao_Paulo` |
| `rede.coin.economy.monthly-cron` | `COIN_ECONOMY_MONTHLY_CRON` | `0 40 3 1 * *` |
| `rede.coin.economy.anchor-micros` | `COIN_ECONOMY_ANCHOR_MICROS` | `10000` (1 centavo) |
| `rede.coin.economy.period-hours` | `COIN_ECONOMY_PERIOD_HOURS` | `6` |
| `rede.coin.economy.window-days` | `COIN_ECONOMY_WINDOW_DAYS` | `30` |
| `rede.coin.economy.target-turnover` | `COIN_ECONOMY_TARGET_TURNOVER` | `0.05` |
| `rede.coin.economy.p2p-weight` | `COIN_ECONOMY_P2P_WEIGHT` | `0.5` |
| `rede.coin.economy.max-usage-ratio` | `COIN_ECONOMY_MAX_USAGE_RATIO` | `1.0` |
| `rede.coin.economy.scarcity-weight` | `COIN_ECONOMY_SCARCITY_WEIGHT` | `0.5` |
| `rede.coin.economy.sensitivity` | `COIN_ECONOMY_SENSITIVITY` | `0.5` |
| `rede.coin.economy.max-up-step` | `COIN_ECONOMY_MAX_UP_STEP` | `0.08` (+8%) |
| `rede.coin.economy.max-down-step` | `COIN_ECONOMY_MAX_DOWN_STEP` | `0.05` (−5%) |
| `rede.coin.economy.floor-fraction` | `COIN_ECONOMY_FLOOR_FRACTION` | `0.05` (5% do pico) |
| `rede.coin.economy.boost-trigger-micros` | `COIN_ECONOMY_BOOST_TRIGGER_MICROS` | `1000000` (R$ 1,00) |
| `rede.coin.economy.boost-floor-micros` | `COIN_ECONOMY_BOOST_FLOOR_MICROS` | `100000` (R$ 0,10) |
| `rede.coin.economy.boost-days` | `COIN_ECONOMY_BOOST_DAYS` | `30` |
| `rede.coin.economy.min-micros` | `COIN_ECONOMY_MIN_MICROS` | `10000` (R$ 0,01) |
| `rede.coin.economy.max-micros` | `COIN_ECONOMY_MAX_MICROS` | `1000000` (R$ 1,00) |
| `rede.coin.purchase.enabled` | `COIN_PURCHASE_ENABLED` | `true` |
| `rede.coin.purchase.fee-bps` | `COIN_PURCHASE_FEE_BPS` | `500` (5%) |
| `rede.coin.purchase.impact-full-bps` | `COIN_PURCHASE_IMPACT_FULL_BPS` | `15000` |
| `rede.coin.purchase.max-share-bps` | `COIN_PURCHASE_MAX_SHARE_BPS` | `2000` (20% do cofre) |
| `rede.coin.purchase.payment-expiry-hours` | `COIN_PURCHASE_PAYMENT_EXPIRY_HOURS` | `24` |
| `rede.coin.purchase.expire-cron` | `COIN_PURCHASE_EXPIRE_CRON` | `0 */15 * * * *` |
| `rede.coin.purchase.webhook-secret` | `COIN_PURCHASE_WEBHOOK_SECRET` | vazio (cai para `EDRAW_WEBHOOK_SECRET`) |

Desligar `enabled` congela a cotação automática (a publicação manual continua funcionando).
Desligar `rede.coin.purchase.enabled` recusa a geração de novas compras Pix; as ordens já criadas
continuam podendo ser aprovadas ou expiram pelo worker.

## Observabilidade

`GET /admin/carteira/economia` (admin) devolve janela, uso de escrow, P2P, retorno ao cofre,
emissão, circulação, saldo do cofre, escassez, índice, a cotação sugerida, o período já decorrido,
a próxima avaliação e `publicavelAgora` — sem publicar nada. `POST /admin/carteira/economia/recalcular`
(admin) roda o cálculo na hora e publica só se o período fechou e o valor mudou. O worker loga
`coin_economy quote_micros=...` quando publica.
---

# A economia de 2026-12: renda básica, taxa de envio e recompensa por contribuição

Esta iteração separou três coisas que antes ficavam misturadas: **renda** (RBU), **circulação**
(taxa de envio) e **recompensa por contribuição** (RPA). Os três usam o MESMO ledger
(`coin_entries`); não existe segundo ledger, saldo paralelo nem conta escondida.

## Princípios (valem para todo o módulo)

- **1 faísca = 1.000 fagulhas.** Todo valor financeiro é inteiro em milésimos (mf). Nada de float.
- **O ledger é a fonte da verdade.** Saldo de conta é um snapshot reconciliável
  (`CoinService.reconcile()` / `supply().coerente()`); testes conferem em todos os fluxos.
- **Toda operação financeira é atômica, idempotente e auditável.** A chave de idempotência é
  `kind:ref` no ledger; pagamentos repetidos não existem, nem em retentativa nem em concorrência.
- **Emissão automática é FIXA em faíscas.** A cotação NÃO multiplica recompensa; ela só define
  quanto vale a faísca na tela. O que já foi pago nunca é recalculado.
- **Rede social gratuita.** Nenhum recurso social (ver, postar, conversar, comunidade) depende de
  saldo ou de ter recebido RBU.
- **Sem dependência de dinheiro real.** Nada aqui compra ou vende faísca.
- **Saldo nunca é comprometido:** uma operação que falha não deixa crédito nem débito parcial.

## Rendimento básico universal (RBU)

| Item | Valor |
|---|---|
| Valor diário | **calculado** do cofre e da cotação a cada dia pago (piso 1, teto 100.000 faíscas, variação ±50% por dia); a revisão inicial de 3 faíscas (`RbuPolicy.DEFAULT_DAILY_MF = 3_000` mf) é só o ponto de partida |
| Direito | toda conta verificada, **todo dia**, use ou não a plataforma |
| Elegibilidade | conta verificada e com pelo menos 2 dias (`rede.coin.rbu.min-account-age-days`); sem sanção ativa; não excluída. Suspensão pausa o crédito e não confisco saldo; reativada, volta a receber do dia seguinte |
| Fuso | `America/Sao_Paulo` (o dia vira às 00:00 de São Paulo) |
| Orçamento | 10.000.000 faíscas/mês (`RbuPolicy.DEFAULT_MONTHLY_BUDGET_MF`), ajustável pelo admin |
| Reserva | `coin_rbu_reserva` (o valor sai do cofre para a reserva e é pago de lá) |

- **Um pagamento por (usuário, dia)** — garantido por chave única em `coin_rbu_credits`
  `(user_id, rbu_day)` e pelo ref `rbu:<usuário>:<dia>` no ledger. Rodar o fechamento de novo não
  paga de novo.
- **Independência de login e atividade:** o fechamento do dia paga todos os elegíveis, não só quem
  apareceu. Dias pendentes (queda, orçamento insuficiente) são recuperados nos 90 dias seguintes
  assim que houver orçamento.
- **Orçamento insuficiente não paga pela metade:** o dia inteiro é recusado, a falta fica registrada
  em `coin_rbu_cycles.missing_mf` e o ciclo fica pendente; o admin vê no painel
  (`GET /admin/carteira/rbu`).
- **API da pessoa:** `GET /carteira/rbu` (valor do dia, direito, próximo pagamento, recibos dos
  últimos 90 dias, lastro e como o valor é chamado). **Admin:** `GET /admin/carteira/rbu`,
  `GET /admin/carteira/rbu/preview`, `POST /admin/carteira/rbu/fechar?dia=`,
  `POST /admin/carteira/rbu/executar` (recuperação), `POST /admin/carteira/rbu/recalcular`
  (recalcula o valor vigente agora), `POST /admin/carteira/rbu/conferir` (confere o mês com o
  ledger) e `POST /admin/carteira/rbu/politica` (nova revisão do valor/orçamento, com histórico;
  **sem `dailyMf`** devolve o controle ao cálculo dinâmico).

### O valor dinâmico (cofre × cotação)

A cada dia pago, o valor sai de três contas (`RbuValueCalculator`, puro e testado à parte):

1. **Lastro disponível** = cofre (`coin_tesouraria`) + o que ainda está na reserva do RBU
   (`coin_rbu_reserva`), menos a reserva operacional (`runway × reservePct`, padrão 10%). O que já
   foi distribuído às pessoas não é lastro.
2. **Teto por pessoa** = lastro disponível ÷ horizonte (365 dias, `runway-days`) ÷ elegíveis.
3. **Preço da faísca** = faíscas × min(cotação, 10.000 µR) ÷ cotação. Só **abaixa** o direito: a
   faísca cara não infla o RBU; a faísca barata faz o mesmo direito comprar o mesmo que antes.

O resultado é limitado a ±`max-change-pct` (50%) contra o valor vigente e à faixa
[`min-daily-mf`, `max-daily-mf`] (1 faísca … 100.000 faíscas), arredondado para baixo. Cada cálculo
grava uma revisão `auto` da política (id `auto`; a anterior fica aposentada como `auto@<revisão>`,
consultável pelos recibos e ciclos que a usaram) com `basis_json` — a conta inteira, visível no
painel e no recibo. No máximo 2 revisões automáticas por dia de plataforma.

- **O dia planejado não muda:** a revisão com que o dia foi planejado é a que paga o dia (recuperação
  de dia antigo não recalcula nem muda o que já foi pago).
- **Decisão manual vence o cálculo:** se o admin publicar um valor manual (com `dailyMf`), o cálculo
  não passa por cima dela até ele publicar de novo sem valor (volta ao dinâmico).
- **Campos**: `rede.coin.rbu.dynamic.enabled` (true), `min-daily-mf` (1000), `max-daily-mf`
  (100000000), `runway-days` (365), `reserve-pct` (10), `max-change-pct` (50),
  `max-inserts-per-day` (2).
- **Conferência com o ledger:** todo domingo 04:00 (e sob demanda) os créditos de `coin_rbu_credits`
  do mês são comparados com os `REWARD` ref `rbu:%`; o resultado fica em `coin_rbu_cycles`
  (`<mês>:conferencia`) com "DIVERGÊNCIA" na mensagem quando não bate. A conferência não corrige
  nada sozinha: o ledger só se corrige com lançamento novo.
- **Independência do RPA:** RBU e RPA têm reservas e orçamentos SEPARADOS. O RPA nunca consome o
  orçamento do RBU, nem o contrário.
- **Independência da presença e da sequência:** o RBU NÃO soma o bônus de sequência. Presença
  (3 faíscas na primeira ação real do dia) e sequência (+3 nos dias 7, 14, 21…) são passivos
  separados, com refs próprios (`presenca:<dia>`, `sequencia:<dia>`), pagos só a quem agiu no dia;
  não há lançamento em comum nem pagamento duplo (o ref do RBU é `rbu:<usuário>:<dia>`).

## Recompensa por atividade (RPA)

Programa semanal de títulos para contribuições avaliadas por qualidade — **nunca** por curtida,
visualização ou volume.

| Item | Valor |
|---|---|
| Ciclo | semanal: os 7 dias anteriores à meia-noite de hoje (São Paulo); calculado domingo 00:10 |
| Orçamento do ciclo | **200 faíscas** (`RpaParams.DEFAULT_CYCLE_BUDGET_MF`), ajustável |
| Título base | 10 faíscas (score neutro 50, peso 1, sem concorrência) |
| Piso de score | 40 (0–100) |
| Teto por pessoa | POR domínio (publicações 3, comentários 2, perguntas 2, comunidades 1, microprojetos 2, mentorias 2, moderação 3) — não existe teto universal de três |
| Reserva | `coin_rpa_reserva` |
| API da pessoa | `GET /carteira/rpa` (títulos pagos E recusados, com o motivo), `GET /carteira/rpa/criterios` |
| API do admin | `GET /admin/carteira/rpa`, `POST /admin/carteira/rpa/parametros`, `POST /admin/carteira/rpa/ciclos/{ciclo}/calcular`, `POST /admin/carteira/rpa/ciclos/{ciclo}/fechar`, `GET /admin/carteira/rpa/usuarios/{userId}`, `POST /admin/carteira/rpa/revisao` |

**Domínios e como cada um pontua** (cada domínio é um avaliador `RpaDomainEvaluator`; adicionar
categoria = adicionar um componente, o núcleo não muda):

| Domínio | Pontuação (0–100) |
|---|---|
| Publicações | pessoas reais que comentaram DEPOIS do post (até 60) + profundidade do texto/tipo (até 40); comentários do próprio autor valem pouco; curtidas, quase nada |
| Comentários | conteúdo + resposta a outra pessoa + reciprocidade + conversa que gerou (outras pessoas no post) |
| Perguntas | pergunta com resposta aceita e resolvida no período |
| Comunidades | criação que reuniu outras pessoas, com descrição e assunto |
| Microprojetos | entrega concluída (quem entregou recebe) |
| Mentorias | sessão COMPLETED (o mentor recebe) |
| Moderação | denúncias revisadas no período; quem está sob sanção no período não recebe |

**Seleção** (`RpaSelection`, funções puras e testadas sem banco): orçamento dividido por pesos;
cada domínio paga a própria fila em ordem de score; preço = base × qualidade × concorrência (teto
3×), nunca acima da base por título; o que não coube disputa, em ordem GLOBAL de score, o que
sobrou de qualquer domínio; **nunca se gasta além do orçamento do ciclo**; o que não é pago volta
à tesouraria no fechamento (`rpa-sobra:<ciclo>`).

**Segurança e anti-abuso** (`RpaRisk`): auto-interação (a contribuição conversa com a própria
conta), ping-pong (duas contas que só conversam entre si, 3+ interações), domínio fabricado (a
maioria do que compõe o título vem de uma conta), volume em bloco (6+ contribuições da mesma conta
em 10 minutos — registrado), conta em 5+ domínios no mesmo ciclo. Nada disso bloqueia conta: cada
decisão fica REGISTRADA (paga ou recusada, com score, justificativa e sinais) e o admin revisa
(`KEEP` mantém; `COMPENSATE` registra a decisão de compensar — o ledger não é reescrito).

**Idempotência:** o ref do título é `rpa:<ciclo>:<domínio>:<origem>`. A mesma contribuição nunca é
paga duas vezes, nem recalculando o ciclo.

## Taxa de envio (transferência P2P)

| Item | Valor |
|---|---|
| Quem paga | o **remetente**; o destinatário recebe o valor cheio |
| Alíquota | **2%** (`FeePolicy.DEFAULT_FEE_BPS = 200`) |
| Incide sobre | o valor **que excede** a franquia mensal |
| Franquia | **300 faíscas por mês-calendário** (São Paulo), acumulada entre envios |
| Isenções | gorjeta até 10 faíscas (não consome franquia); RBU, RPA e escrow de mentoria não pagam |
| Arredondamento | inteiro para baixo; abaixo de 1 fagulha não cobra (nem inventa taxa mínima) |
| Estorno | reversão lança `REVERSAL_IN`/`REVERSAL_OUT`; o histórico original NUNCA é apagado |

Prévia antes de confirmar: `GET /carteira/transferencias/taxa?valor=<mf>&gorjeta=<bool>` devolve
valor, taxa, `totalDebitado`, `valorRecebido`, isenção, motivo e franquia restante. A resposta do
envio (`POST /carteira/transferencias`) traz os mesmos campos. Cada decisão é registrada em
`coin_fee_events` (e a soma das taxas registradas casa com `FEE_IN` da conta de taxas).

## Marketplace

Marketplace da comunidade e cosméticos não mudaram de regra: compra com faísca existente, comissão
da plataforma vai para o cofre; nada emite faísca por compra.

## Migrações

`V396__economy_integrity.sql` e `V397__economy_rbu_fee_rpa.sql` criam só estruturas novas
(`coin_rbu_*`, `coin_fee_*`, `coin_rpa_*`, origens de emissão). **Nenhum saldo, lançamento ou
histórico é reescrito.** Backfills são idempotentes (os parâmetros iniciais são gravados só se não
existirem).

## Simulação e custo projetado

`faiscas-economia/simulador_rpa.py` (no workspace de planejamento, fora do repositório) reflete os
parâmetros acima e uma conta por pessoa. Ele confere a identidade contábil todo dia (Σ saldos +
cofre + reservas = gênese) e reproduz a regra do distribuidor: **dia inteiro ou nada**, pendente
quando o orçamento do mês ou o lastro do cofre não cobrem todo o dia.

Com o cálculo dinâmico, o custo do ano é o lastro dividido pelo horizonte (o que o cofre mantém
por dia), e o valor por pessoa depende da base:

    emissão do dia = elegíveis × min(lastro disponível ÷ 365 ÷ elegíveis × ajuste de cotação, faixa)
    emissão por pessoa/ano ≈ 365 × valor do dia (cada pessoa conta a partir da idade mínima)

Com o lastro de referência (≈ 440 faíscas por pessoa/ano), o valor do dia fica próximo das 3
faíscas antigas; com mais gente crescendo sobre o mesmo cofre, o valor por pessoa desce. As tabelas
de gênese abaixo mostram o cenário do valor FIXO de 3 faíscas (o que o dinâmico substitui).

**Sustentabilidade.** O limite não é o orçamento mensal (10.000.000 faíscas cobrem ~111 mil pessoas
a 3 faíscas/dia), é o LASTRO da gênese: **~440 faíscas por pessoa** no primeiro ano (100 do airdrop
de abertura + ~340 de RBU). Com a gênese atual de 2.000.000 faíscas, o cofre atende ~4,5 mil
pessoas por um ano; o restante do direito fica **pendente e registrado** (`INSUFFICIENT`, no painel
do admin), nunca pago pela metade nem reduzido por pessoa. Cenários no simulador
(`--saldo-inicial <faíscas>`):

| Gênese | 1.000 pessoas | 5.000 pessoas | 10.000 pessoas |
|---|---|---|---|
| 2.000.000 | RBU pago 322.530; pendente 723.000 | pago 105.021; pendente 5.122.509 | pago 66.012; pendente 10.389.018 |
| 4.000.000 | pago 727.530; pendente 318.000 | pendente 4.830.000 | pendente 10.245.009 |
| 10.000.000 | RBU integral; autonomia ~11,5 meses | pendente 3.630.000 | pendente 9.270.000 |
| 20.000.000 | RBU integral; autonomia ~37,6 meses | pendente 1.635.000 | pendente 7.290.000 |
| 40.000.000 | RBU integral; autonomia ~90 meses | RBU integral; autonomia ~6,2 meses | pendente 3.330.000 |

A leitura do valor FIXO de 3 faíscas: ele é sustentável só enquanto o cofre tiver ~440 faíscas por
pessoa elegível no ano. Com o cálculo dinâmico, o valor não quebra nem fica pendente por falta de
lastro: ele **se ajusta para baixo** (até o piso de 1 faísca/dia) conforme o cofre divide pelo
horizonte e pela base. O `INSUFFICIENT` fica para o caso em que nem o piso cobre todo mundo, e o
orçamento mensal continua sendo um teto separado. Expandir a base sem ampliar o lastro passa a
reduzir o recebido por pessoa, não a criar dívida pendente — o simulador reproduz a mesma fórmula e
mostra o valor por pessoa em cada cenário.
