package com.socialcoisa.rede.network.adapters.in.web;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.network.application.BrowserPermissionService;
import com.socialcoisa.rede.network.domain.BrowserPermissionRecord;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/**
 * Permissões temporárias do nó {@code BROWSER} (etapa D).
 *
 * <p>Conceder, listar e revogar falam em nome do dono e exigem sessão. Listar e consumir pelo
 * dispositivo usam a credencial bearer curta (rotas públicas no interceptor de escrita apenas para
 * o consumo, que é POST); a autorização real é conferida aqui e no {@link BrowserPermissionService}.
 * Nenhuma capability declarada vira permissão sozinha.</p>
 */
@RestController
@RequestMapping("/network/browser-nodes")
class BrowserPermissionController {

	private final BrowserPermissionService permissions;
	private final CurrentUserResolver currentUserResolver;
	private final Clock clock;

	BrowserPermissionController(BrowserPermissionService permissions, CurrentUserResolver currentUserResolver,
			Clock clock) {
		this.permissions = permissions;
		this.currentUserResolver = currentUserResolver;
		this.clock = clock;
	}

	record GrantRequest(String scope, Integer ttlSeconds) {
	}

	record ConsumeRequest(String permissionId, String scope, Long generation, String useNonce) {
	}

	record PermissionView(String id, String nodeId, String scope, long generation, String status, String expiresAt,
			String createdAt, String revokedAt, String revokedBy, String revokedReason) {
	}

	record ConsumeResponse(String permissionId, String nodeId, String scope, long generation, String expiresAt,
			String useNonce, String usedAt, String serverTime) {
	}

	@PostMapping("/{id}/permissions")
	PermissionView grant(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id, @RequestBody(required = false) GrantRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		if (request == null) {
			throw new ApiException(400, "BROWSER_PERMISSION_REQUIRED", "Corpo da permissao ausente.");
		}
		return view(permissions.grant(user.id().value(), id, request.scope(), request.ttlSeconds()));
	}

	@GetMapping("/{id}/permissions")
	List<PermissionView> listOwned(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return permissions.listOwned(user.id().value(), id).stream().map(this::view).toList();
	}

	@PostMapping("/{id}/permissions/{permissionId}/revoke")
	PermissionView revoke(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id, @PathVariable String permissionId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return view(permissions.revokeOwned(user.id().value(), id, permissionId));
	}

	@GetMapping("/me/permissions")
	List<PermissionView> listForDevice(@RequestHeader(value = "Authorization", required = false) String authorization) {
		return permissions.listForDevice(bearerToken(authorization)).stream().map(this::view).toList();
	}

	@PostMapping("/me/permissions/consume")
	ConsumeResponse consume(@RequestHeader(value = "Authorization", required = false) String authorization,
			@RequestBody(required = false) ConsumeRequest request) {
		if (request == null) {
			throw new ApiException(400, "BROWSER_PERMISSION_REQUIRED", "Corpo do consumo ausente.");
		}
		BrowserPermissionService.Consumed consumed = permissions.consume(bearerToken(authorization),
			request.permissionId(), request.scope(), request.generation(), request.useNonce());
		return new ConsumeResponse(consumed.permissionId(), consumed.nodeId(), consumed.scope(),
			consumed.generation(), consumed.expiresAt(), consumed.useNonce(), consumed.usedAt(), consumed.serverTime());
	}

	private PermissionView view(BrowserPermissionRecord permission) {
		Instant now = clock.instant();
		return new PermissionView(permission.id(), permission.nodeId(), permission.scope(), permission.generation(),
			permission.status(now), iso(permission.expiresAt()), iso(permission.createdAt()),
			iso(permission.revokedAt()), permission.revokedBy(), permission.revokedReason());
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
