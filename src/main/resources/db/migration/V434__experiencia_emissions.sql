-- Orçamento de emissão das experiências: cada recompensa concedida em Faíscas por jogo registra
-- o valor e o dia para tetos por jogador (dia/semana) e global diário, além de idempotência por ref.
-- A trava por jogo serializa a checagem de orçamento entre requisições concorrentes.
create table if not exists experiencia_emissions (
  id bigint not null auto_increment,
  user_id varchar(255) not null,
  game varchar(32) not null,
  ref varchar(255) not null,
  amount_mf bigint not null,
  emitted_day date not null,
  created_at timestamp not null,
  primary key (id),
  unique key uk_experiencia_emissions_ref (ref),
  index idx_experiencia_emissions_user (user_id, game, emitted_day),
  index idx_experiencia_emissions_game (game, emitted_day)
);

create table if not exists experiencia_emission_locks (
  game varchar(32) not null,
  primary key (game)
);
