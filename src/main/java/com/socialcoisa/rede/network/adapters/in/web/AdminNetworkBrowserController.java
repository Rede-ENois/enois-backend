package com.socialcoisa.rede.network.adapters.in.web;

import java.time.Instant;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.network.application.BrowserDirectoryService;
import com.socialcoisa.rede.shared.web.AdminGuard;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/**
 * Moderação de dispositivos {@code BROWSER} pelo admin do Control Plane.
 *
 * <p>Separada de {@link AdminNetworkController} (que cuida de {@code SERVER}) para que o painel
 * de moderação de navegador nunca misture nó de servidor com navegador. Todas as rotas são
 * administrativas: exigem sessão de admin e passam por {@code AdminRouteInterceptor}.</p>
 */
@RestController
@RequestMapping("/admin/network/browsers")
class AdminNetworkBrowserController {

	private final BrowserDirectoryService directory;
	private final CurrentUserResolver currentUserResolver;
	private final AdminGuard adminGuard;

	AdminNetworkBrowserController(BrowserDirectoryService directory,
			CurrentUserResolver currentUserResolver, AdminGuard adminGuard) {
		this.directory = directory;
		this.currentUserResolver = currentUserResolver;
		this.adminGuard = adminGuard;
	}

	record BrowserRow(String nodeId, String displayName, String ownerUserId, String status,
			String availability, Instant lastSeenAt, boolean alive, String runtimeVersion,
			String region) {

		static BrowserRow of(BrowserDirectoryService.BrowserDirectoryEntry entry) {
			return new BrowserRow(entry.nodeId(), entry.displayName(), entry.ownerUserId(),
				entry.status(), entry.availability(), entry.lastSeenAt(), entry.alive(),
				entry.runtimeVersion(), entry.region());
		}
	}

	record SuspendRequest() {
	}

	record ResumeRequest() {
	}

	record QuarantineRequest(String reason, Instant until) {
	}

	/** Lista os dispositivos navegador com disponibilidade classificada. */
	@GetMapping
	java.util.List<BrowserRow> list(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(defaultValue = "200") int limit) {
		CurrentUser admin = admin(sessionToken);
		return directory.list(limit).stream().map(BrowserRow::of).toList();
	}

	/**
	 * Dispositivos navegador com disponibilidade {@code ACTIVE}, para a descoberta de pares:
	 * só quem está no ar pode ser sinalizado.
	 */
	@GetMapping("/discoverable")
	java.util.List<BrowserRow> discoverable(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		admin(sessionToken);
		return directory.discoverable().stream().map(BrowserRow::of).toList();
	}

	/** Suspende um dispositivo navegador por decisão administrativa. */
	@PostMapping("/{id}/suspend")
	BrowserRow suspend(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id, @RequestBody(required = false) SuspendRequest request) {
		CurrentUser admin = admin(sessionToken);
		return BrowserRow.of(directory.suspend(id, admin.id().value()));
	}

	/** Retorna um dispositivo navegador suspenso ao balanceamento. */
	@PostMapping("/{id}/resume")
	BrowserRow resume(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id, @RequestBody(required = false) ResumeRequest request) {
		CurrentUser admin = admin(sessionToken);
		return BrowserRow.of(directory.resume(id, admin.id().value()));
	}

	/**
	 * Quarentena um dispositivo navegador por decisão administrativa, com janela de revisão.
	 */
	@PostMapping("/{id}/quarantine")
	BrowserRow quarantine(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id,
			@RequestBody(required = false) QuarantineRequest request) {
		CurrentUser admin = admin(sessionToken);
		if (request == null || request.reason() == null || request.reason().isBlank()
				|| request.until() == null) {
			throw new ApiException(400, "BROWSER_QUARANTINE_INVALID",
				"Informe o motivo e a janela de revisão.");
		}
		return BrowserRow.of(directory.quarantine(id, request.reason(), request.until(),
			admin.id().value()));
	}

	private CurrentUser admin(String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		adminGuard.requireAdmin(user);
		return user;
	}
}
