-- Recordes das experiências interativas de /experiencias (sem emissão de faíscas).
create table if not exists experience_scores (
  user_id varchar(255) not null,
  game varchar(32) not null,
  best_score int not null,
  updated_at timestamp not null,
  primary key (user_id, game)
);
create index if not exists idx_experience_scores_ranking on experience_scores (game, best_score desc, updated_at asc);
