-- Economia da faísca: piso evolutivo e reforço temporário do piso.
-- Aditiva e idempotente: linha única (id = 1) com o piso normal, o pico histórico e o fim do
-- reforço de piso (quando a cotação atinge R$ 1,00, o piso vai a R$ 0,10 por 30 dias).
create table if not exists coin_economy_state (
  id int not null primary key,
  floor_micros bigint not null,
  peak_micros bigint not null,
  boost_until timestamp(3) null,
  updated_at timestamp(3) not null
);
