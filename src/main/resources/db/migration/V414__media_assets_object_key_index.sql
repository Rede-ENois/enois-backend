-- O proxy publico /storage procura o asset por object_key para saber se o objeto mora no
-- fallback GitHub. Sem indice, cada leitura de imagem (inclusive as que saem do cache em
-- memoria) varria media_assets inteira; com 13 mil+ linhas isso aparecia no Handler_read_rnd_next
-- e pesava na rota que o front usa para carregar qualquer midia.
create index idx_media_assets_object_key on media_assets (object_key);
