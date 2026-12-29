package com.socialcoisa.rede.network.adapters.out.persistence;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Uso único de uma permissão de nó {@code BROWSER} (V412): uma operação autorizada, identificada
 * pelo nonce que o dispositivo enviou. O índice único {@code (permission_id, use_nonce)} é a trava
 * atômica contra replay — a mesma operação nunca vira duas autorizações.
 */
@Entity
@Table(name = "network_browser_permission_uses")
class BrowserPermissionUseJpaEntity {

	@Id
	@Column(length = 40)
	private String id;

	@Column(name = "permission_id", nullable = false, length = 40)
	private String permissionId;

	@Column(name = "node_id", nullable = false, length = 40)
	private String nodeId;

	@Column(nullable = false, length = 32)
	private String scope;

	@Column(name = "permission_generation", nullable = false)
	private long generation;

	@Column(name = "use_nonce", nullable = false, length = 128)
	private String useNonce;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	protected BrowserPermissionUseJpaEntity() {
	}

	BrowserPermissionUseJpaEntity(String id, String permissionId, String nodeId, String scope, long generation,
			String useNonce, Instant createdAt) {
		this.id = id;
		this.permissionId = permissionId;
		this.nodeId = nodeId;
		this.scope = scope;
		this.generation = generation;
		this.useNonce = useNonce;
		this.createdAt = createdAt;
	}
}
