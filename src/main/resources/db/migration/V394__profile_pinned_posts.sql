-- Fixação de um post no próprio perfil (#1139 do front). Um só por pessoa: o id é o do autor, então
-- fixar outro substitui o anterior na mesma escrita; quem o desfaz é a pessoa, sem expiração.
create table if not exists profile_pinned_posts (
  author_id varchar(64) not null,
  post_id varchar(64) not null,
  pinned_at timestamp not null,
  primary key (author_id)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;
