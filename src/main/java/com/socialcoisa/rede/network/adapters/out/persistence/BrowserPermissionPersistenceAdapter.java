package com.socialcoisa.rede.network.adapters.out.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

import com.socialcoisa.rede.network.application.port.out.BrowserPermissionRepository;
import com.socialcoisa.rede.network.domain.BrowserPermissionRecord;

@Repository
class BrowserPermissionPersistenceAdapter implements BrowserPermissionRepository {

	private final SpringDataBrowserPermissionJpaRepository permissions;
	private final SpringDataBrowserPermissionUseJpaRepository uses;

	BrowserPermissionPersistenceAdapter(SpringDataBrowserPermissionJpaRepository permissions,
			SpringDataBrowserPermissionUseJpaRepository uses) {
		this.permissions = permissions;
		this.uses = uses;
	}

	@Override
	public void insert(BrowserPermissionRecord permission) {
		permissions.saveAndFlush(new BrowserPermissionJpaEntity(permission.id(), permission.nodeId(),
			permission.ownerUserId(), permission.scope(), permission.generation(), permission.keyThumbprint(),
			permission.expiresAt(), permission.revokedAt(), permission.revokedBy(), permission.revokedReason(),
			permission.createdAt()));
	}

	@Override
	public Optional<BrowserPermissionRecord> findById(String id) {
		if (id == null || id.isBlank()) {
			return Optional.empty();
		}
		return permissions.findById(id.trim()).map(BrowserPermissionPersistenceAdapter::toRecord);
	}

	@Override
	public long maxGeneration(String nodeId, String scope) {
		return permissions.maxGeneration(nodeId, scope);
	}

	@Override
	public List<BrowserPermissionRecord> listByNode(String nodeId, int limit) {
		return permissions.listByNode(nodeId, PageRequest.ofSize(limit)).stream()
			.map(BrowserPermissionPersistenceAdapter::toRecord)
			.toList();
	}

	@Override
	public List<BrowserPermissionRecord> listActiveByNode(String nodeId, Instant now) {
		return permissions.listActiveByNode(nodeId, now).stream()
			.map(BrowserPermissionPersistenceAdapter::toRecord)
			.toList();
	}

	@Override
	public int revokeAllByScope(String nodeId, String scope, String actorId, String reason, Instant now) {
		return permissions.revokeAllByScope(nodeId, scope, actorId, reason, now);
	}

	@Override
	public int revokeAllByNode(String nodeId, String actorId, String reason, Instant now) {
		return permissions.revokeAllByNode(nodeId, actorId, reason, now);
	}

	@Override
	public int revokeById(String id, String actorId, String reason, Instant now) {
		return permissions.revokeById(id, actorId, reason, now);
	}

	@Override
	public void insertUse(UseRecord use) {
		// saveAndFlush para a violação do índice único aparecer AQUI, dentro do serviço, e virar
		// BROWSER_PERMISSION_REPLAY em vez de 500 na tradução da exceção no fim da transação.
		uses.saveAndFlush(new BrowserPermissionUseJpaEntity(use.id(), use.permissionId(), use.nodeId(), use.scope(),
			use.generation(), use.useNonce(), use.createdAt()));
	}

	private static BrowserPermissionRecord toRecord(BrowserPermissionJpaEntity entity) {
		return new BrowserPermissionRecord(entity.id(), entity.nodeId(), entity.ownerUserId(), entity.scope(),
			entity.generation(), entity.keyThumbprint(), entity.expiresAt(), entity.revokedAt(), entity.revokedBy(),
			entity.revokedReason(), entity.createdAt());
	}
}
