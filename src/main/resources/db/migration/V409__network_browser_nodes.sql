-- Énóis Distributed Network, etapa B: identidade de nós de navegador (BROWSER) e sua política
-- própria, ao lado dos nós de servidor (SERVER) já existentes.
--
-- Por que tipo e não perfil: `NodeProfile` é o que o nó PODE FAZER (entrega, mídia, storage) e
-- alimenta o mapa de autorização de tarefas. `BROWSER` é ONDE o nó roda: oportunístico, sem porta
-- aberta, suspenso quando a aba fecha. Misturar os dois faria o navegador herdar permissões de
-- servidor por acidente; separar mantém o mapa de perfis existente intacto e deixa a política de
-- navegador numa coluna própria. Todo nó anterior à V409 é SERVER.
--
-- A chave do dispositivo é pública (ECDSA P-256, JWK); a privada nasce não exportável no WebCrypto
-- e nunca chega ao Control Plane. O thumbprint RFC 7638 é a identidade estável da chave e a trava
-- contra registrar a mesma chave em dois dispositivos. Limites e consentimentos ficam aqui porque
-- são declarados pelo dono no mesmo ato de registro — e não viram permissão de tarefa.
--
-- Credenciais são bearer curtas (só hash no banco) e desafios são de uso único, com expiração
-- curta. Aditiva e idempotente, uma instrução por comando (a forma composta do MySQL não roda no
-- H2 da suíte).

alter table network_nodes add column if not exists node_kind varchar(16) not null default 'SERVER';

alter table network_nodes add column if not exists device_key_x varchar(64) null;

alter table network_nodes add column if not exists device_key_y varchar(64) null;

alter table network_nodes add column if not exists device_key_thumbprint varchar(64) null;

alter table network_nodes add column if not exists browser_storage_mb int not null default 0;

alter table network_nodes add column if not exists browser_bandwidth_mbps int not null default 0;

alter table network_nodes add column if not exists browser_processing_enabled boolean not null default false;

alter table network_nodes add column if not exists browser_storage_enabled boolean not null default false;

alter table network_nodes add column if not exists browser_capabilities text null;

create unique index if not exists uk_network_nodes_device_key_thumbprint
  on network_nodes (device_key_thumbprint);

create index if not exists idx_network_nodes_kind_status
  on network_nodes (node_kind, status);

create table if not exists network_browser_credentials (
  id varchar(40) not null,
  node_id varchar(40) not null,
  credential_hash varchar(64) not null,
  credential_prefix varchar(16) not null,
  created_at timestamp(3) not null,
  expires_at timestamp(3) not null,
  revoked_at timestamp(3) null,
  revoked_by varchar(40) null,
  last_used_at timestamp(3) null,
  primary key (id),
  unique key uk_network_browser_credentials_hash (credential_hash),
  key idx_network_browser_credentials_node (node_id, revoked_at)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;

create table if not exists network_browser_challenges (
  id varchar(40) not null,
  nonce varchar(128) not null,
  purpose varchar(16) not null,
  node_id varchar(40) null,
  key_thumbprint varchar(64) not null,
  expires_at timestamp(3) not null,
  used_at timestamp(3) null,
  created_at timestamp(3) not null,
  primary key (id),
  unique key uk_network_browser_challenges_nonce (nonce),
  key idx_network_browser_challenges_thumbprint (key_thumbprint, used_at),
  key idx_network_browser_challenges_expires (expires_at)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;
