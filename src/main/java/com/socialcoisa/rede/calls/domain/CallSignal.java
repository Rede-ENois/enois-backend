package com.socialcoisa.rede.calls.domain;

import java.time.Instant;

/** Sinal WebRTC persistido por poucos minutos e entregue só ao destinatário. */
public record CallSignal(long id, String callId, String fromUserId, String toUserId, CallSignalKind kind,
		String payload, Instant createdAt) {
}
