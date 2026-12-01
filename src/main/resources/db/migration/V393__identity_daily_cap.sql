-- Teto DIÁRIO de verificações de identidade liberadas.
--
-- POR QUE EXISTE: o teto mensal (rede.identity.didit.monthly-verification-limit) e o de gasto
-- param a cobrança no agregado, mas não impedem uma rajada — uma rodada de 100 usuários num dia
-- consome metade da capacidade do mês de uma vez. O limite diário existe para a liberação andar em
-- dose diária, do mais confiável para o menos confiável, e o gasto não surpreender.
--
-- Aditiva: coluna nova com default, nada é alterado nas linhas existentes. O default 30 é o valor
-- combinado com a dona do projeto (30 usuários por dia).
alter table didit_release_settings
  add column if not exists daily_limit int not null default 30;
