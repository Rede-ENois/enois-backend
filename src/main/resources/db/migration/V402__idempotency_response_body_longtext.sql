-- A resposta guardada para o replay da idempotencia e o corpo inteiro do comando, e o blog aceita
-- ate 200.000 caracteres (SafeHtml.MAX_BLOG_HTML). Em `text` (65.535 bytes) o JSON de um post de
-- 98 mil caracteres ocupa ~101 mil bytes e o MariaDB recusa com "Data too long for column
-- 'response_body'" logo depois de a transacao do post passar — o GlobalExceptionHandler traduz
-- para 409 CONFLICT_VALUE_TOO_LARGE e nada fica gravado (#1315). O `text` do V378 garantiu o
-- charset utf8mb4, nao o tamanho; passa a `longtext`, como as outras colunas de conteudo grande
-- (blog_posts.body). O H2 em MODE=MySQL aceita qualquer tamanho em `text`, entao so o MariaDB
-- mostra o defeito.
alter table idempotency_keys modify column response_body longtext
  character set utf8mb4 collate utf8mb4_unicode_ci /*! null */;
