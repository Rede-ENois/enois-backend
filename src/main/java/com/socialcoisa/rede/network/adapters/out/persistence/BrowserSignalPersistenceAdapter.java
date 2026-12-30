package com.socialcoisa.rede.network.adapters.out.persistence;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

import com.socialcoisa.rede.network.application.port.out.BrowserSignalRepository;

@Repository
class BrowserSignalPersistenceAdapter implements BrowserSignalRepository {

	private final SpringDataBrowserSignalJpaRepository signals;

	BrowserSignalPersistenceAdapter(SpringDataBrowserSignalJpaRepository signals) {
		this.signals = signals;
	}

	@Override
	public void insert(SignalRecord signal) {
		signals.saveAndFlush(new BrowserSignalJpaEntity(signal.id(), signal.fromNodeId(), signal.toNodeId(),
			signal.sessionId(), signal.kind(), signal.payload(), signal.createdAt(), signal.expiresAt()));
	}

	@Override
	public List<SignalRecord> listPending(String toNodeId, String sessionId, Instant now, int limit) {
		PageRequest page = PageRequest.ofSize(limit);
		List<BrowserSignalJpaEntity> rows = sessionId == null
			? signals.listPending(toNodeId, now, page)
			: signals.listPendingBySession(toNodeId, sessionId, now, page);
		return rows.stream().map(BrowserSignalPersistenceAdapter::toRecord).toList();
	}

	@Override
	public long countPending(String toNodeId, Instant now) {
		return signals.countPending(toNodeId, now);
	}

	@Override
	public int deleteForTarget(String id, String toNodeId) {
		return signals.deleteForTarget(id, toNodeId);
	}

	@Override
	public int deleteExpired(Instant now) {
		return signals.deleteExpired(now);
	}

	private static SignalRecord toRecord(BrowserSignalJpaEntity entity) {
		return new SignalRecord(entity.id(), entity.fromNodeId(), entity.toNodeId(), entity.sessionId(),
			entity.signalKind(), entity.payload(), entity.createdAt(), entity.expiresAt());
	}
}
