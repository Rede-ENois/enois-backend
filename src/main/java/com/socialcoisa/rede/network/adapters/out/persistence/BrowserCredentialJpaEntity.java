package com.socialcoisa.rede.network.adapters.out.persistence;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Credencial bearer curta de um nó {@code BROWSER} (V409). Só o hash SHA-256 fica no banco: o
 * token em claro existe uma vez, na resposta que o dispositivo guarda. A validade é curta e a
 * renovação exige prova de posse da chave do dispositivo, não a credencial anterior sozinha.
 */
@Entity
@Table(name = "network_browser_credentials")
class BrowserCredentialJpaEntity {

	@Id
	@Column(length = 40)
	private String id;

	@Column(name = "node_id", nullable = false, length = 40)
	private String nodeId;

	@Column(name = "credential_hash", nullable = false, length = 64)
	private String credentialHash;

	@Column(name = "credential_prefix", nullable = false, length = 16)
	private String credentialPrefix;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "expires_at", nullable = false)
	private Instant expiresAt;

	@Column(name = "revoked_at")
	private Instant revokedAt;

	@Column(name = "revoked_by", length = 40)
	private String revokedBy;

	@Column(name = "last_used_at")
	private Instant lastUsedAt;

	protected BrowserCredentialJpaEntity() {
	}

	BrowserCredentialJpaEntity(String id, String nodeId, String credentialHash, String credentialPrefix,
			Instant createdAt, Instant expiresAt) {
		this.id = id;
		this.nodeId = nodeId;
		this.credentialHash = credentialHash;
		this.credentialPrefix = credentialPrefix;
		this.createdAt = createdAt;
		this.expiresAt = expiresAt;
	}

	String id() {
		return id;
	}

	String nodeId() {
		return nodeId;
	}

	String credentialHash() {
		return credentialHash;
	}

	String credentialPrefix() {
		return credentialPrefix;
	}

	Instant createdAt() {
		return createdAt;
	}

	Instant expiresAt() {
		return expiresAt;
	}

	Instant revokedAt() {
		return revokedAt;
	}

	Instant lastUsedAt() {
		return lastUsedAt;
	}
}
