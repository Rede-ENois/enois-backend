-- Palavra: "Dobrar aposta" (duetto) — duas respostas por dia, 6 tentativas compartilhadas,
-- cada palpite é avaliado nos dois quadros. Acertar as duas dobra o prêmio; falhar perde a vitória.
-- Idempotente e aditivo; sessões existentes ficam com double_status nulo e double_bonus falso.
create table if not exists daily_word_double_challenges (
  challenge_date date not null primary key,
  answer_a varchar(5) not null,
  answer_b varchar(5) not null
);
create table if not exists daily_word_double_sessions (
  challenge_date date not null,
  user_id varchar(255) not null,
  status varchar(16) not null,
  attempts int not null default 0,
  started_at timestamp(3) not null,
  completed_at timestamp(3) null,
  integrity_flag varchar(32) null,
  primary key (challenge_date, user_id)
);
create table if not exists daily_word_double_guesses (
  challenge_date date not null,
  user_id varchar(255) not null,
  attempt_no int not null,
  request_id varchar(80) not null,
  guess varchar(5) not null,
  marks_a varchar(64) not null,
  marks_b varchar(64) not null,
  primary key (challenge_date, user_id, attempt_no),
  constraint uk_daily_word_double_guesses_request unique (challenge_date, user_id, request_id)
);
alter table daily_word_sessions add column if not exists double_status varchar(16) null;
alter table daily_word_sessions add column if not exists double_bonus boolean not null default false;
