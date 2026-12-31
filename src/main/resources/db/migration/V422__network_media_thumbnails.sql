-- Énóis Distributed Network (fase 3): miniatura de mídia executada no nó (NODE_MEDIA).
--
-- Espelha network_media_jobs (V309) com as mesmas garantias: o Control Plane fixa a origem
-- (tamanho e sha-256) no pedido, mede o arquivo entregue pelo nó enquanto grava no staging e só
-- verifica quando a declaração bate com o medido. Uma linha por mídia: a chave de idempotência da
-- tarefa deriva de (mediaId, sha-256 da origem), então a mesma origem pedida de novo devolve o
-- mesmo trabalho.
--
-- Regra que não se negocia (docs/rede-distribuida/05 §2): só objeto de mídia público entra aqui.
-- O tipo da tarefa é a allowlist; não há coluna de classe de dado.

create table if not exists network_media_thumbnails (
  media_id varchar(64) not null,
  source_key varchar(512) not null,
  mime_type varchar(64) not null,
  source_bytes bigint not null,
  source_sha256 char(64) not null,
  result_key varchar(512) not null,
  result_bytes bigint null,
  result_sha256 char(64) null,
  status varchar(16) not null default 'PENDING',
  task_id varchar(40) null,
  last_error varchar(500) null,
  created_at datetime(3) not null,
  verified_at datetime(3) null,
  primary key (media_id),
  key idx_network_media_thumbnails_status (status, created_at),
  key idx_network_media_thumbnails_task (task_id)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;
