-- Economia das faíscas — RBU, taxa de transferência e RPA.
--
-- Nada aqui reescreve saldo, lançamento ou histórico: só cria estruturas aditivas. Os valores
-- econômicos ficam em tabelas de parâmetro com HISTÓRICO (nunca em coluna editada no lugar),
-- porque uma mudança de valor não pode alterar o que já foi pago.

-- ---------------------------------------------------------------------------------------------
-- 1) RBU (Renda Básica Universal diária). Parâmetro vigente + histórico de mudanças.
--    `revision` conta as mudanças; a vigente é a de maior `revision` cujo `effective_at` já passou.
-- ---------------------------------------------------------------------------------------------
create table if not exists coin_rbu_policy (
  id varchar(64) not null,
  daily_mf bigint not null,
  monthly_budget_mf bigint not null,
  revision int not null,
  note varchar(255) null,
  changed_by varchar(64) null,
  effective_at timestamp not null,
  created_at timestamp not null,
  primary key (id)
) engine=InnoDB default charset=utf8mb4;

create index if not exists idx_coin_rbu_policy_time on coin_rbu_policy (revision, effective_at);

-- Um crédito por usuário por dia (RBU): a chave única é a garantia de "só uma vez por dia",
-- não a checagem antes de lançar.
create table if not exists coin_rbu_credits (
  id varchar(64) not null,
  user_id varchar(255) not null,
  rbu_day varchar(10) not null,
  amount_mf bigint not null,
  policy_id varchar(64) null,
  ledger_ref varchar(255) not null,
  created_at timestamp not null,
  primary key (id),
  constraint uk_coin_rbu_credit_user_day unique (user_id, rbu_day)
) engine=InnoDB default charset=utf8mb4;

create index if not exists idx_coin_rbu_credit_day on coin_rbu_credits (rbu_day, created_at);

-- Um fechamento por dia. `state` = RUNNING claímado pela execução única; DONE, ou INSUFFICIENT
-- (registra falta e alerta o admin; nada é pago pela metade e o dia fica pendente).
create table if not exists coin_rbu_cycles (
  rbu_day varchar(10) not null,
  state varchar(16) not null,
  eligible int not null,
  paid int not null,
  waived int not null,
  amount_per_user_mf bigint not null,
  paid_mf bigint not null,
  missing_mf bigint not null,
  policy_id varchar(64) null,
  attempted_at timestamp not null,
  finished_at timestamp null,
  message varchar(500) null,
  primary key (rbu_day)
) engine=InnoDB default charset=utf8mb4;

-- ---------------------------------------------------------------------------------------------
-- 2) Taxa de transferência P2P: parâmetro histórico + franquia mensal consumida por usuário.
--
-- Regra vigente (decisão registrada): o REMETENTE paga, o destinatário recebe cheio; 2% sobre o
-- valor QUE EXCEDE a franquia de 300 faíscas por mês-calendário (São Paulo); gorjetas de até 10
-- faíscas isentas; RPA/RBU/escrow/internas fora. A franquia é um direito mensal acumulado, não
-- um valor fixo por envio: 100 + 100 + 100 hoje e mais 100 amanhã = nenhuma taxa; o 401º paga.
--
-- Versão 2 (V397): a regra "por envio" chegou a rodar no ambiente de testes desta iteração; ela
-- cobrava menos do que a decisão dizia. No MySQL/MariaDB, um comentário que a primeira versão
-- gravou no HISTÓRICO de migrações está atrelado à soma de verificação do arquivo, então editar
-- o arquivo sem subir a versão quebraria o "validate" no ambiente que já aplicou a V397.
-- (No H2 dos testes, onde o estado não importa, esta versão roda do zero.)
-- ATENÇÃO: `coin_fee_policy.franchise_per_transfer` não é coluna — o sinalizador que o
-- FeePolicy carrega (true = franquia acumulada no mês) é fixo no código (FeePolicy.initial).
-- ---------------------------------------------------------------------------------------------
create table if not exists coin_fee_policy (
  id varchar(64) not null,
  fee_bps int not null,
  franchise_mf bigint not null,
  tip_exempt_max_mf bigint not null,
  revision int not null,
  note varchar(255) null,
  changed_by varchar(64) null,
  effective_at timestamp not null,
  created_at timestamp not null,
  primary key (id)
) engine=InnoDB default charset=utf8mb4;

create index if not exists idx_coin_fee_policy_time on coin_fee_policy (revision, effective_at);

-- UMA linha por (pagador, mês): o direito de franquia é consumido com a linha travada, então
-- duas transferências simultâneas nunca consomem o mesmo trecho de franquia.
-- `exempt_mf` separa as isenções por gorjeta (auditoria); `used_mf` é o direito JÁ COBRIDO no
-- mês (total coberto pela franquia), que diminui o restante.
create table if not exists coin_fee_franchise (
  payer_id varchar(255) not null,
  period varchar(7) not null,
  used_mf bigint not null,
  exempt_mf bigint not null,
  fee_mf bigint not null,
  transfers int not null,
  updated_at timestamp not null,
  primary key (payer_id, period)
) engine=InnoDB default charset=utf8mb4;

-- Registro de cada decisão de taxa: quanto foi tributado, quanto a franquia absorveu, o valor
-- que chegou ao receptor e a chave de idempotência do lançamento. Serve de auditoria e de teste
-- de integridade (soma das taxas registradas == FEE_IN da conta de transferência).
create table if not exists coin_fee_events (
  ref varchar(255) not null,
  payer_id varchar(255) not null,
  receiver_id varchar(255) not null,
  amount_mf bigint not null,
  fee_mf bigint not null,
  franchise_used_mf bigint not null,
  taxable_mf bigint not null,
  exempt tinyint not null,
  period varchar(7) not null,
  policy_id varchar(64) null,
  created_at timestamp not null,
  primary key (ref)
) engine=InnoDB default charset=utf8mb4;

create index if not exists idx_coin_fee_events_period on coin_fee_events (period, created_at);

-- ---------------------------------------------------------------------------------------------
-- 3) RPA (Reward Program for Activities): ciclos, orçamento por domínio, candidatos, decisões.
-- ---------------------------------------------------------------------------------------------
create table if not exists coin_rpa_cycles (
  id varchar(7) not null,
  state varchar(16) not null,
  budget_mf bigint not null,
  distributed_mf bigint not null,
  reserved_mf bigint not null,
  redistributed_mf bigint not null,
  opened_at timestamp not null,
  closed_at timestamp null,
  closed_by varchar(64) null,
  primary key (id)
) engine=InnoDB default charset=utf8mb4;

-- Orçamento do ciclo por domínio. `unused_mf` = o que sobrou do domínio e foi redistribuído.
create table if not exists coin_rpa_domain_budgets (
  cycle_id varchar(7) not null,
  domain varchar(40) not null,
  budget_mf bigint not null,
  spent_mf bigint not null,
  unused_mf bigint not null,
  primary key (cycle_id, domain)
) engine=InnoDB default charset=utf8mb4;

-- Candidatos registrados pelos avaliadores (um por contribuição; a chave é domínio+origem).
create table if not exists coin_rpa_candidates (
  cycle_id varchar(7) not null,
  domain varchar(40) not null,
  origin_id varchar(255) not null,
  user_id varchar(255) not null,
  score int not null,
  base_mf bigint not null,
  title_mf bigint not null,
  status varchar(16) not null,
  justification varchar(1000) null,
  signals varchar(1000) null,
  ref varchar(255) not null,
  decided_at timestamp null,
  decided_by varchar(64) null,
  primary key (cycle_id, domain, origin_id)
) engine=InnoDB default charset=utf8mb4;

create index if not exists idx_coin_rpa_candidates_user on coin_rpa_candidates (cycle_id, user_id);
create unique index if not exists uk_coin_rpa_candidates_ref on coin_rpa_candidates (ref);

-- Parâmetros do RPA (teto individual, peso de avaliação e multiplicador de concorrência por
-- domínio, piso do score). JSON simples: {"maxTitlesPerUser":3,"domains":{"comments":1.0}}
create table if not exists coin_rpa_settings (
  name varchar(40) not null,
  value_json varchar(4000) not null,
  updated_by varchar(64) null,
  updated_at timestamp not null,
  primary key (name)
) engine=InnoDB default charset=utf8mb4;

-- Decisões de revisão do admin sobre um título já pago (o ledger não é reescrito: a decisão é
-- a fonte para compensação manual, que gera lançamento próprio).
create table if not exists coin_rpa_reviews (
  id varchar(64) not null,
  candidate_ref varchar(255) not null,
  decision varchar(16) not null,
  note varchar(500) null,
  reviewer_id varchar(64) not null,
  created_at timestamp not null,
  primary key (id)
) engine=InnoDB default charset=utf8mb4;

create index if not exists idx_coin_rpa_reviews_ref on coin_rpa_reviews (candidate_ref);