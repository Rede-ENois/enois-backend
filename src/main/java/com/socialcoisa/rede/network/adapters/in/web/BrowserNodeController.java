package com.socialcoisa.rede.network.adapters.in.web;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.network.application.BrowserNodeService;
import com.socialcoisa.rede.network.domain.BrowserNodeLimits;
import com.socialcoisa.rede.network.domain.BrowserNodeRecord;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/**
 * Identidade e ciclo de vida de dispositivos {@code BROWSER}.
 *
 * <p>Três portas públicas (sem sessão de navegador) existem porque o runtime do dispositivo pode
 * estar sem sessão restaurada: desafio, renovação de credencial (autenticada pela assinatura da
 * chave do dispositivo) e heartbeat (autenticado pela credencial bearer curta). As portas de
 * registro, listagem, limites e revogação falam em nome do dono e exigem sessão — o interceptor de
 * escrita do backend garante que nenhuma delas nasce aberta por esquecimento.</p>
 *
 * <p>A resposta do registro e da renovação é o único lugar em que a credencial em claro aparece.
 * O banco guarda só o hash; o dispositivo guarda o token localmente e troca por outro antes de
 * expirar, sempre provando posse da chave privada.</p>
 */
@RestController
@RequestMapping("/network/browser-nodes")
class BrowserNodeController {

	private final BrowserNodeService browserNodes;
	private final CurrentUserResolver currentUserResolver;
	private final Clock clock;

	BrowserNodeController(BrowserNodeService browserNodes, CurrentUserResolver currentUserResolver,
			Clock clock) {
		this.browserNodes = browserNodes;
		this.currentUserResolver = currentUserResolver;
		this.clock = clock;
	}

	record ChallengeRequest(String purpose, Map<String, Object> publicKey, String nodeId) {
	}

	record ChallengeResponse(String challengeId, String purpose, String nonce, String nodeId,
			String keyThumbprint, String expiresAt, String payload) {

		static ChallengeResponse of(BrowserNodeService.ChallengeIssued issued) {
			return new ChallengeResponse(issued.challengeId(), issued.purpose(), issued.nonce(), issued.nodeId(),
				issued.keyThumbprint(), issued.expiresAt(), issued.payload());
		}
	}

	record LimitsPayload(Integer storageMb, Integer bandwidthMbps, Boolean processingEnabled,
			Boolean storageEnabled) {
	}

	record RegisterRequest(String displayName, Map<String, Object> publicKey, String challengeId,
			String signature, String runtimeVersion, LimitsPayload limits, Map<String, Boolean> capabilities) {
	}

	record CredentialResponse(String token, String prefix, String expiresAt) {

		static CredentialResponse of(BrowserNodeService.IssuedCredential credential) {
			return new CredentialResponse(credential.token(), credential.prefix(), credential.expiresAt());
		}
	}

	record LimitsResponse(int storageMb, int bandwidthMbps, boolean processingEnabled, boolean storageEnabled) {

		static LimitsResponse of(BrowserNodeRecord node) {
			return new LimitsResponse(node.storageMb(), node.bandwidthMbps(), node.processingEnabled(),
				node.storageEnabled());
		}
	}

	record RegisterResponse(String nodeId, String status, String keyThumbprint, Map<String, String> publicKey,
			CredentialResponse credential, LimitsResponse limits, Map<String, Boolean> capabilities,
			String createdAt) {
	}

	record RenewRequest(String nodeId, Map<String, Object> publicKey, String challengeId, String signature) {
	}

	record HeartbeatRequest(String runtimeVersion) {
	}

	record HeartbeatResponse(String nodeId, String status, String serverTime, LimitsResponse limits,
			Map<String, Boolean> capabilities, String runtimeVersion, String lastSeenAt) {
	}

	record LimitsPatch(Integer storageMb, Integer bandwidthMbps, Boolean processingEnabled,
			Boolean storageEnabled) {
	}

	record BrowserNodeView(String id, String displayName, String status, String keyThumbprint, LimitsResponse limits,
			Map<String, Boolean> capabilities, String runtimeVersion, String lastSeenAt, String createdAt,
			String credentialExpiresAt) {
	}

	@PostMapping("/challenge")
	ChallengeResponse challenge(@RequestBody(required = false) ChallengeRequest request) {
		if (request == null) {
			throw new ApiException(400, "BROWSER_CHALLENGE_INVALID", "Corpo do desafio ausente.");
		}
		return ChallengeResponse.of(
			browserNodes.createChallenge(request.purpose(), request.publicKey(), request.nodeId()));
	}

	@PostMapping
	RegisterResponse register(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestBody(required = false) RegisterRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		if (request == null) {
			throw new ApiException(400, "BROWSER_REGISTRATION_INVALID", "Corpo do registro ausente.");
		}
		BrowserNodeLimits limits = limitsOrNull(request.limits());
		BrowserNodeService.Registration registration = browserNodes.register(user.id().value(),
			new BrowserNodeService.RegisterCommand(request.displayName(), request.publicKey(),
				request.challengeId(), request.signature(), request.runtimeVersion(), limits,
				request.capabilities()));
		return new RegisterResponse(registration.nodeId(), registration.status(), registration.keyThumbprint(),
			registration.publicKey(), CredentialResponse.of(registration.credential()),
			new LimitsResponse(registration.limits().storageMb(), registration.limits().bandwidthMbps(),
				registration.limits().processingEnabled(), registration.limits().storageEnabled()),
			registration.capabilities(), registration.createdAt());
	}

	@PostMapping("/me/credential")
	CredentialResponse renew(@RequestBody(required = false) RenewRequest request) {
		if (request == null) {
			throw new ApiException(400, "BROWSER_RENEW_INVALID", "Corpo da renovacao ausente.");
		}
		return CredentialResponse.of(browserNodes.renew(request.nodeId(), request.publicKey(),
			request.challengeId(), request.signature()));
	}

	@PostMapping("/me/heartbeat")
	HeartbeatResponse heartbeat(@RequestHeader(value = "Authorization", required = false) String authorization,
			@RequestBody(required = false) HeartbeatRequest request) {
		BrowserNodeRecord node = browserNodes.heartbeat(bearerToken(authorization),
			request == null ? null : request.runtimeVersion());
		return new HeartbeatResponse(node.nodeId(), node.status().name(),
			clock.instant().toString(),
			LimitsResponse.of(node), browserNodes.capabilitiesOf(node), node.runtimeVersion(),
			iso(node.lastSeenAt()));
	}

	@GetMapping
	List<BrowserNodeView> list(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return browserNodes.listOwned(user.id().value()).stream().map(this::view).toList();
	}

	@GetMapping("/{id}")
	BrowserNodeView byId(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return view(browserNodes.getOwned(user.id().value(), id));
	}

	@PatchMapping("/{id}")
	BrowserNodeView updateLimits(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id, @RequestBody(required = false) LimitsPatch request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		if (request == null) {
			throw new ApiException(400, "BROWSER_LIMITS_INVALID", "Corpo de limites ausente.");
		}
		return view(browserNodes.updateLimits(user.id().value(), id, request.storageMb(),
			request.bandwidthMbps(), request.processingEnabled(), request.storageEnabled()));
	}

	@PostMapping("/{id}/revoke")
	BrowserNodeView revoke(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return view(browserNodes.revoke(user.id().value(), id));
	}

	private BrowserNodeView view(BrowserNodeService.OwnedBrowserNode owned) {
		BrowserNodeRecord node = owned.node();
		return new BrowserNodeView(node.nodeId(), node.displayName(), node.status().name(), node.keyThumbprint(),
			LimitsResponse.of(node), browserNodes.capabilitiesOf(node), node.runtimeVersion(),
			iso(node.lastSeenAt()), iso(node.createdAt()), iso(owned.credentialExpiresAt()));
	}

	private static BrowserNodeLimits limitsOrNull(LimitsPayload limits) {
		if (limits == null || limits.storageMb() == null || limits.bandwidthMbps() == null
				|| limits.processingEnabled() == null || limits.storageEnabled() == null) {
			return null;
		}
		try {
			return new BrowserNodeLimits(limits.storageMb(), limits.bandwidthMbps(), limits.processingEnabled(),
				limits.storageEnabled());
		}
		catch (IllegalArgumentException invalid) {
			throw new ApiException(400, "BROWSER_LIMITS_INVALID", invalid.getMessage());
		}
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

	private static String iso(Instant instant) {
		return instant == null ? null : instant.toString();
	}
}
