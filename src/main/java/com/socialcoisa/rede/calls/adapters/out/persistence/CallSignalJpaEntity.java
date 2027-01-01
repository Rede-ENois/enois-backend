package com.socialcoisa.rede.calls.adapters.out.persistence;

import java.time.Instant;

import com.socialcoisa.rede.calls.domain.CallSignal;
import com.socialcoisa.rede.calls.domain.CallSignalKind;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "call_signals")
class CallSignalJpaEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "call_id", nullable = false)
	private String callId;

	@Column(name = "from_user_id", nullable = false)
	private String fromUserId;

	@Column(name = "to_user_id", nullable = false)
	private String toUserId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 16)
	private CallSignalKind kind;

	@Column(nullable = false, columnDefinition = "text")
	private String payload;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	protected CallSignalJpaEntity() {
	}

	CallSignalJpaEntity(String callId, String fromUserId, String toUserId, CallSignalKind kind, String payload,
			Instant createdAt) {
		this.callId = callId;
		this.fromUserId = fromUserId;
		this.toUserId = toUserId;
		this.kind = kind;
		this.payload = payload;
		this.createdAt = createdAt;
	}

	CallSignal toDomain() {
		return new CallSignal(id, callId, fromUserId, toUserId, kind, payload, createdAt);
	}
}
