package com.socialcoisa.rede.network.adapters.in.web;

import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.network.application.BrowserSignalingService;
import com.socialcoisa.rede.network.application.port.out.BrowserSignalRepository;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Portas de sinalização WebRTC entre dispositivos {@code BROWSER} (etapa F).
 *
 * <p>Todas usam a credencial bearer curta do dispositivo, sem sessão de navegador — o runtime P2P
 * pode estar sem a aba da conta restaurada. A autorização é conferida no
 * {@link BrowserSignalingService}; a escrita é abençoada no interceptor só para as rotas
 * explícitas. O Control Plane troca oferta/resposta/ICE, nunca dado de aplicação.</p>
 */
@RestController
@RequestMapping("/network/browser-nodes")
class BrowserSignalingController {

	private final BrowserSignalingService signaling;

	BrowserSignalingController(BrowserSignalingService signaling) {
		this.signaling = signaling;
	}

	record SendSignalRequest(String toNodeId, String sessionId, String kind, String payload) {
	}

	record PeerResponse(String nodeId, String displayName, Map<String, String> publicKey, String keyThumbprint,
			Map<String, Boolean> capabilities, String runtimeVersion, String lastSeenAt) {

		static PeerResponse of(BrowserSignalingService.PeerView peer) {
			return new PeerResponse(peer.nodeId(), peer.displayName(), peer.publicKey(), peer.keyThumbprint(),
				peer.capabilities(), peer.runtimeVersion(), iso(peer.lastSeenAt()));
		}
	}

	record SignalResponse(String id, String fromNodeId, String toNodeId, String sessionId, String kind,
			String payload, String createdAt, String expiresAt) {

		static SignalResponse of(BrowserSignalRepository.SignalRecord signal) {
			return new SignalResponse(signal.id(), signal.fromNodeId(), signal.toNodeId(), signal.sessionId(),
				signal.kind(), signal.payload(), iso(signal.createdAt()), iso(signal.expiresAt()));
		}
	}

	@GetMapping("/me/peers")
	List<PeerResponse> peers(@RequestHeader(value = "Authorization", required = false) String authorization) {
		return signaling.listPeers(bearerToken(authorization)).stream().map(PeerResponse::of).toList();
	}

	@GetMapping("/me/peers/{id}")
	PeerResponse peer(@RequestHeader(value = "Authorization", required = false) String authorization,
			@PathVariable String id) {
		return PeerResponse.of(signaling.getPeer(bearerToken(authorization), id));
	}

	@PostMapping("/me/signals")
	SignalResponse send(@RequestHeader(value = "Authorization", required = false) String authorization,
			@RequestBody(required = false) SendSignalRequest request) {
		if (request == null) {
			throw new ApiException(400, "BROWSER_SIGNAL_INVALID", "Corpo do sinal ausente.");
		}
		return SignalResponse.of(signaling.sendSignal(bearerToken(authorization), request.toNodeId(),
			request.sessionId(), request.kind(), request.payload()));
	}

	@GetMapping("/me/signals")
	List<SignalResponse> poll(@RequestHeader(value = "Authorization", required = false) String authorization,
			@RequestParam(value = "sessionId", required = false) String sessionId) {
		return signaling.pollSignals(bearerToken(authorization), sessionId).stream().map(SignalResponse::of).toList();
	}

	@DeleteMapping("/me/signals/{id}")
	ResponseEntity<Void> ack(@RequestHeader(value = "Authorization", required = false) String authorization,
			@PathVariable String id) {
		signaling.ackSignal(bearerToken(authorization), id);
		return ResponseEntity.noContent().build();
	}

	private static String bearerToken(String authorization) {
		if (authorization == null) {
			return null;
		}
		String trimmed = authorization.trim();
		if (trimmed.length() < 7 || !trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
			return null;
		}
		String token = trimmed.substring(7).trim();
		return token.isEmpty() ? null : token;
	}

	private static String iso(java.time.Instant instant) {
		return instant == null ? null : instant.toString();
	}
}
