package com.socialcoisa.rede.calls.adapters.in.web;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.calls.application.CallSignalService;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/**
 * Sinalização P2P: oferta, resposta e candidatos ICE entre dois participantes já presentes na
 * sala. O payload é opaco para o servidor, fica guardado por poucos minutos e só é entregue ao
 * destinatário autorizado; o SSE avisa apenas "tem sinal novo".
 */
@RestController
class CallSignalController {

	private final CallSignalService signals;
	private final CurrentUserResolver currentUserResolver;

	CallSignalController(CallSignalService signals, CurrentUserResolver currentUserResolver) {
		this.signals = signals;
		this.currentUserResolver = currentUserResolver;
	}

	@PostMapping("/calls/{callId}/signals")
	CallSignalService.PostedSignal send(@RequestHeader("X-Session-Token") String sessionToken,
			@PathVariable String callId, @RequestBody SignalRequest request) {
		String userId = currentUserResolver.resolve(sessionToken).id().value();
		return signals.send(callId, userId, request == null ? null : request.toUserId(),
			request == null ? null : request.kind(), request == null ? null : request.payload());
	}

	@GetMapping("/calls/{callId}/signals")
	List<CallSignalService.SignalView> inbox(@RequestHeader("X-Session-Token") String sessionToken,
			@PathVariable String callId, @RequestParam(defaultValue = "0") long after) {
		String userId = currentUserResolver.resolve(sessionToken).id().value();
		return signals.inbox(callId, userId, after);
	}

	record SignalRequest(String toUserId, String kind, String payload) {
	}
}
