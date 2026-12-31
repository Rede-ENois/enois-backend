-- Dias em que a pessoa esteve logada/ativa no app (heartbeat de presença).
-- Base para RBU/RPA: conta que não loga no dia/ciclo não recebe a emissão.
create table if not exists user_presence_days (
  user_id varchar(64) not null,
  presence_day date not null,
  primary key (user_id, presence_day)
);
create index if not exists idx_user_presence_days_day on user_presence_days (presence_day);
