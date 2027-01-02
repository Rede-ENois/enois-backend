-- Estado persistente dos jogos de longa duração: um documento JSON versionado por pessoa/jogo.
-- Aditiva e idempotente; a concorrência otimista usa a coluna version.
create table if not exists experiencia_persistent_states (
  user_id varchar(255) not null,
  game varchar(32) not null,
  version integer not null,
  state longtext not null,
  updated_at timestamp not null,
  created_at timestamp not null,
  primary key (user_id, game)
);
