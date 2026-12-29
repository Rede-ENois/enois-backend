package com.socialcoisa.rede.network.adapters.out.persistence;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Permissão temporária de um nó {@code BROWSER} (V413). Cada concessão nova do mesmo escopo nasce
 * com a geração seguinte e supera a anterior; revogação é sempre condicional (só toca linha ainda
 * não revogada), então duas revogações concorrentes não reescrevem o motivo original.
 */
@Entity
@Table(name = "network_browser_permissions")
class BrowserPermissionJpaEntity {

	@Id
	@Column(length = 40)
	private String id;

	@Column(name = "node_id", nullable = false, length = 40)
	private String nodeId;

	@Column(name = "owner_user_id", nullable = false, length = 40)
	private String ownerUserId;

	@Column(nullable = false, length = 32)
	private String scope;

	@Column(name = "permission_generation", nullable = false)
	private long generation;

	@Column(name = "key_thumbprint", nullable = false, length = 64)
	private String keyThumbprint;

	@Column(name = "expires_at", nullable = false)
	private Instant expiresAt;

	@Column(name = "revoked_at")
	private Instant revokedAt;

	@Column(name = "revoked_by", length = 40)
	private String revokedBy;

	@Column(name = "revoked_reason", length = 32)
	private String revokedReason;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	protected BrowserPermissionJpaEntity() {
	}

	BrowserPermissionJpaEntity(String id, String nodeId, String ownerUserId, String scope, long generation,
			String keyThumbprint, Instant expiresAt, Instant revokedAt, String revokedBy, String revokedReason,
			Instant createdAt) {
		this.id = id;
		this.nodeId = nodeId;
		this.ownerUserId = ownerUserId;
		this.scope = scope;
		this.generation = generation;
		this.keyThumbprint = keyThumbprint;
		this.expiresAt = expiresAt;
		this.revokedAt = revokedAt;
		this.revokedBy = revokedBy;
		this.revokedReason = revokedReason;
		this.createdAt = createdAt;
	}

	String id() {
		return id;
	}

	String nodeId() {
		return nodeId;
	}

	String ownerUserId() {
		return ownerUserId;
	}

	String scope() {
		return scope;
	}

	long generation() {
		return generation;
	}

	String keyThumbprint() {
		return keyThumbprint;
	}

	Instant expiresAt() {
		return expiresAt;
	}

	Instant revokedAt() {
		return revokedAt;
	}

	String revokedBy() {
		return revokedBy;
	}

	String revokedReason() {
		return revokedReason;
	}

	Instant createdAt() {
		return createdAt;
	}
}
