-- Énóis Distributed Network, etapa D: permissões temporárias do nó BROWSER.
--
-- Uma capability declarada no registro (webWorker, webCrypto, indexedDb...) NÃO é permissão: é só
-- o que o dispositivo diz saber fazer. Para executar ou armazenar, o dono precisa conceder uma
-- permissão temporária de escopo fechado (TASK_EXECUTE, STORAGE_STORE), com validade curta e
-- geração monotônica por (node_id, scope). Cada concessão nova supera (revoga como SUPERSEDED) a
-- anterior do mesmo escopo, então uma permissão antiga não pode ser reutilizada (rollback).
--
-- Cada operação autorizada por uma permissão gera um uso único identificado por use_nonce; o
-- índice único (permission_id, use_nonce) é a trava atômica contra replay da mesma operação. A
-- permissão em si é um lease curto: vale até expirar ou ser revogada pelo dono, pela remoção do
-- consentimento ou pela revogação do nó.
--
-- Aditiva e idempotente, uma instrução por comando.

create table if not exists network_browser_permissions (
  id varchar(40) not null,
  node_id varchar(40) not null,
  owner_user_id varchar(40) not null,
  scope varchar(32) not null,
  permission_generation bigint not null,
  key_thumbprint varchar(64) not null,
  expires_at timestamp(3) not null,
  revoked_at timestamp(3) null,
  revoked_by varchar(40) null,
  revoked_reason varchar(32) null,
  created_at timestamp(3) not null,
  primary key (id),
  unique key uk_network_browser_permissions_generation (node_id, scope, permission_generation),
  key idx_network_browser_permissions_node_scope (node_id, scope, revoked_at),
  key idx_network_browser_permissions_node_expires (node_id, expires_at)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;

create table if not exists network_browser_permission_uses (
  id varchar(40) not null,
  permission_id varchar(40) not null,
  node_id varchar(40) not null,
  scope varchar(32) not null,
  permission_generation bigint not null,
  use_nonce varchar(128) not null,
  created_at timestamp(3) not null,
  primary key (id),
  unique key uk_network_browser_permission_uses_nonce (permission_id, use_nonce),
  key idx_network_browser_permission_uses_node (node_id, created_at)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;
