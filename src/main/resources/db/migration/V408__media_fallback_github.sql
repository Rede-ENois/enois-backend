-- Fallback PUBLICO de imagem via repositorio GitHub publico (ver docs/MIDIA-FALLBACK-GITHUB.md).
--
-- private_content: objeto referenciado por conversa privada (marcado no envio da mensagem). A
-- barreira tecnica do fallback recusa qualquer objeto com este marcador; o backend nunca decide
-- pelo formato da URL se um objeto e publico.
--
-- fallback_*: rastreabilidade de onde o objeto esta de fato quando a B7 falhou — caminho no
-- repositorio, commit imutavel usado na URL do jsDelivr, data da gravacao e hash SHA-256 do
-- conteudo gravado. storage_provider passa a aceitar 'GITHUB' (enum MediaStorageProvider).
alter table media_assets add column if not exists private_content boolean not null default false;
alter table media_assets add column if not exists fallback_path varchar(512) null;
alter table media_assets add column if not exists fallback_commit varchar(64) null;
alter table media_assets add column if not exists fallback_stored_at timestamp null;
alter table media_assets add column if not exists fallback_sha256 varchar(64) null;

create index if not exists idx_media_assets_private_content
  on media_assets (private_content);
