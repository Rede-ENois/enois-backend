package com.socialcoisa.rede.coin.adapters.in.web;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.coin.economy.rbu.RbuService;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;
import com.socialcoisa.rede.shared.web.AdminGuard;

/** Renda Básica Universal: o direito do usuário e o painel/controle do admin. */
@RestController
class RbuController {

	private final RbuService rbu;
	private final CurrentUserResolver currentUserResolver;
	private final AdminGuard adminGuard;

	RbuController(RbuService rbu, CurrentUserResolver currentUserResolver, AdminGuard adminGuard) {
		this.rbu = rbu;
		this.currentUserResolver = currentUserResolver;
		this.adminGuard = adminGuard;
	}

	/** O direito de quem está logado: valor diário, recibos, próximo pagamento e total recebido. */
	@GetMapping("/carteira/rbu")
	Map<String, Object> mine(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return rbu.forUser(user.id().value());
	}

	/** Painel: elegíveis, distribuído, projeção, reserva, orçamento disponível e falhas. */
	@GetMapping("/admin/carteira/rbu")
	Map<String, Object> dashboard(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser admin = currentUserResolver.resolve(sessionToken);
		adminGuard.requireAdmin(admin);
		return rbu.dashboard();
	}

	/** As revisões do valor diário (mais nova primeiro): o histórico não é reescrito. */
	@GetMapping("/admin/carteira/rbu/politica")
	List<Map<String, Object>> policyHistory(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser admin = currentUserResolver.resolve(sessionToken);
		adminGuard.requireAdmin(admin);
		return rbu.history();
	}

	/** Nova revisão do valor diário e/ou do orçamento, vigente a partir de agora. */
	@PostMapping("/admin/carteira/rbu/politica")
	Map<String, Object> changePolicy(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestBody PolicyRequest request) {
		CurrentUser admin = currentUserResolver.resolve(sessionToken);
		adminGuard.requireAdmin(admin);
		// Sem dailyMf: devolve o valor ao cálculo dinâmico (cofre + cotação).
		return rbu.changePolicy(request.dailyMf(), request.monthlyBudgetMf(), request.note(), admin.id().value());
	}

	record PolicyRequest(Long dailyMf, Long monthlyBudgetMf, String note) {
	}

	/** Recalcula agora o valor dinâmico (cofre + cotação) e publica a revisão. */
	@PostMapping("/admin/carteira/rbu/recalcular")
	Map<String, Object> recalculate(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser admin = currentUserResolver.resolve(sessionToken);
		adminGuard.requireAdmin(admin);
		return rbu.recalculate(admin.id().value());
	}

	/** Confere o mês do RBU com o ledger agora (o mesmo comando do domingo). */
	@PostMapping("/admin/carteira/rbu/conferir")
	Map<String, Object> reconcile(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser admin = currentUserResolver.resolve(sessionToken);
		adminGuard.requireAdmin(admin);
		return rbu.reconcile(admin.id().value());
	}

	/** Quem receberia (e por que não) num dia, sem pagar nada. */
	@GetMapping("/admin/carteira/rbu/preview")
	Map<String, Object> preview(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam String dia) {
		CurrentUser admin = currentUserResolver.resolve(sessionToken);
		adminGuard.requireAdmin(admin);
		return rbu.preview(dia);
	}

	/** Fecha (ou retoma) um dia agora. O mesmo comando do cron; idempotente. */
	@PostMapping("/admin/carteira/rbu/fechar")
	Map<String, Object> close(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam String dia) {
		CurrentUser admin = currentUserResolver.resolve(sessionToken);
		adminGuard.requireAdmin(admin);
		return rbu.closeDay(dia, admin.id().value());
	}

	/** Roda a recuperação inteira agora: paga os dias que não fecharam. */
	@PostMapping("/admin/carteira/rbu/executar")
	Map<String, Object> recover(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser admin = currentUserResolver.resolve(sessionToken);
		adminGuard.requireAdmin(admin);
		return rbu.runRecovery(admin.id().value());
	}
}