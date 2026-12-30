-- Énóis Distributed Network, etapa F: sinalização WebRTC entre nós BROWSER pelo Control Plane.
--
-- O Control Plane troca oferta/resposta/ICE entre dois dispositivos autorizados, mas nunca carrega
-- dados de aplicação: a tabela é uma caixa de entrada curta (TTL de segundos) por destinatário. A
-- autorização é a credencial bearer curta dos dois lados mais o status ACTIVE do alvo; a
-- identidade criptográfica de cada lado é conferida no handshake do Data Channel, não aqui.
--
-- Aditiva e idempotente, uma instrução por comando.

create table if not exists network_browser_signals (
  id varchar(40) not null,
  from_node_id varchar(40) not null,
  to_node_id varchar(40) not null,
  session_id varchar(64) not null,
  signal_kind varchar(16) not null,
  payload text not null,
  created_at timestamp(3) not null,
  expires_at timestamp(3) not null,
  primary key (id),
  key idx_network_browser_signals_inbox (to_node_id, created_at),
  key idx_network_browser_signals_session (session_id),
  key idx_network_browser_signals_expires (expires_at)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_uca1400_ai_ci;
