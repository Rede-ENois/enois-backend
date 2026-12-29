package com.socialcoisa.rede.network.application.port.out;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.socialcoisa.rede.network.domain.BrowserPermissionRecord;

/**
 * Permissões temporárias e usos únicos dos nós {@code BROWSER} (V413).
 *
 * <p>As escritas de revogação são condicionais para não tocar permissões já encerradas; o uso é
 * inserido com índice único {@code (permission_id, use_nonce)} — duas requisições com o mesmo
 * nonce nunca viram duas autorizações.</p>
 */
public interface BrowserPermissionRepository {

	void insert(BrowserPermissionRecord permission);

	Optional<BrowserPermissionRecord> findById(String id);

	/** Maior geração já emitida para o par; 0 quando ainda não existe permissão. */
	long maxGeneration(String nodeId, String scope);

	List<BrowserPermissionRecord> listByNode(String nodeId, int limit);

	List<BrowserPermissionRecord> listActiveByNode(String nodeId, Instant now);

	/** Encerra permissões ainda não revogadas do escopo (inclusive as já expiradas). */
	int revokeAllByScope(String nodeId, String scope, String actorId, String reason, Instant now);

	int revokeAllByNode(String nodeId, String actorId, String reason, Instant now);

	int revokeById(String id, String actorId, String reason, Instant now);

	/** Insere o uso único; violação do índice único é replay e vira exceção de integridade. */
	void insertUse(UseRecord use);

	record UseRecord(String id, String permissionId, String nodeId, String scope, long generation, String useNonce,
			Instant createdAt) {
	}
}
