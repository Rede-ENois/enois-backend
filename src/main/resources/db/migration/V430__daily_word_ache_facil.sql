-- Palavras: terceiro modo "Ache Facil" (4 palavras de 7 letras, 10 tentativas compartilhadas).
-- Aditivo e idempotente; sessoes existentes ficam com ache_facil_status nulo e ache_facil_bonus falso.
create table if not exists daily_word_ache_facil_challenges (
  challenge_date date not null primary key,
  answer_a varchar(7) not null,
  answer_b varchar(7) not null,
  answer_c varchar(7) not null,
  answer_d varchar(7) not null
);
create table if not exists daily_word_ache_facil_sessions (
  challenge_date date not null,
  user_id varchar(255) not null,
  status varchar(16) not null,
  attempts int not null default 0,
  started_at timestamp(3) not null,
  completed_at timestamp(3) null,
  integrity_flag varchar(32) null,
  primary key (challenge_date, user_id)
);
create table if not exists daily_word_ache_facil_guesses (
  challenge_date date not null,
  user_id varchar(255) not null,
  attempt_no int not null,
  request_id varchar(80) not null,
  guess varchar(7) not null,
  marks_a varchar(64) not null,
  marks_b varchar(64) not null,
  marks_c varchar(64) not null,
  marks_d varchar(64) not null,
  primary key (challenge_date, user_id, attempt_no),
  constraint uk_daily_word_ache_facil_guesses_request unique (challenge_date, user_id, request_id)
);
alter table daily_word_sessions add column if not exists ache_facil_status varchar(16) null;
alter table daily_word_sessions add column if not exists ache_facil_bonus boolean not null default false;
