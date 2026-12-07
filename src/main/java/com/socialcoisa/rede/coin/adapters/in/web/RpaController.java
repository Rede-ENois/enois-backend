package com.socialcoisa.rede.coin.adapters.in.web;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.coin.economy.rpa.RpaService;
import com.socialcoisa.rede.shared.web.AdminGuard;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/** RPA (recompensa por atividade): o que a pessoa ganhou e por quê, e o painel/controles do admin. */
@RestController
class RpaController {

	private final RpaService rpa;
	private final CurrentUserResolver currentUserResolver;
	private final AdminGuard adminGuard;

	RpaController(RpaService rpa, CurrentUserResolver currentUserResolver, AdminGuard adminGuard) {
		this.rpa = rpa;
		this.currentUserResolver = currentUserResolver;
		this.adminGuard = adminGuard;
	}

	/** Títulos, valores, justificativas e recusas da pessoa + critérios de cada domínio. */
	@GetMapping("/carteira/rpa")
	Map<String, Object> mine(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return rpa.forUser(user.id().value());
	}

	/** Painel: parâmetros, ciclos, orçamento por domínio. */
	@GetMapping("/admin/carteira/rpa")
	Map<String, Object> dashboard(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser admin = currentUserResolver.resolve(sessionToken);
		adminGuard.requireAdmin(admin);
		return rpa.dashboard();
	}

	/** Muda os parâmetros (orçamento do ciclo, título base, piso de score, tetos por domínio). */
	@PostMapping("/admin/carteira/rpa/parametros")
	Map<String, Object> changeParams(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestBody ParamsRequest request) {
		CurrentUser admin = currentUserResolver.resolve(sessionToken);
		adminGuard.requireAdmin(admin);
		return rpa.changeParams(request.cycleBudgetMf(), request.baseTitleMf(), request.minScore(), request.domains(),
			admin.id().value());
	}

	/** Calcula o ciclo agora (o mesmo comando do cron; idempotente). */
	@PostMapping("/admin/carteira/rpa/ciclos/{ciclo}/calcular")
	Map<String, Object> settle(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String ciclo) {
		CurrentUser admin = currentUserResolver.resolve(sessionToken);
		adminGuard.requireAdmin(admin);
		var outcome = rpa.settle(ciclo);
		return Map.of("ciclo", outcome.cycleId(), "calculado", outcome.settled(), "pago", outcome.paid(),
			"recusado", outcome.rejected(), "distribuidoMf", outcome.distributedMf());
	}

	/** Fecha o ciclo: a sobra da reserva volta à tesouraria. */
	@PostMapping("/admin/carteira/rpa/ciclos/{ciclo}/fechar")
	Map<String, Object> close(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String ciclo) {
		CurrentUser admin = currentUserResolver.resolve(sessionToken);
		adminGuard.requireAdmin(admin);
		return rpa.close(ciclo, admin.id().value());
	}

	/** Títulos (pagos e recusados) de uma pessoa, para investigar. */
	@GetMapping("/admin/carteira/rpa/usuarios/{userId}")
	Map<String, Object> userTitles(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String userId) {
		CurrentUser admin = currentUserResolver.resolve(sessionToken);
		adminGuard.requireAdmin(admin);
		return rpa.titlesOf(userId);
	}

	/** Revisão de um título pago (KEEP ou COMPENSATE): a decisão fica registrada; o ledger não muda. */
	@PostMapping("/admin/carteira/rpa/revisao")
	Map<String, Object> review(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestBody ReviewRequest request) {
		CurrentUser admin = currentUserResolver.resolve(sessionToken);
		adminGuard.requireAdmin(admin);
		if (request.ref() == null || request.ref().isBlank()) {
			throw new com.socialcoisa.rede.shared.web.ApiException(400, "INVALID_RPA_REVIEW",
				"Informe o ref do título.");
		}
		return rpa.review(request.ref(), request.decision(), request.note(), admin.id().value());
	}

	record ParamsRequest(Long cycleBudgetMf, Long baseTitleMf, Integer minScore,
			Map<String, RpaService.RpaParamsDomainRequest> domains) {
	}

	record ReviewRequest(String ref, String decision, String note) {
	}

	/** Os critérios de cada domínio, para a pessoa logada ler antes de contribuir. */
	@GetMapping("/carteira/rpa/criterios")
	List<Map<String, Object>> criteria(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		currentUserResolver.resolve(sessionToken);
		return RpaService.criteria();
	}
}
