-- Édraw: canvas colaborativo 3840x2160, energia, histórico, eventos, Booster Pix e moderação.
-- Migração aditiva e idempotente; nenhum dado existente é alterado.

create table if not exists edraw_pixels (
  x int not null,
  y int not null,
  chunk_x int not null,
  chunk_y int not null,
  color_rgb int not null,
  color_hex char(7) not null,
  user_id varchar(64) null,
  origin varchar(16) not null,
  changed_at timestamp(3) not null,
  primary key (x, y),
  key idx_edraw_pixels_chunk (chunk_x, chunk_y),
  key idx_edraw_pixels_user (user_id)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;

create table if not exists edraw_pixel_history (
  id bigint not null auto_increment,
  x int not null,
  y int not null,
  chunk_x int not null,
  chunk_y int not null,
  color_rgb int not null,
  color_hex char(7) not null,
  old_color_hex char(7) null,
  user_id varchar(64) null,
  origin varchar(16) not null,
  booster_id varchar(64) null,
  changed_at timestamp(3) not null,
  primary key (id),
  key idx_edraw_history_coords (x, y, changed_at),
  key idx_edraw_history_user (user_id, changed_at),
  key idx_edraw_history_time (changed_at)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;

create table if not exists edraw_energy (
  user_id varchar(64) not null,
  available int not null,
  booster_pixels int not null default 0,
  last_regen_at timestamp(3) not null,
  updated_at timestamp(3) not null,
  primary key (user_id)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;

create table if not exists edraw_paint_requests (
  user_id varchar(64) not null,
  request_id varchar(80) not null,
  payload_hash char(64) not null,
  pixels_count int not null,
  created_at timestamp(3) not null,
  primary key (user_id, request_id)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;

create table if not exists edraw_achievements (
  user_id varchar(64) not null,
  code varchar(40) not null,
  unlocked_at timestamp(3) not null,
  primary key (user_id, code)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;

create table if not exists edraw_events (
  id varchar(64) not null,
  title varchar(160) not null,
  description varchar(1000) not null,
  target_pixels int not null,
  region_x int null,
  region_y int null,
  region_w int null,
  region_h int null,
  starts_at timestamp(3) not null,
  ends_at timestamp(3) not null,
  created_by varchar(64) not null,
  created_at timestamp(3) not null,
  primary key (id),
  key idx_edraw_events_dates (starts_at, ends_at)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;

create table if not exists edraw_highlights (
  id varchar(64) not null,
  title varchar(160) not null,
  description varchar(1000) not null,
  region_x int not null,
  region_y int not null,
  region_w int not null,
  region_h int not null,
  created_by varchar(64) not null,
  created_at timestamp(3) not null,
  primary key (id),
  key idx_edraw_highlights_created (created_at)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;

create table if not exists edraw_boosters (
  id varchar(64) not null,
  owner_user_id varchar(64) not null,
  txid varchar(25) not null,
  amount_cents bigint not null,
  pixel_amount int not null,
  method varchar(16) not null default 'PIX',
  spark_cost_mf bigint null,
  client_request_id varchar(80) null,
  status varchar(24) not null,
  payment_expires_at timestamp(3) not null,
  paid_at timestamp(3) null,
  e2e_id varchar(80) null,
  approved_at timestamp(3) null,
  approved_by varchar(64) null,
  support_ticket_id varchar(64) null,
  created_at timestamp(3) not null,
  primary key (id),
  constraint uk_edraw_boosters_txid unique (txid),
  constraint uk_edraw_boosters_e2e unique (e2e_id),
  constraint uk_edraw_boosters_client_request unique (owner_user_id, client_request_id),
  key idx_edraw_boosters_owner (owner_user_id, created_at),
  key idx_edraw_boosters_status (status),
  key idx_edraw_boosters_payment_expires (payment_expires_at)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;

create table if not exists edraw_booster_payment_events (
  id bigint not null auto_increment,
  booster_id varchar(64) not null,
  event_type varchar(32) not null,
  e2e_id varchar(80) null,
  amount_cents bigint null,
  detail varchar(1000) null,
  created_at timestamp(3) not null,
  primary key (id),
  key idx_edraw_booster_payment_events_booster (booster_id, created_at)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;
