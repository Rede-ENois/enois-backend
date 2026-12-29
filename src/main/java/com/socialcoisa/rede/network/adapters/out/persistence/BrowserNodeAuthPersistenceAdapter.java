package com.socialcoisa.rede.network.adapters.out.persistence;

import java.time.Instant;
import java.util.Optional;

import org.springframework.stereotype.Repository;

import com.socialcoisa.rede.network.application.port.out.BrowserNodeAuthRepository;

@Repository
class BrowserNodeAuthPersistenceAdapter implements BrowserNodeAuthRepository {

	private final SpringDataBrowserChallengeJpaRepository challenges;
	private final SpringDataBrowserCredentialJpaRepository credentials;

	BrowserNodeAuthPersistenceAdapter(SpringDataBrowserChallengeJpaRepository challenges,
			SpringDataBrowserCredentialJpaRepository credentials) {
		this.challenges = challenges;
		this.credentials = credentials;
	}

	@Override
	public void insertChallenge(ChallengeRecord challenge) {
		challenges.save(new BrowserChallengeJpaEntity(challenge.id(), challenge.nonce(), challenge.purpose(),
			challenge.nodeId(), challenge.keyThumbprint(), challenge.expiresAt(), challenge.createdAt()));
	}

	@Override
	public Optional<ChallengeRecord> findChallenge(String id) {
		if (id == null || id.isBlank()) {
			return Optional.empty();
		}
		return challenges.findChallenge(id.trim()).map(BrowserNodeAuthPersistenceAdapter::toChallenge);
	}

	@Override
	public int markChallengeUsed(String id, Instant now) {
		return challenges.markUsed(id, now);
	}

	@Override
	public void insertCredential(CredentialRecord credential) {
		credentials.save(new BrowserCredentialJpaEntity(credential.id(), credential.nodeId(),
			credential.credentialHash(), credential.credentialPrefix(), credential.createdAt(),
			credential.expiresAt()));
	}

	@Override
	public Optional<CredentialRecord> findCredentialByHash(String credentialHash) {
		return credentials.findByCredentialHash(credentialHash).map(BrowserNodeAuthPersistenceAdapter::toCredential);
	}

	@Override
	public Optional<CredentialRecord> findActiveByNode(String nodeId, Instant now) {
		return credentials.findActiveByNode(nodeId, now).stream()
			.findFirst()
			.map(BrowserNodeAuthPersistenceAdapter::toCredential);
	}

	@Override
	public int revokeActiveByNode(String nodeId, String actorId, Instant now) {
		return credentials.revokeActiveByNode(nodeId, actorId, now);
	}

	@Override
	public int revokeById(String credentialId, String actorId, Instant now) {
		return credentials.revokeById(credentialId, actorId, now);
	}

	@Override
	public void touchLastUsed(String credentialId, Instant now) {
		credentials.touchLastUsed(credentialId, now);
	}

	private static ChallengeRecord toChallenge(BrowserChallengeJpaEntity entity) {
		return new ChallengeRecord(entity.id(), entity.nonce(), entity.purpose(), entity.nodeId(),
			entity.keyThumbprint(), entity.expiresAt(), entity.usedAt(), entity.createdAt());
	}

	private static CredentialRecord toCredential(BrowserCredentialJpaEntity entity) {
		return new CredentialRecord(entity.id(), entity.nodeId(), entity.credentialHash(),
			entity.credentialPrefix(), entity.createdAt(), entity.expiresAt(), entity.revokedAt(),
			entity.lastUsedAt());
	}
}
