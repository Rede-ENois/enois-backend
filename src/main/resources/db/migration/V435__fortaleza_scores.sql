-- Ranking por desempenho da Última Fortaleza (jogo persistente 19): melhor pontuação por pessoa
-- em cada mapa/dificuldade, com ondas concluídas e vitória. Aditiva e idempotente.
create table if not exists experiencia_fortaleza_scores (
  user_id varchar(255) not null,
  mapa varchar(32) not null,
  dificuldade varchar(16) not null,
  pontuacao integer not null,
  ondas integer not null default 0,
  vitoria boolean not null default false,
  achieved_at timestamp not null,
  updated_at timestamp not null,
  primary key (user_id, mapa, dificuldade)
);

create index if not exists idx_experiencia_fortaleza_scores_rank
  on experiencia_fortaleza_scores (mapa, dificuldade, pontuacao desc, achieved_at asc, user_id asc);
