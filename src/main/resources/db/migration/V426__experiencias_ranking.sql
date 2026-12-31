-- Etapa E das experiências: rodadas emitidas pelo servidor (para validar duração e placar
-- plausível antes de confiar em qualquer resultado) e ranking por jogo com ordenação estável.
-- Aditiva e idempotente: não mexe em dados de jogos diários nem na carteira.
create table if not exists experiencia_runs (
  id varchar(64) not null,
  user_id varchar(255) not null,
  game varchar(32) not null,
  seed bigint not null,
  started_at timestamp not null,
  submitted_at timestamp null,
  status varchar(16) not null,
  score integer null,
  duration_ms bigint null,
  mistakes integer not null default 0,
  lost_mf bigint not null default 0,
  reward_status varchar(24) null,
  primary key (id)
);

create index if not exists idx_experiencia_runs_user_game
  on experiencia_runs (user_id, game, started_at);

create table if not exists experiencia_scores (
  user_id varchar(255) not null,
  game varchar(32) not null,
  best_score integer not null,
  achieved_at timestamp not null,
  updated_at timestamp not null,
  primary key (user_id, game)
);

create index if not exists idx_experiencia_scores_rank
  on experiencia_scores (game, best_score desc, achieved_at asc, user_id asc);
