package com.socialcoisa.rede.network.application.port.out;

import java.time.Instant;
import java.util.Optional;

/**
 * Desafios assinados e credenciais curtas do nó de navegador.
 *
 * <p>São coisas diferentes das chaves de API de servidor ({@code network_node_keys}): a credencial
 * do navegador é bearer de vida curta, emitida só depois de prova de posse da chave do dispositivo
 * e renovável apenas com nova prova. O banco guarda só o hash da credencial; o desafio é público e
 * de uso único.</p>
 */
public interface BrowserNodeAuthRepository {

	void insertChallenge(ChallengeRecord challenge);

	Optional<ChallengeRecord> findChallenge(String id);

	/** Marca o desafio como usado de forma condicional; 0 = alguém já consumiu (replay). */
	int markChallengeUsed(String id, Instant now);

	void insertCredential(CredentialRecord credential);

	Optional<CredentialRecord> findCredentialByHash(String credentialHash);

	/** Credencial vigente (não revogada e não expirada) do nó, se houver. */
	Optional<CredentialRecord> findActiveByNode(String nodeId, Instant now);

	/** Revoga toda credencial vigente do nó na mesma transação da rotação ou da revogação. */
	int revokeActiveByNode(String nodeId, String actorId, Instant now);

	int revokeById(String credentialId, String actorId, Instant now);

	void touchLastUsed(String credentialId, Instant now);

	record ChallengeRecord(String id, String nonce, String purpose, String nodeId, String keyThumbprint,
			Instant expiresAt, Instant usedAt, Instant createdAt) {

		public boolean used() {
			return usedAt != null;
		}

		public boolean expired(Instant now) {
			return !expiresAt.isAfter(now);
		}
	}

	record CredentialRecord(String id, String nodeId, String credentialHash, String credentialPrefix,
			Instant createdAt, Instant expiresAt, Instant revokedAt, Instant lastUsedAt) {

		public boolean active(Instant now) {
			return revokedAt == null && expiresAt != null && expiresAt.isAfter(now);
		}
	}
}
