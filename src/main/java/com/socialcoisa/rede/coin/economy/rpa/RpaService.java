package com.socialcoisa.rede.coin.economy.rpa;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.coin.economy.PlatformClock;
import com.socialcoisa.rede.shared.audit.AuditTrail;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * As leituras e os comandos do RPA: o que a pessoa ganhou (e por quê), o painel do admin, a
 * mudança de parâmetros e a revisão de um título.
 */
@Service
public class RpaService {

	private final RpaStore store;
	private final RpaDistributor distributor;
	private final PlatformClock clock;
	private final AuditTrail audit;

	public RpaService(RpaStore store, RpaDistributor distributor, PlatformClock clock, AuditTrail audit) {
		this.store = store;
		this.distributor = distributor;
		this.clock = clock;
		this.audit = audit;
	}

	// ------------------------------------------------------------------ usuário

	/**
	 * O que o RPA pagou (e deixou de pagar) à pessoa, com o motivo de cada decisão. É a
	 * "prestação de contas": cada título tem critério, valor e justificativa; as recusas também
	 * aparecem, com o motivo. Não é ranking: é o histórico da própria pessoa.
	 */
	@Transactional(readOnly = true)
	public Map<String, Object> forUser(String userId) {
		List<Map<String, Object>> rows = store.titlesOf(userId, 50);
		Map<String, Object> view = new LinkedHashMap<>();
		view.put("moeda", "Faíscas (RPA — recompensa por atividade)");
		view.put("criterios", criteria());
		view.put("totalPagoMf", store.totalPaidTo(userId));
		view.put("titulos", rows.stream().map(RpaService::title).toList());
		view.put("proximoCiclo", distributor.currentCycleId());
		view.put("fuso", PlatformClock.ZONE.getId());
		return view;
	}

	private static Map<String, Object> title(Map<String, Object> row) {
		Map<String, Object> title = new LinkedHashMap<>();
		title.put("ciclo", row.get("cycle_id"));
		title.put("dominio", row.get("domain"));
		title.put("origem", row.get("origin_id"));
		long mf = row.get("title_mf") instanceof Number n ? n.longValue() : 0L;
		title.put("valorMf", mf);
		title.put("valorFaiscas", mf / 1_000.0);
		title.put("status", row.get("status"));
		title.put("justificativa", row.get("justification"));
		title.put("sinais", row.get("signals"));
		title.put("ref", row.get("ref"));
		title.put("decididoEm", row.get("decided_at"));
		return title;
	}

	/** Como cada domínio decide o score (é o critério que a pessoa vê antes de contribuir). */
	public static List<Map<String, Object>> criteria() {
		return List.of(
			criterion(RpaDomain.PUBLICATIONS, "Conversa que a publicação gerou (outras pessoas comentando) e conteúdo de verdade; curtidas e visualizações não contam."),
			criterion(RpaDomain.COMMENTS, "Comentário com conteúdo e conversa real; comentário de encher o post com a mesma pessoa não conta."),
			criterion(RpaDomain.QUESTIONS, "Pergunta que recebeu respostas e foi resolvida."),
			criterion(RpaDomain.COMMUNITIES, "Comunidade que reuniu outras pessoas e tem descrição e assunto."),
			criterion(RpaDomain.MICROPROJECTS, "Microprojeto entregue e concluído (quem entregou recebe)."),
			criterion(RpaDomain.MENTORSHIPS, "Sessão de mentoria realizada (o mentor recebe)."),
			criterion(RpaDomain.MODERATION, "Denúncias revisadas no período; quem está sob sanção no período não recebe."));
	}

	private static Map<String, Object> criterion(RpaDomain domain, String how) {
		Map<String, Object> item = new LinkedHashMap<>();
		item.put("dominio", domain.slug());
		item.put("como", how);
		return item;
	}

	// ------------------------------------------------------------------ admin

	/** O painel do RPA: parâmetros, ciclos, orçamento por domínio, pagos e recusados. */
	@Transactional(readOnly = true)
	public Map<String, Object> dashboard() {
		RpaParams params = store.params();
		Map<String, Object> settings = store.settingsRow();
		RpaStore.CycleRow current = store.current().orElse(null);
		Map<String, Object> view = new LinkedHashMap<>();
		view.put("habilitado", true);
		view.put("cicloAtual", distributor.currentCycleId());
		view.put("dominios", distributor.domains().stream().map(RpaDomain::slug).toList());
		view.put("parametros", paramsView(params));
		view.put("parametrosAtualizados", Map.of("por", settings.get("updated_by") == null ? "" : settings.get("updated_by"),
			"em", settings.get("updated_at")));
		view.put("ciclos", store.recentCycles(12).stream().map(RpaService::cycle).toList());
		view.put("cicloAberto", current == null ? null : cycle(current));
		if (current != null) {
			view.put("orcamentoPorDominio", store.domainBudgets(current.id()));
		}
		return view;
	}

	private static Map<String, Object> paramsView(RpaParams params) {
		Map<String, Object> view = new LinkedHashMap<>();
		view.put("orcamentoCicloMf", params.cycleBudgetMf());
		view.put("orcamentoCicloFaiscas", params.cycleBudgetMf() / 1_000.0);
		view.put("tituloBaseMf", params.baseTitleMf());
		view.put("pisoScore", params.minScore());
		view.put("tetoPadraoPorPessoa", params.defaultMaxTitlesPerUser());
		Map<String, Object> domains = new LinkedHashMap<>();
		params.perDomain().forEach((domain, p) -> {
			Map<String, Object> values = new LinkedHashMap<>();
			values.put("peso", p.weight());
			values.put("concorrencia", p.competition());
			values.put("tetoPorPessoa", p.maxTitlesPerUser());
			domains.put(domain.slug(), values);
		});
		view.put("porDominio", domains);
		return view;
	}

	private static Map<String, Object> cycle(RpaStore.CycleRow row) {
		Map<String, Object> view = new LinkedHashMap<>();
		view.put("ciclo", row.id());
		view.put("estado", row.state());
		view.put("orcamentoMf", row.budgetMf());
		view.put("reservadoMf", row.reservedMf());
		view.put("distribuidoMf", row.distributedMf());
		view.put("redistribuidoMf", row.redistributedMf());
		view.put("abertoEm", row.openedAt());
		view.put("fechadoEm", row.closedAt());
		view.put("fechadoPor", row.closedBy());
		return view;
	}

	/** Muda os parâmetros (orçamento do ciclo, título base, piso, tetos por domínio). */
	public Map<String, Object> changeParams(Long cycleBudgetMf, Long baseTitleMf, Integer minScore,
			Map<String, RpaParamsDomainRequest> domains, String adminId) {
		RpaParams current = store.params();
		Map<RpaDomain, RpaParams.DomainParams> perDomain = new LinkedHashMap<>(current.perDomain());
		if (domains != null) {
			domains.forEach((slug, request) -> {
				RpaDomain domain = RpaDomain.of(slug);
				RpaParams.DomainParams before = current.forDomain(domain);
				perDomain.put(domain, new RpaParams.DomainParams(
					request.weight() == null ? before.weight() : request.weight(),
					request.competition() == null ? before.competition() : request.competition(),
					request.maxTitlesPerUser() == null ? before.maxTitlesPerUser() : request.maxTitlesPerUser()));
			});
		}
		RpaParams next = new RpaParams(cycleBudgetMf == null ? current.cycleBudgetMf() : cycleBudgetMf,
			baseTitleMf == null ? current.baseTitleMf() : baseTitleMf,
			minScore == null ? current.minScore() : minScore,
			current.defaultMaxTitlesPerUser(), perDomain);
		store.publish(next, adminId, clock.now());
		audit.record(adminId, "RPA_PARAMS_CHANGED", RpaStore.RESERVE_ACCOUNT,
			"{\"budget_mf\":" + next.cycleBudgetMf() + ",\"base_mf\":" + next.baseTitleMf() + ",\"min_score\":"
				+ next.minScore() + "}");
		return paramsView(next);
	}

	public record RpaParamsDomainRequest(Double weight, Double competition, Integer maxTitlesPerUser) {
	}

	/** Calcula o ciclo agora (o mesmo comando do cron; idempotente). */
	public RpaDistributor.CycleOutcome settle(String cycleId) {
		return distributor.settle(cycleId == null || cycleId.isBlank() ? distributor.currentCycleId() : cycleId);
	}

	/** Fecha o ciclo calculado: o que sobrou da reserva volta à tesouraria. */
	public Map<String, Object> close(String cycleId, String adminId) {
		return cycle(distributor.close(cycleId, adminId));
	}

	/**
	 * Revisão do admin sobre um título PAGO: a decisão é registrada (a fonte para compensação
	 * manual); o ledger não é reescrito. Revisar um título que não existe ou não foi pago é recusado.
	 */
	@Transactional
	public Map<String, Object> review(String ref, String decision, String note, String adminId) {
		String upper = decision == null ? "" : decision.trim().toUpperCase(java.util.Locale.ROOT);
		if (!List.of("KEEP", "COMPENSATE").contains(upper)) {
			throw new ApiException(400, "INVALID_RPA_REVIEW", "Decisão inválida: use KEEP ou COMPENSATE.");
		}
		RpaStore.CandidateRow candidate = store.candidateByRef(ref)
			.orElseThrow(() -> new ApiException(404, "RPA_TITLE_NOT_FOUND", "Título não encontrado: " + ref + "."));
		if (!"PAID".equals(candidate.status())) {
			throw new ApiException(409, "RPA_TITLE_NOT_PAID", "Só título pago pode ser revisado (estado: "
				+ candidate.status() + ").");
		}
		Instant now = clock.now();
		String id = "rpa_review_" + UUID.randomUUID().toString().replace("-", "");
		store.recordReview(id, ref, upper, note, adminId, now);
		audit.record(adminId, "RPA_TITLE_REVIEWED", ref, "{\"decision\":\"" + upper + "\",\"amount_mf\":"
			+ candidate.titleMf() + "}");
		Map<String, Object> view = new LinkedHashMap<>();
		view.put("id", id);
		view.put("ref", ref);
		view.put("decisao", upper);
		view.put("observacao", note);
		view.put("revisor", adminId);
		view.put("em", now);
		view.put("titulo", candidate);
		return view;
	}

	/** Os títulos (pagos e recusados) de uma pessoa, para o admin investigar. */
	@Transactional(readOnly = true)
	public Map<String, Object> titlesOf(String userId) {
		Map<String, Object> view = new LinkedHashMap<>();
		view.put("usuario", userId);
		view.put("totalPagoMf", store.totalPaidTo(userId));
		view.put("titulos", store.titlesOf(userId, 200));
		return view;
	}
}