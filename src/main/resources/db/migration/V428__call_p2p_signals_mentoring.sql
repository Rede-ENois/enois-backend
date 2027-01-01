-- Chamadas P2P nativas: sinalização WebRTC e vínculo da sala com a mentoria.
--
-- `call_signals` é a caixa de entrada curta de oferta/resposta/ICE entre dois participantes que já
-- estão na sala. O payload nunca passa por log nem pelo stream: o SSE só avisa que há sinal novo e
-- o destinatário busca pelo endpoint autorizado. As linhas vencem em poucos minutos.
--
-- `mentoring_session_id` e `mentoring_mentor_id` ligam a chamada nativa à sessão de mentoria (uma
-- sala por sessão) ou à sala fixa do mentor (mesma sala em todas as sessões). São nulas em todas
-- as chamadas já existentes.
--
-- Aditiva e idempotente; sem chave estrangeira de propósito (collation do MariaDB de produção).
alter table call_sessions
  add column if not exists mentoring_session_id varchar(255) null after table_id;

alter table call_sessions
  add column if not exists mentoring_mentor_id varchar(255) null after mentoring_session_id;

create index if not exists idx_call_sessions_mentoring_session on call_sessions (mentoring_session_id, state);

create index if not exists idx_call_sessions_mentoring_mentor on call_sessions (mentoring_mentor_id, state);

create table if not exists call_signals (
  id bigint not null auto_increment,
  call_id varchar(255) not null,
  from_user_id varchar(255) not null,
  to_user_id varchar(255) not null,
  kind varchar(16) not null,
  payload text not null,
  created_at timestamp(3) not null,
  primary key (id),
  key idx_call_signals_recipient (call_id, to_user_id, id),
  key idx_call_signals_created (created_at)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;

-- Salas de mentoria passam a ser nativas do Énóis (P2P), não mais salas do Epapo.
update mentors
  set room_mode = 'ENOIS_SESSION'
  where room_mode in ('EPAPO_SESSION', 'JITSI_SESSION');

update mentors
  set room_mode = 'ENOIS_PERMANENT'
  where room_mode in ('EPAPO_PERMANENT', 'JITSI_PERMANENT');

update mentor_sessions
  set room_mode = 'ENOIS_SESSION'
  where room_mode in ('EPAPO_SESSION', 'JITSI_SESSION');

update mentor_sessions
  set room_mode = 'ENOIS_PERMANENT'
  where room_mode in ('EPAPO_PERMANENT', 'JITSI_PERMANENT');

-- Sessões antigas guardavam o link/nome da sala do Epapo; o modo nativo não usa mais esse valor.
update mentor_sessions
  set room_url = null
  where room_mode in ('ENOIS_SESSION', 'ENOIS_PERMANENT');
