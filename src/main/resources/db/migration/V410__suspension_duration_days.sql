-- Duração explícita da suspensão (em dias), escolhida no painel administrativo.
-- Nula mantém o prazo padrão configurado em rede.moderation.suspension.grace-days.
alter table user_sanctions add column if not exists duration_days int null;
