-- As consultas da varredura de midia comparam `media_render_jobs.page_keys` (varchar com
-- collation utf8mb4_unicode_ci) com `media_assets.object_key` (collation padrao do banco,
-- utf8mb4_uca1400_ai_ci). No MariaDB 11.8 isso vira "Illegal mix of collations ... for operation
-- 'like'" e a varredura de seguranca de midia nunca roda. Alinha as colunas ao padrao do banco,
-- o mesmo das tabelas novas e de media_assets, para que join e like tenham a mesma collation.
alter table media_render_jobs
  modify column media_id varchar(64) /*! character set utf8mb4 collate utf8mb4_uca1400_ai_ci */ not null;
alter table media_render_jobs
  modify column owner_id varchar(255) /*! character set utf8mb4 collate utf8mb4_uca1400_ai_ci */ not null;
alter table media_render_jobs
  modify column status varchar(20) /*! character set utf8mb4 collate utf8mb4_uca1400_ai_ci */ not null;
alter table media_render_jobs
  modify column page_keys varchar(2000) /*! character set utf8mb4 collate utf8mb4_uca1400_ai_ci */ null;
alter table media_render_jobs
  modify column last_error varchar(300) /*! character set utf8mb4 collate utf8mb4_uca1400_ai_ci */ null;
