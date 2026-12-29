package com.socialcoisa.rede.edraw;

import java.time.Instant;
import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.edraw.EdrawBoosterService.BoosterView;
import com.socialcoisa.rede.edraw.EdrawBoosterService.PaymentEventView;
import com.socialcoisa.rede.edraw.EdrawBoosterService.WebhookResult;
import com.socialcoisa.rede.edraw.EdrawCanvasService.EventView;
import com.socialcoisa.rede.edraw.EdrawCanvasService.HighlightView;
import com.socialcoisa.rede.shared.web.AdminGuard;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;
import com.socialcoisa.rede.shared.web.ModeratorGuard;

/** Administração do Édraw: Boosters, pagamentos, eventos e destaques da galeria. */
@RestController
public class EdrawAdminController {

	private final EdrawCanvasService canvas;
	private final EdrawBoosterService boosters;
	private final CurrentUserResolver users;
	private final AdminGuard adminGuard;
	private final ModeratorGuard moderatorGuard;

	public EdrawAdminController(EdrawCanvasService canvas, EdrawBoosterService boosters, CurrentUserResolver users,
			AdminGuard adminGuard, ModeratorGuard moderatorGuard) {
		this.canvas = canvas;
		this.boosters = boosters;
		this.users = users;
		this.adminGuard = adminGuard;
		this.moderatorGuard = moderatorGuard;
	}

	private CurrentUser admin(String token) {
		CurrentUser user = users.resolve(token);
		adminGuard.requireAdmin(user);
		return user;
	}

	@GetMapping("/admin/edraw/boosters")
	public List<BoosterView> listBoosters(
			@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestParam(required = false) String status, @RequestParam(defaultValue = "100") int limit) {
		admin(token);
		return boosters.adminList(status, limit);
	}

	@PostMapping("/admin/edraw/boosters/{id}/confirm-payment")
	public WebhookResult confirmPayment(
			@RequestHeader(value = "X-Session-Token", required = false) String token, @PathVariable String id) {
		CurrentUser actor = admin(token);
		return boosters.confirmByAdmin(id, actor.id().value());
	}

	@GetMapping("/admin/edraw/boosters/payments")
	public List<PaymentEventView> paymentEvents(
			@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestParam(required = false) String boosterId, @RequestParam(defaultValue = "100") int limit) {
		admin(token);
		return boosters.paymentEvents(boosterId, limit);
	}

	/** Aprovação do Pix pelo chamado de suporte (moderadores e admins). */
	@PostMapping("/admin/support/{ticketId}/approve-booster")
	public WebhookResult approveBoosterBySupport(
			@RequestHeader(value = "X-Session-Token", required = false) String token,
			@PathVariable String ticketId) {
		CurrentUser actor = users.resolve(token);
		moderatorGuard.requireModerator(actor);
		return boosters.confirmBySupportTicket(ticketId, actor.id().value());
	}

	@PostMapping("/admin/edraw/events")
	public EventView createEvent(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody EventRequest request) {
		CurrentUser actor = admin(token);
		if (request == null) {
			throw new com.socialcoisa.rede.shared.web.ApiException(400, "EDRAW_EVENT_INVALID", "Dados do evento ausentes.");
		}
		return canvas.createEvent(actor.id().value(), request.title(), request.description(), request.targetPixels(),
			request.x(), request.y(), request.w(), request.h(),
			request.startsAt() == null ? null : Instant.parse(request.startsAt()),
			request.endsAt() == null ? null : Instant.parse(request.endsAt()));
	}

	@PostMapping("/admin/edraw/highlights")
	public HighlightView createHighlight(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody HighlightRequest request) {
		CurrentUser actor = admin(token);
		if (request == null) {
			throw new com.socialcoisa.rede.shared.web.ApiException(400, "EDRAW_HIGHLIGHT_INVALID",
				"Dados do destaque ausentes.");
		}
		return canvas.createHighlight(actor.id().value(), request.title(), request.description(), request.x(),
			request.y(), request.w(), request.h());
	}

	public record EventRequest(String title, String description, int targetPixels, Integer x, Integer y, Integer w,
			Integer h, String startsAt, String endsAt) {}

	public record HighlightRequest(String title, String description, int x, int y, int w, int h) {}
}
