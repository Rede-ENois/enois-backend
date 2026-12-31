-- As oito experiências antigas de /experiencias foram descartadas em 2026-12-31 (plano em
-- docs/experiencias-interativas.md): o placar era validado contra metas defasadas e o conjunto
-- não tinha qualidade de jogo. A nova entrega usa o ledger de faíscas para a recompensa diária
-- (ref `experiencias:<jogo>:<dia>:<conta>`) e não precisa mais desta tabela de placar antigo.
--
-- Migração idempotente: em base que nunca aplicou a V424, o drop não falha.
drop table if exists experience_scores;
