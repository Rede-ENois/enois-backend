package com.socialcoisa.rede.calls.application.port.out;

import java.time.Instant;
import java.util.List;

import com.socialcoisa.rede.calls.domain.CallSignal;
import com.socialcoisa.rede.calls.domain.CallSignalKind;

/** Caixa de entrada curta da sinalização WebRTC (oferta, resposta e candidatos ICE). */
public interface CallSignalRepository {

	CallSignal create(String callId, String fromUserId, String toUserId, CallSignalKind kind, String payload,
			Instant now);

	List<CallSignal> listForRecipient(String callId, String toUserId, long afterId, Instant createdAfter, int limit);

	int deleteCreatedBefore(Instant cutoff);
}
