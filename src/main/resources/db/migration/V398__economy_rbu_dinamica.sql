-- RBU dinâmico: o valor diário passa a sair do LASTRO do cofre e do PREÇO da faísca, em vez de
-- um número fixo. A tabela de política continua sendo o histórico: a revisão de id 'auto' guarda
-- o cálculo do dia (com o lastro, a cotação, a base elegível e a nota) e as revisões manuais
-- continuam por cima — enquanto uma revisão manual mais nova estiver vigente, o cálculo não anda.
--
-- Aditivo: só colunas novas (nullable, sem default que reescreva dado existente).
-- A coluna se chama `origin` e não `trigger`: `TRIGGER` é palavra reservada no MariaDB.

alter table coin_rbu_policy add column if not exists origin varchar(16) null;
alter table coin_rbu_policy add column if not exists basis_json varchar(4000) null;

create index if not exists idx_coin_rbu_policy_id_time on coin_rbu_policy (id, effective_at);
