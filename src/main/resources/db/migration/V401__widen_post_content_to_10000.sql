-- O PostContentLimits (que o front espelha em src/constants/post-content-limits.ts) passou a aceitar
-- até 10.000 caracteres (TUTORIAL, ARTICLE e PAGE; COMPLAINT/PROJECT/NEWS/QUESTION/BUSINESS 5.000;
-- OPPORTUNITY 3.000; INSIGHT/REVIEW 2.000), mas a coluna parou no V100 em varchar(5000): a validação
-- passaria e o INSERT estouraria com "Data too long for column 'content'" no MariaDB de produção —
-- erro que o H2 em MODE=MySQL não reproduz. A coluna passa a guardar o maior limite anunciado
-- (PostContentLimits.TETO, 10.000); quem manda no teto por tipo continua sendo o PostContentLimits.
alter table posts modify column content varchar(10000) not null;

-- O escopo do freela é o texto do projeto em uma coluna: a mesma medida do post de projeto
-- (10.000), porque é ele que vira o `content` do post auto-publicado. A validação
-- (FREELANCE_FIELD_TOO_LONG) mudou junto; as linhas antigas não são tocadas.
alter table freelances modify column scope varchar(10000) not null;
