-- Contestação de transferência: "deixar em investigação" (estado INVESTIGATING) e a trilha de
-- quem pegou. Nada de decisão automática: o estado novo só continua na fila dizendo que alguém
-- está olhando; decidir continua exigindo deferir/rejeitar com nota.
--
-- As colunas são anuláveis: as contestações antigas ficam como estão (histórico não é reescrito).
alter table coin_disputes add column if not exists investigating_by varchar(255) null;
alter table coin_disputes add column if not exists investigating_since timestamp null;

-- A fila lê state in ('OPEN','INVESTIGATING') ordenada por created_at: o índice novo cobre a
-- consulta inclusive para as linhas já existentes (o antigo era só por state).
create index if not exists idx_coin_disputes_pending on coin_disputes (state, created_at);
