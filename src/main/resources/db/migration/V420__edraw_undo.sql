-- Desfazer a última pintura em até 5 minutos: guarda quanto de energia (comum/Booster) cada
-- pedido gastou e o estado anterior exato de cada pixel para restaurar com segurança.
alter table edraw_paint_requests add column if not exists hourly_spent int not null default 0;
alter table edraw_paint_requests add column if not exists booster_spent int not null default 0;
alter table edraw_paint_requests add column if not exists undone_at timestamp(3) null;

create table if not exists edraw_paint_request_pixels (
  user_id varchar(64) not null,
  request_id varchar(80) not null,
  x int not null,
  y int not null,
  painted_color_hex char(7) not null,
  painted_at timestamp(3) not null,
  prev_color_rgb int null,
  prev_color_hex char(7) null,
  prev_user_id varchar(64) null,
  prev_origin varchar(16) null,
  prev_changed_at timestamp(3) null,
  primary key (user_id, request_id, x, y)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;
