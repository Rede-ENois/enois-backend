-- Régua contínua de cargos e salários (#1402): cada pessoa com perfil profissional ativo responde
-- uma vez o cargo, a senioridade, o salário e a data de referência, e pode atualizar a resposta a
-- qualquer momento (a linha é a resposta de hoje, não um histórico). O relatório mensal lê daqui.
create table if not exists salary_survey_answers (
  user_id varchar(255) not null,
  role varchar(120) not null,
  level varchar(16) not null,
  salary_mf bigint not null,
  reference_at date not null,
  created_at datetime(6) not null,
  updated_at datetime(6) not null,
  primary key (user_id),
  index idx_salary_survey_role (role),
  index idx_salary_survey_updated (updated_at)
);
