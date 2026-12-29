package com.socialcoisa.rede.network.adapters.out.persistence;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Desafio de uso único para provar posse da chave do dispositivo (V409). O nonce e o propósito
 * entram no payload assinado; consumir é um UPDATE condicional, então duas requisições com a
 * mesma assinatura nunca viram duas operações.
 */
@Entity
@Table(name = "network_browser_challenges")
class BrowserChallengeJpaEntity {

	@Id
	@Column(length = 40)
	private String id;

	@Column(nullable = false, length = 128)
	private String nonce;

	@Column(nullable = false, length = 16)
	private String purpose;

	@Column(name = "node_id", length = 40)
	private String nodeId;

	@Column(name = "key_thumbprint", nullable = false, length = 64)
	private String keyThumbprint;

	@Column(name = "expires_at", nullable = false)
	private Instant expiresAt;

	@Column(name = "used_at")
	private Instant usedAt;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	protected BrowserChallengeJpaEntity() {
	}

	BrowserChallengeJpaEntity(String id, String nonce, String purpose, String nodeId, String keyThumbprint,
			Instant expiresAt, Instant createdAt) {
		this.id = id;
		this.nonce = nonce;
		this.purpose = purpose;
		this.nodeId = nodeId;
		this.keyThumbprint = keyThumbprint;
		this.expiresAt = expiresAt;
		this.createdAt = createdAt;
	}

	String id() {
		return id;
	}

	String nonce() {
		return nonce;
	}

	String purpose() {
		return purpose;
	}

	String nodeId() {
		return nodeId;
	}

	String keyThumbprint() {
		return keyThumbprint;
	}

	Instant expiresAt() {
		return expiresAt;
	}

	Instant usedAt() {
		return usedAt;
	}

	Instant createdAt() {
		return createdAt;
	}
}
