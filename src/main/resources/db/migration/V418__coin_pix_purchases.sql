-- Compra de faíscas com Pix (ordens, cotação travada, taxa e impacto de preço).
-- O dinheiro fica fora do ledger de faíscas: a confirmação debita o cofre e credita a
-- carteira da pessoa (supply fixo preservado). Sem venda de volta pela plataforma.
create table if not exists coin_purchase_orders (
  id varchar(64) not null,
  owner_user_id varchar(64) not null,
  txid varchar(25) not null,
  amount_cents bigint not null,
  fee_bps int not null,
  fee_cents bigint not null,
  net_cents bigint not null,
  base_rate_micros bigint not null,
  effective_rate_micros bigint not null,
  impact_bps int not null,
  share_bps int not null,
  spark_amount_mf bigint not null,
  status varchar(24) not null,
  payment_expires_at timestamp(3) not null,
  paid_at timestamp(3) null,
  e2e_id varchar(80) null,
  approved_at timestamp(3) null,
  approved_by varchar(64) null,
  support_ticket_id varchar(64) null,
  created_at timestamp(3) not null,
  primary key (id),
  constraint uk_coin_purchase_txid unique (txid),
  constraint uk_coin_purchase_e2e unique (e2e_id),
  key idx_coin_purchase_owner (owner_user_id, created_at),
  key idx_coin_purchase_status (status),
  key idx_coin_purchase_expires (payment_expires_at)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;
