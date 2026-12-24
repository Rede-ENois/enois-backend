-- Avaliação de sessão de mentoria (#1411): quem contratou avalia a sessão depois que ela
-- aconteceu. Uma por sessão — a chave é o id da própria sessão, então um segundo envio vira
-- 409 em vez de sobrescrever a primeira nota. Sem chave estrangeira, como as demais tabelas de
-- mentoria: o histórico sobrevive ao perfil de mentor apagado. As linhas antigas não têm
-- avaliação (coluna nova, tabela nova); nada de dado existente muda.
create table if not exists mentor_session_ratings (
  session_id varchar(255) not null,
  mentor_id varchar(255) not null,
  mentee_id varchar(255) not null,
  score tinyint not null,
  comment varchar(1000) null,
  created_at datetime(6) not null,
  primary key (session_id),
  index idx_mentor_ratings_mentor (mentor_id)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;
