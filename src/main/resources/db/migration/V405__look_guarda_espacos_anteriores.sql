-- Vestir um look trocava a capa/cartão/placa/efeito e o desequipar deixava o espaço vazio, sem o
-- que a pessoa tinha antes. Estas colunas guardam o que o look tirou de cada espaço e voltam ao
-- espaço quando o look sai. Ids das peças e o HTML da capa própria; null nas linhas antigas: nunca
-- houve look guardando o espaço. Uma coluna por vez: o H2 dos testes não aceita `if not exists`
-- dentro de um `alter` com várias colunas (e um `alter` é só dois `alter` de qualquer jeito).
alter table users
  add column if not exists look_banner_item varchar(128) null;

alter table users
  add column if not exists look_banner_html longtext null;

alter table users
  add column if not exists look_card_theme varchar(64) null;

alter table users
  add column if not exists look_nameplate varchar(64) null;

alter table users
  add column if not exists look_profile_effect varchar(64) null;
