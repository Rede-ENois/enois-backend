package com.socialcoisa.rede.calls.application;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.socialcoisa.rede.calls.application.port.out.CallRepository;
import com.socialcoisa.rede.calls.application.port.out.CallSignalRepository;
import com.socialcoisa.rede.calls.domain.CallParticipantState;
import com.socialcoisa.rede.calls.domain.CallSession;
import com.socialcoisa.rede.calls.domain.CallSignal;
import com.socialcoisa.rede.calls.domain.CallSignalKind;
import com.socialcoisa.rede.shared.sanctions.SanctionGate;
import com.socialcoisa.rede.shared.security.UserRateLimiter;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Sinalização P2P: oferta/resposta/candidatos ICE entre dois participantes já presentes na sala.
 *
 * <p>O backend é só o correio: não interpreta SDP, não guarda histórico e não deixa a mensagem
 * sair do destinatário certo. O payload fica no banco por poucos minutos e nunca é logado; o SSE
 * leva apenas "tem sinal novo para você", e o destinatário busca pelo endpoint autorizado.
 */
@Service
public class CallSignalService {

	private static final int PAGE_LIMIT = 200;

	private final CallRepository calls;
	private final CallSignalRepository signals;
	private final CallAudience audience;
	private final CallMediaSettings media;
	private final UserRateLimiter rateLimiter;
	private final SanctionGate sanctionGate;
	private final ApplicationEventPublisher events;
	private final Clock clock;

	public CallSignalService(CallRepository calls, CallSignalRepository signals, CallAudience audience,
			CallMediaSettings media, UserRateLimiter rateLimiter, SanctionGate sanctionGate,
			ApplicationEventPublisher events, Clock clock) {
		this.calls = calls;
		this.signals = signals;
		this.audience = audience;
		this.media = media;
		this.rateLimiter = rateLimiter;
		this.sanctionGate = sanctionGate;
		this.events = events;
		this.clock = clock;
	}

	@Transactional
	public PostedSignal send(String callId, String fromUserId, String toUserId, String rawKind, String payload) {
		CallSignalKind kind = CallSignalKind.parse(rawKind);
		if (!StringUtils.hasText(toUserId)) {
			throw new ApiException(400, "SIGNAL_RECIPIENT_REQUIRED", "Destinatario do sinal obrigatorio.");
		}
		String recipient = toUserId.trim();
		if (recipient.equals(fromUserId)) {
			throw new ApiException(400, "SIGNAL_SELF", "Nao ha sinal para si mesmo.");
		}
		if (!StringUtils.hasText(payload)) {
			throw new ApiException(400, "SIGNAL_PAYLOAD_REQUIRED", "Payload do sinal obrigatorio.");
		}
		if (payload.getBytes(StandardCharsets.UTF_8).length > CallMediaSettings.SIGNAL_MAX_BYTES) {
			throw new ApiException(413, "SIGNAL_TOO_LARGE",
				"Sinal excede o tamanho maximo permitido (" + CallMediaSettings.SIGNAL_MAX_BYTES + " bytes).");
		}
		sanctionGate.requireNotRestricted(fromUserId);
		rateLimiter.require(fromUserId, UserRateLimiter.CALL_SIGNAL);
		CallSession call = requireCall(callId);
		audience.requireMember(call, fromUserId);
		audience.requireMember(call, recipient);
		if (!call.state().allowsJoin()) {
			throw new ApiException(409, "CALL_NOT_OPEN", "A chamada nao esta aberta para sinais.");
		}
		if (calls.participantState(callId, fromUserId) != CallParticipantState.JOINED
				|| calls.participantState(callId, recipient) != CallParticipantState.JOINED) {
			throw new ApiException(409, "CALL_PARTICIPANT_NOT_IN_ROOM",
				"Os dois lados precisam estar na sala para trocar sinais.");
		}
		Instant now = clock.instant();
		CallSignal signal = signals.create(callId, fromUserId, recipient, kind, payload, now);
		events.publishEvent(new CallSignalPosted(callId, signal.id(), fromUserId, recipient, kind));
		return new PostedSignal(String.valueOf(signal.id()), signal.createdAt());
	}

	@Transactional(readOnly = true)
	public List<SignalView> inbox(String callId, String actorId, long after) {
		CallSession call = requireCall(callId);
		audience.requireMember(call, actorId);
		Instant now = clock.instant();
		Instant cutoff = now.minusSeconds(media.signalTtlSeconds());
		return signals.listForRecipient(callId, actorId, Math.max(0, after), cutoff, PAGE_LIMIT).stream()
			.map(signal -> new SignalView(String.valueOf(signal.id()), signal.fromUserId(), signal.kind().name(),
				signal.payload(), signal.createdAt()))
			.toList();
	}

	/** Remove sinais vencidos; chamado pelo worker de expiração a cada varredura. */
	@Transactional
	public int purgeExpired() {
		return signals.deleteCreatedBefore(clock.instant().minusSeconds(media.signalTtlSeconds()));
	}

	private CallSession requireCall(String callId) {
		return calls.findById(callId)
			.orElseThrow(() -> new ApiException(404, "CALL_NOT_FOUND", "Chamada nao encontrada ou expirada."));
	}

	public record PostedSignal(String id, Instant createdAt) {
	}

	public record SignalView(String id, String fromUserId, String kind, String payload, Instant createdAt) {
	}
}
