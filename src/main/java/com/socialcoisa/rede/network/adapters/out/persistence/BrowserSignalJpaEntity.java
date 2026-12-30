package com.socialcoisa.rede.network.adapters.out.persistence;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Linha da caixa de sinalização WebRTC (V417): oferta, resposta ou candidato ICE com vida curta.
 */
@Entity
@Table(name = "network_browser_signals")
class BrowserSignalJpaEntity {

	@Id
	@Column(length = 40)
	private String id;

	@Column(name = "from_node_id", nullable = false, length = 40)
	private String fromNodeId;

	@Column(name = "to_node_id", nullable = false, length = 40)
	private String toNodeId;

	@Column(name = "session_id", nullable = false, length = 64)
	private String sessionId;

	@Column(name = "signal_kind", nullable = false, length = 16)
	private String signalKind;

	@Column(nullable = false, columnDefinition = "text")
	private String payload;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "expires_at", nullable = false)
	private Instant expiresAt;

	protected BrowserSignalJpaEntity() {
	}

	BrowserSignalJpaEntity(String id, String fromNodeId, String toNodeId, String sessionId, String signalKind,
			String payload, Instant createdAt, Instant expiresAt) {
		this.id = id;
		this.fromNodeId = fromNodeId;
		this.toNodeId = toNodeId;
		this.sessionId = sessionId;
		this.signalKind = signalKind;
		this.payload = payload;
		this.createdAt = createdAt;
		this.expiresAt = expiresAt;
	}

	String id() {
		return id;
	}

	String fromNodeId() {
		return fromNodeId;
	}

	String toNodeId() {
		return toNodeId;
	}

	String sessionId() {
		return sessionId;
	}

	String signalKind() {
		return signalKind;
	}

	String payload() {
		return payload;
	}

	Instant createdAt() {
		return createdAt;
	}

	Instant expiresAt() {
		return expiresAt;
	}
}
