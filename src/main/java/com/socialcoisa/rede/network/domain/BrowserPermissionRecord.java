package com.socialcoisa.rede.network.domain;

import java.time.Instant;

/**
 * Permissão temporária de um nó {@code BROWSER} (V412).
 *
 * <p>{@code generation} é monotônica por {@code (nodeId, scope)}: cada nova concessão nasce com a
 * geração seguinte e supera a anterior. O dispositivo guarda a maior geração vista e recusa
 * qualquer geração menor (rollback); o servidor também recusa consumo de geração antiga.</p>
 */
public record BrowserPermissionRecord(String id, String nodeId, String ownerUserId, String scope, long generation,
		String keyThumbprint, Instant expiresAt, Instant revokedAt, String revokedBy, String revokedReason,
		Instant createdAt) {

	public boolean revoked() {
		return revokedAt != null;
	}

	public boolean expired(Instant now) {
		return expiresAt == null || !expiresAt.isAfter(now);
	}

	public String status(Instant now) {
		if (revokedAt != null) {
			return "SUPERSEDED".equals(revokedReason) ? "SUPERSEDED" : "REVOKED";
		}
		if (expired(now)) {
			return "EXPIRED";
		}
		return "ACTIVE";
	}
}
