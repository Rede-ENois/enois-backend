package com.socialcoisa.rede.calls.application;

import com.socialcoisa.rede.calls.domain.CallSignalKind;

/** Aviso de sinal novo: leva só ids e tipo, nunca o payload SDP/ICE. */
public record CallSignalPosted(String callId, long signalId, String fromUserId, String toUserId,
		CallSignalKind kind) {
}
