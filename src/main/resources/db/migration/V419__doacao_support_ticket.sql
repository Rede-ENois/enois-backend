-- Comprovante de doação pelo suporte: o print vai no chamado (categoria DONATION) e o time
-- aprova no painel; a doação guarda o chamado aberto para a aprovação ser idempotente.
alter table doacoes add column if not exists support_ticket_id varchar(64) null;
create index if not exists idx_doacoes_support_ticket on doacoes (support_ticket_id);
