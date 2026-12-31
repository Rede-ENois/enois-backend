-- Tradução de postagens (LibreTranslate self-hosted) e idioma preferido da conta.
-- Aditiva e idempotente: contas existentes ficam sem idioma preferido e com a tradução
-- automática desligada; o catálogo de traduções guarda o resultado por hash do conteúdo.
alter table user_preferences add column if not exists preferred_locale varchar(16) null;
alter table user_preferences add column if not exists auto_translate_posts boolean not null default false;

create table if not exists content_translations (
  id varchar(64) not null,
  content_type varchar(32) not null,
  content_id varchar(64) not null,
  target_language varchar(16) not null,
  content_hash varchar(64) not null,
  source_language varchar(16) not null,
  translated_content longtext not null,
  translated_article_body longtext null,
  created_at timestamp not null,
  primary key (id)
);
