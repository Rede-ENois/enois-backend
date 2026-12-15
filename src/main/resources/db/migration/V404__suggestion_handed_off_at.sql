-- Aprovação pela tela (approve-prefilled): o moderador leva o texto do suporte ao formulário de
-- issue do repositório privado com o próprio login, então a sugestão fica PUBLISHED sem link de
-- issue. handed_off_at grava quando isso aconteceu, para a UI não prometer um link que nunca vai
-- existir. Fica null na publicação pela API e nas linhas antigas (nenhuma foi entregue pela tela).
alter table suggestions
  add column if not exists handed_off_at timestamp null;
