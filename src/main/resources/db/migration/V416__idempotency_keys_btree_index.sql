-- O índice único de idempotency_keys precisa ser BTREE para ser usado nas buscas de replay.
--
-- uk_idempotency_key_scope nasceu com quatro varchar(255) em utf8mb4: 4 x 255 x 4 = 4080 bytes,
-- acima do limite de 3072 bytes de uma chave BTREE do InnoDB. O MariaDB 11.8 criou a restrição
-- como índice HASH, que continua garantindo unicidade mas não é usado nas buscas por igualdade
-- (EXPLAIN type=ALL em 416 mil linhas, 1,8s por comando; flagrado pelo slow query log de
-- produção em 2026-12-29).
--
-- Encurtar user_id para 128 (maior valor real: 72) e method para 64 (maior real: 6) leva a chave
-- a 128*4 + 64*4 + 255*4 + 255*4 = 2808 bytes, abaixo dos 3072, e o índice recriado vira BTREE.
-- route e idempotency_key continuam varchar(255) porque existem linhas reais nesse tamanho.
--
-- A restrição nova entra antes de a antiga sair: a unicidade nunca fica desprotegida, ainda que
-- por um instante, enquanto outra instância da aplicação ainda aceita requisições.
alter table idempotency_keys modify column user_id varchar(128) not null;

alter table idempotency_keys modify column method varchar(64) not null;

alter table idempotency_keys
  add constraint uk_idempotency_key_scope_btree unique (user_id, method, route, idempotency_key);

alter table idempotency_keys drop index if exists uk_idempotency_key_scope;
