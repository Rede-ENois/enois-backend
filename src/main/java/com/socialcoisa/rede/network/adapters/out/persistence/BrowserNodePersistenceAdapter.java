package com.socialcoisa.rede.network.adapters.out.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

import com.socialcoisa.rede.network.application.port.out.BrowserNodeRepository;
import com.socialcoisa.rede.network.domain.BrowserNodeRecord;
import com.socialcoisa.rede.network.domain.NodeKind;
import com.socialcoisa.rede.network.domain.NodeStatus;

@Repository
class BrowserNodePersistenceAdapter implements BrowserNodeRepository {

	private final SpringDataNetworkNodeJpaRepository repository;

	BrowserNodePersistenceAdapter(SpringDataNetworkNodeJpaRepository repository) {
		this.repository = repository;
	}

	@Override
	public Optional<BrowserNodeRecord> findByNodeId(String nodeId) {
		return repository.findBrowserById(nodeId).map(BrowserNodePersistenceAdapter::toRecord);
	}

	@Override
	public Optional<BrowserNodeRecord> findByThumbprint(String keyThumbprint) {
		return repository.findByDeviceKeyThumbprint(keyThumbprint)
			.filter(entity -> NodeKind.BROWSER.name().equals(entity.nodeKind()))
			.map(BrowserNodePersistenceAdapter::toRecord);
	}

	@Override
	public List<BrowserNodeRecord> listByOwner(String ownerUserId, int limit) {
		return repository.listByOwnerAndKind(ownerUserId, NodeKind.BROWSER.name(), PageRequest.ofSize(limit))
			.stream()
			.map(BrowserNodePersistenceAdapter::toRecord)
			.toList();
	}

	@Override
	public List<BrowserNodeRecord> listAvailableBrowsers(Instant seenAfter, int limit) {
		return repository.listAvailableBrowsers(seenAfter, PageRequest.ofSize(limit))
			.stream()
			.map(BrowserNodePersistenceAdapter::toRecord)
			.toList();
	}

	@Override
	public void create(BrowserNodeRecord record, Instant now) {
		repository.saveAndFlush(new NetworkNodeJpaEntity(record.nodeId(), record.displayName(), record.ownerUserId(),
			NodeStatus.ACTIVE.name(), "", null, null, now, NodeKind.BROWSER.name(), record.publicKeyX(),
			record.publicKeyY(), record.keyThumbprint(), record.storageMb(), record.bandwidthMbps(),
			record.processingEnabled(), record.storageEnabled(), record.capabilitiesJson()));
	}

	@Override
	public void touchHeartbeat(String nodeId, String runtimeVersion, Instant now) {
		repository.touchBrowserHeartbeat(nodeId, runtimeVersion, now);
	}

	@Override
	public void updateLimits(String nodeId, int storageMb, int bandwidthMbps, boolean processingEnabled,
			boolean storageEnabled, Instant now) {
		repository.updateBrowserLimits(nodeId, storageMb, bandwidthMbps, processingEnabled, storageEnabled);
	}

	@Override
	public void revoke(String nodeId, String actorId, Instant now) {
		repository.revoke(nodeId, NodeStatus.REVOKED.name(), now);
	}

	private static BrowserNodeRecord toRecord(NetworkNodeJpaEntity entity) {
		return new BrowserNodeRecord(entity.id(), entity.ownerUserId(), entity.displayName(),
			NodeStatus.valueOf(entity.status()), entity.deviceKeyX(), entity.deviceKeyY(),
			entity.deviceKeyThumbprint(), entity.browserStorageMb(), entity.browserBandwidthMbps(),
			entity.browserProcessingEnabled(), entity.browserStorageEnabled(), entity.browserCapabilities(),
			entity.runtimeVersion(), entity.lastSeenAt(), entity.createdAt());
	}
}
