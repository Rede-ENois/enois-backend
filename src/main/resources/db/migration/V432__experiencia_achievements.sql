-- Conquistas compartilhadas das experiências: código global (game vazio) ou por jogo.
-- Aditiva e idempotente; o catálogo de códigos e a avaliação ficam na aplicação.
create table if not exists experiencia_achievements (
  user_id varchar(255) not null,
  code varchar(48) not null,
  game varchar(32) not null default '',
  achieved_at timestamp not null,
  primary key (user_id, code, game)
);

create index if not exists idx_experiencia_achievements_user
  on experiencia_achievements (user_id, achieved_at);
