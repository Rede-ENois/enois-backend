-- "O que há de novo" automático deixa de abrir sozinho: passa a ser opt-in nas configurações.
-- Zera o default da coluna e desliga para todas as contas existentes.
alter table user_preferences modify column whats_new_enabled boolean not null default false;
update user_preferences set whats_new_enabled = false;
