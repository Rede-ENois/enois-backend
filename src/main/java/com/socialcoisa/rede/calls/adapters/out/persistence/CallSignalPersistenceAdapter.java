package com.socialcoisa.rede.calls.adapters.out.persistence;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.calls.application.port.out.CallSignalRepository;
import com.socialcoisa.rede.calls.domain.CallSignal;
import com.socialcoisa.rede.calls.domain.CallSignalKind;

@Repository
class CallSignalPersistenceAdapter implements CallSignalRepository {

	private final SpringDataCallSignalJpaRepository signals;

	CallSignalPersistenceAdapter(SpringDataCallSignalJpaRepository signals) {
		this.signals = signals;
	}

	@Override
	@Transactional
	public CallSignal create(String callId, String fromUserId, String toUserId, CallSignalKind kind, String payload,
			Instant now) {
		return signals.saveAndFlush(new CallSignalJpaEntity(callId, fromUserId, toUserId, kind, payload, now))
			.toDomain();
	}

	@Override
	public List<CallSignal> listForRecipient(String callId, String toUserId, long afterId, Instant createdAfter,
			int limit) {
		return signals.inbox(callId, toUserId, afterId, createdAfter, PageRequest.ofSize(limit)).stream()
			.map(CallSignalJpaEntity::toDomain)
			.toList();
	}

	@Override
	@Transactional
	public int deleteCreatedBefore(Instant cutoff) {
		return signals.deleteCreatedBefore(cutoff);
	}
}
