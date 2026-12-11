-- Contas existentes permanecem sem o aviso de publicações em comunidades favoritas ate a adesao
-- explicita (#1282).
alter table notification_preferences
  add column favorite_community_posts boolean not null default false;

create index idx_notification_preferences_favorite_community_posts
  on notification_preferences (favorite_community_posts, user_id);