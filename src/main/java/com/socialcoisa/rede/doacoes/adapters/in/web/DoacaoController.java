package com.socialcoisa.rede.doacoes.adapters.in.web;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.doacoes.application.DoacaoService;
import com.socialcoisa.rede.doacoes.domain.Doacao;
import com.socialcoisa.rede.doacoes.domain.DoacaoStatus;
import com.socialcoisa.rede.shared.security.ActionThrottle;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/**
 * Doação via Pix pessoal e o selo de apoiador.
 *
 * <p>Os endpoints de doador leem a sessão e devolvem o copia e cola da conta. Pedir o código e
 * mandar comprovante têm teto por conta: o comprovante é texto livre e a conferência custa CPU.</p>
 */
@RestController
class DoacaoController {

	/** Teto de um comprovante colado (extrato inteiro de um mês fica em poucos milhares). */
	private static final int MAX_COMPROVANTE = 20_000;

	private static final java.time.Duration JANELA_PROVA = java.time.Duration.ofHours(1);

	private final DoacaoService doacoes;
	private final CurrentUserResolver currentUserResolver;
	private final com.socialcoisa.rede.shared.web.AdminGuard adminGuard;
	private final com.socialcoisa.rede.shared.web.ModeratorGuard moderatorGuard;
	private final ActionThrottle throttle;

	DoacaoController(DoacaoService doacoes, CurrentUserResolver currentUserResolver,
			com.socialcoisa.rede.shared.web.AdminGuard adminGuard,
			com.socialcoisa.rede.shared.web.ModeratorGuard moderatorGuard, ActionThrottle throttle) {
		this.doacoes = doacoes;
		this.currentUserResolver = currentUserResolver;
		this.adminGuard = adminGuard;
		this.moderatorGuard = moderatorGuard;
		this.throttle = throttle;
	}

	/** O código vigente da conta logada: devolve 204 quando não há doação aberta. */
	@GetMapping("/doacoes/pix")
	org.springframework.http.ResponseEntity<DoacaoService.CopiaECola> current(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return doacoes.currentQr(user.id().value()).map(org.springframework.http.ResponseEntity::ok)
			.orElseGet(() -> org.springframework.http.ResponseEntity.noContent().build());
	}

	@PostMapping("/doacoes/pix")
	DoacaoService.CopiaECola open(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestBody OpenRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		throttle.exigePermitido("doacao-qr", user.id().value(), 10, JANELA_PROVA);
		if (request.amountCents() == null) {
			throw new ApiException(400, "DONATION_AMOUNT_REQUIRED", "Informe o valor da doação em centavos.");
		}
		return doacoes.openFor(user.id().value(), request.amountCents());
	}

	/**
	 * O doador cola o comprovante. Devolve a doação e a situação: CONFIRMADA quando o comprovante
	 * trouxe valor e E2E; um caso pendente volta com a doação ainda ABERTA e aparece na fila de
	 * conferência.
	 */
	@PostMapping("/doacoes/{id}/comprovante")
	Map<String, Object> proof(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id, @RequestBody ProofRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		throttle.exigePermitido("doacao-comprovante", user.id().value(), 20, JANELA_PROVA);
		if (request.comprovante() == null || request.comprovante().length() > MAX_COMPROVANTE) {
			throw new ApiException(400, "DONATION_PROOF_REQUIRED",
				"Cole o comprovante do Pix (até " + MAX_COMPROVANTE + " caracteres).");
		}
		var resultado = doacoes.confirmWithProof(user.id().value(), id, request.comprovante());
		return Map.of("doacao", view(resultado.doacao()), "situacao", resultado.situacao());
	}

	/**
	 * Envia o print do comprovante ao suporte para aprovação do selo de apoiador. Mesmo mecanismo
	 * da compra de faíscas e do Booster: chamado com anexo, aviso direto ao time e aprovação humana.
	 */
	@PostMapping("/doacoes/{id}/suporte")
	DoacaoService.SupportTicketResult openSupport(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id, @RequestBody(required = false) SupportProofRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		throttle.exigePermitido("doacao-suporte", user.id().value(), 20, JANELA_PROVA);
		return doacoes.openSupportTicket(user.id().value(), id, request == null ? null : request.proof(),
			request == null ? null : request.imageUrl());
	}

	/** Aprovação do chamado de doação (moderadores e admins): libera o selo de apoiador. */
	@PostMapping("/admin/support/{ticketId}/approve-donation")
	DoacaoService.DonationApprovalResult approveDonation(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String ticketId) {
		CurrentUser actor = currentUserResolver.resolve(sessionToken);
		moderatorGuard.requireModerator(actor);
		return doacoes.confirmBySupportTicket(ticketId, actor.id().value());
	}

	/**
	 * O que a tela da pessoa mostra: o selo e o histórico.
	 *
	 * <p>O histórico é o EXTRATO de dinheiro: a linha de selo manual (origem {@code MANUAL}, valor
	 * zero) não entra. Ela não é uma doação da pessoa, e mostrá-la em "minhas doações" pintava um
	 * registro financeiro confirmado de R$ 0,00 que ela nunca fez. O selo vem em {@code selo}.</p>
	 */
	@GetMapping("/doacoes/minhas")
	Map<String, Object> mine(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return Map.of(
			"selo", doacoes.sealState(user.id().value()),
			"doacoes", doacoes.byUser(user.id().value()).stream()
				.filter(doacao -> doacao.origem() != DoacaoStatus.Origem.MANUAL)
				.map(DoacaoController::view)
				.toList());
	}

	// ---- conferência: quem recebe (admin) ----

	/**
	 * O resumo público: quantas doações de dinheiro foram confirmadas. O nome de quem doou fica só
	 * para a administração.
	 *
	 * <p>A chave continua {@code confirmed} e o número continua sendo dinheiro: a linha de selo
	 * manual (origem {@code MANUAL}, valor zero) fica FORA. Ela existe para o selo, não para o
	 * extrato — contá-la aqui faria o resumo público dizer "doações confirmadas" incluindo selos
	 * registrados à mão pela administração.</p>
	 */
	@GetMapping("/doacoes/resumo")
	Map<String, Object> summary() {
		return Map.of("confirmed", doacoes.countConfirmedMoney());
	}

	@GetMapping("/admin/doacoes")
	Map<String, Object> adminList(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestParam(required = false) String status,
			@RequestParam(defaultValue = "0") int offset,
			@RequestParam(defaultValue = "50") int limit) {
		requireAdmin(sessionToken);
		DoacaoStatus filtro = status == null || status.isBlank() ? DoacaoStatus.ABERTA
			: DoacaoStatus.valueOf(status.trim().toUpperCase(java.util.Locale.ROOT));
		int size = Math.max(1, Math.min(limit, 100));
		return Map.of(
			"total", doacoes.countByStatus(filtro),
			"items", doacoes.byStatus(filtro, offset, size).stream().map(DoacaoController::adminView).toList());
	}

	/** Confere o extrato da conta; {@code dryRun} mostra o que faria sem gravar. */
	@PostMapping("/admin/doacoes/conferir")
	DoacaoService.Reconcile reconcile(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestBody ReconcileRequest request) {
		CurrentUser user = requireAdmin(sessionToken);
		throttle.exigePermitido("doacao-conferir", user.id().value(), 20, JANELA_PROVA);
		if (request.texto() != null && request.texto().length() > MAX_COMPROVANTE) {
			throw new ApiException(400, "DONATION_STATEMENT_TOO_LONG", "Extrato grande demais para conferir de uma vez.");
		}
		return doacoes.reconcile(user.id().value(), request.texto(), Boolean.TRUE.equals(request.dryRun()));
	}

	@PostMapping("/admin/doacoes/{id}/decisao")
	Map<String, Object> decide(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String id, @RequestBody DecisionRequest request) {
		CurrentUser user = requireAdmin(sessionToken);
		return Map.of("doacao", adminView(doacoes.decide(request.aprovar(), user.id().value(), id)));
	}

	/**
	 * O selo de apoiador registrado à mão, pelo perfil da pessoa. Para quando o dinheiro chegou e o
	 * sistema não reconheceu o comprovante: a pessoa pagou, e o selo não podia depender da leitura.
	 *
	 * <p>Exige motivo (é decisão administrativa e fica com o nome de quem fez), só registra um por
	 * conta e recusa quem já é apoiador por doação confirmada — nada disto volta pela tela: o
	 * próximo clique depois de um registro bem-sucedido já recebe "já registrado".</p>
	 */
	@PostMapping("/admin/doacoes/sele/{username}")
	Map<String, Object> grantSeal(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String username, @RequestBody SealRequest request) {
		CurrentUser user = requireAdmin(sessionToken);
		throttle.exigePermitido("doacao-sele-manual", user.id().value(), 30, JANELA_PROVA);
		return Map.of("doacao", adminView(doacoes.grantSeal(user.id().value(), username,
				request == null ? null : request.reason())));
	}

	private CurrentUser requireAdmin(String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		adminGuard.requireAdmin(user);
		return user;
	}

	// ---- visões ----

	/**
	 * O que o dono vê da própria doação. O txid vai: é o que a tela mostra e o que a pessoa havia
	 * recebido; o E2E não, porque é o segredo da confirmação.
	 */
	static Map<String, Object> view(Doacao d) {
		java.util.Map<String, Object> m = new java.util.HashMap<>();
		m.put("id", d.id());
		m.put("txid", d.txid());
		m.put("amountCents", d.amountCents());
		m.put("status", d.status().name());
		m.put("createdAt", d.createdAt().toString());
		m.put("confirmedAt", d.confirmedAt() == null ? "" : d.confirmedAt().toString());
		m.put("supportTicketId", d.supportTicketId());
		return m;
	}

	static Map<String, Object> adminView(Doacao d) {
		java.util.Map<String, Object> m = new java.util.HashMap<>(view(d));
		m.put("userId", d.userId());
		m.put("pixIds", d.e2eIds());
		m.put("origem", d.origem() == null ? "" : d.origem().name());
		return m;
	}

	record OpenRequest(Long amountCents) {
	}

	record ProofRequest(String comprovante) {
	}

	record SupportProofRequest(String proof, String imageUrl) {
	}

	record ReconcileRequest(String texto, Boolean dryRun) {
	}

	record DecisionRequest(Boolean aprovar) {
	}

	record SealRequest(String reason) {
	}
}
