-- Competitividade das experiências: perda perdoada ao bater meta/recorde e bônus por recorde global.
-- Aditiva e idempotente; não altera dados existentes (defaults preservam o comportamento antigo
-- para rodadas já submetidas).
alter table experiencia_runs
  add column if not exists loss_waived boolean not null default false;

alter table experiencia_runs
  add column if not exists record_bonus_mf bigint not null default 0;
