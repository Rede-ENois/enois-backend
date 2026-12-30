package com.socialcoisa.rede.coin.adapters.in.web;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.coin.application.CoinPurchaseService;
import com.socialcoisa.rede.coin.application.CoinPurchaseService.ConfirmResult;
import com.socialcoisa.rede.coin.application.CoinPurchaseService.OptionsView;
import com.socialcoisa.rede.coin.application.CoinPurchaseService.PurchaseView;
import com.socialcoisa.rede.coin.application.CoinPurchaseService.QuoteView;
import com.socialcoisa.rede.coin.application.CoinPurchaseService.SupportTicketResult;
import com.socialcoisa.rede.shared.web.AdminGuard;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;
import com.socialcoisa.rede.shared.web.ModeratorGuard;

/** Compra de faíscas pela carteira com Pix (valores fixos, taxa, cotação e impacto). */
@RestController
class CoinPurchaseController {

	private final CoinPurchaseService purchases;
	private final CurrentUserResolver users;
	private final AdminGuard adminGuard;
	private final ModeratorGuard moderatorGuard;

	CoinPurchaseController(CoinPurchaseService purchases, CurrentUserResolver users, AdminGuard adminGuard,
			ModeratorGuard moderatorGuard) {
		this.purchases = purchases;
		this.users = users;
		this.adminGuard = adminGuard;
		this.moderatorGuard = moderatorGuard;
	}

	@GetMapping("/carteira/faiscas/compra/opcoes")
	OptionsView options(@RequestHeader(value = "X-Session-Token", required = false) String token) {
		users.resolve(token);
		return purchases.options();
	}

	@PostMapping("/carteira/faiscas/compra")
	PurchaseView create(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) PurchaseRequest request) {
		CurrentUser user = users.resolve(token);
		return purchases.create(user.id().value(), request == null ? null : request.amountCents());
	}

	record PurchaseRequest(Long amountCents) {
	}

	@GetMapping("/carteira/faiscas/compras")
	List<PurchaseView> mine(@RequestHeader(value = "X-Session-Token", required = false) String token) {
		CurrentUser user = users.resolve(token);
		return purchases.mine(user.id().value());
	}

	@PostMapping("/carteira/faiscas/compras/{id}/suporte")
	SupportTicketResult openSupport(
			@RequestHeader(value = "X-Session-Token", required = false) String token, @PathVariable String id,
			@RequestBody(required = false) SupportRequest request) {
		CurrentUser user = users.resolve(token);
		return purchases.openSupportTicket(user.id().value(), id,
			request == null ? null : request.proof(), request == null ? null : request.imageUrl());
	}

	record SupportRequest(String proof, String imageUrl) {
	}

	/** Aprovação manual da compra pela administração (mesmo caminho do suporte, se houver chamado). */
	@PostMapping("/admin/carteira/faiscas/compras/{id}/confirm-payment")
	ConfirmResult confirmPayment(
			@RequestHeader(value = "X-Session-Token", required = false) String token,
			@PathVariable String id) {
		CurrentUser actor = users.resolve(token);
		adminGuard.requireAdmin(actor);
		return purchases.confirmByAdmin(id, actor.id().value());
	}

	/** Aprovação do Pix pelo chamado de suporte (moderadores e admins). */
	@PostMapping("/admin/support/{ticketId}/approve-sparks")
	ConfirmResult approveBySupport(
			@RequestHeader(value = "X-Session-Token", required = false) String token,
			@PathVariable String ticketId) {
		CurrentUser actor = users.resolve(token);
		moderatorGuard.requireModerator(actor);
		return purchases.confirmBySupportTicket(ticketId, actor.id().value());
	}

	@GetMapping("/admin/carteira/faiscas/compras")
	List<PurchaseView> adminList(
			@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestParam(required = false) String status,
			@RequestParam(defaultValue = "100") int limit) {
		CurrentUser actor = users.resolve(token);
		adminGuard.requireAdmin(actor);
		return purchases.adminList(status, limit);
	}
}
