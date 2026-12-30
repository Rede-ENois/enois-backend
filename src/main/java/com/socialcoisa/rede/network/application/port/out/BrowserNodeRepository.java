package com.socialcoisa.rede.network.application.port.out;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.socialcoisa.rede.network.domain.BrowserNodeRecord;

/**
 * Persistência dos detalhes que só existem para nós {@code BROWSER}. O estado e o dono continuam
 * em {@code network_nodes} — esta porta lê e escreve na mesma linha, sem tabela paralela de nós.
 */
public interface BrowserNodeRepository {

	Optional<BrowserNodeRecord> findByNodeId(String nodeId);

	/** Usado para recusar registro de chave já conhecida (inclusive de nó revogado). */
	Optional<BrowserNodeRecord> findByThumbprint(String keyThumbprint);

	List<BrowserNodeRecord> listByOwner(String ownerUserId, int limit);

	/**
	 * Dispositivos {@code BROWSER} ativos e com heartbeat depois do corte, mais recentes primeiro:
	 * os pares que podem ser descobertos e sinalizados agora.
	 */
	List<BrowserNodeRecord> listAvailableBrowsers(Instant seenAfter, int limit);

	void create(BrowserNodeRecord record, Instant now);

	/** Heartbeat do navegador: versão do runtime e último contato, nada de permissão. */
	void touchHeartbeat(String nodeId, String runtimeVersion, Instant now);

	/** Ajuste dos limites declarados pelo dono; nunca altera perfil nem chave. */
	void updateLimits(String nodeId, int storageMb, int bandwidthMbps, boolean processingEnabled,
			boolean storageEnabled, Instant now);

	/** Revogação terminal do dispositivo de navegador (status REVOKED). */
	void revoke(String nodeId, String actorId, Instant now);
}
