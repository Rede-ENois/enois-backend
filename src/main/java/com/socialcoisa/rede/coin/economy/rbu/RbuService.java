package com.socialcoisa.rede.coin.economy.rbu;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.coin.economy.PlatformClock;
import com.socialcoisa.rede.shared.audit.AuditTrail;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * O RBU visto por fora: o recibo do usuário, o painel do admin e as mudanças de política.
 *
 * <p>Nada aqui move dinheiro além do que o {@link RbuDistributor} faz: mudar o valor é publicar
 * uma revisão nova (a história não é reescrita), e "fechar o dia" é o mesmo comando que o cron
 * executa — idempotente, então clicar duas vezes não paga duas vezes.</p>
 */
@Service
public class RbuService {

	public static final String AUDIT_POLICY = "RBU_POLICY_CHANGED";

	private static final Logger LOG = LoggerFactory.getLogger(RbuService.class);

	private final RbuStore store;
	private final RbuDistributor distributor;
	private final SpringDataRbuAccounts accounts;
	private final PlatformClock clock;
	private final AuditTrail audit;

	public RbuService(RbuStore store, RbuDistributor distributor, SpringDataRbuAccounts accounts, PlatformClock clock,
			AuditTrail audit) {
		this.store = store;
		this.distributor = distributor;
		this.accounts = accounts;
		this.clock = clock;
		this.audit = audit;
	}

	/** O valor por dia em faíscas (o que o app mostra; a coluna guarda milésimos). */
	public static double faiscas(long mf) {
		return mf / 1_000.0;
	}

	// ------------------------------------------------------------------ usuário

	/**
	 * O direito de quem está logado: o valor diário, o recibo do que já recebeu, o próximo
	 * pagamento e o total. O RBU é apresentado como DIREITO de participação — por isso as chaves
	 * falam de "direito", "próximo ciclo" e "total recebido", não de recompensa por ação.
	 */
	@Transactional(readOnly = true)
	public Map<String, Object> forUser(String userId) {
		LocalDate today = clock.today();
		RbuPolicy policy = store.currentPolicy(clock.now());
		List<Map<String, Object>> receipts = store.creditsOf(userId, 90).stream()
			.map(RbuService::receipt).toList();
		Map<String, Object> view = new LinkedHashMap<>();
		view.put("hoje", today.toString());
		view.put("valorDiarioMf", policy.dailyMf());
		view.put("valorDiarioFaiscas", faiscas(policy.dailyMf()));
		view.put("escala", 1_000);
		view.put("moeda", "Faíscas (Renda Básica Universal)");
		view.put("direito", "Toda pessoa com conta verificada recebe este valor por dia, use ou não a plataforma.");
		view.put("proximoPagamento", today.plusDays(1).toString());
		view.put("fuso", PlatformClock.ZONE.getId());
		view.put("recebidosNoMes", receipts.size());
		view.put("totalRecebidoMf", store.totalCreditedTo(userId));
		view.put("recibos", receipts);
		view.put("politica", policyView(policy));
		return view;
	}

	private static Map<String, Object> receipt(Map<String, Object> row) {
		Map<String, Object> receipt = new LinkedHashMap<>();
		receipt.put("dia", row.get("rbu_day"));
		receipt.put("valorMf", ((Number) row.get("amount_mf")).longValue());
		receipt.put("valorFaiscas", faiscas(((Number) row.get("amount_mf")).longValue()));
		receipt.put("politica", row.get("policy_id"));
		receipt.put("ref", row.get("ledger_ref"));
		return receipt;
	}

	// ------------------------------------------------------------------ admin

	/**
	 * O painel do RBU: quantos são elegíveis hoje, quem foi e quem não foi pago por ciclo (o que
	 * falhou/pendente em destaque), a emissão projetada no mês e no ano, o que a reserva tem e o
	 * orçamento disponível.
	 */
	@Transactional(readOnly = true)
	public Map<String, Object> dashboard() {
		LocalDate today = clock.today();
		YearMonth month = YearMonth.from(today);
		RbuPolicy policy = store.currentPolicy(clock.now());
		Map<String, RbuEligibility> todayVerdicts = distributor.preview(today);
		Map<RbuEligibility, Integer> todayReasons = new EnumMap<>(RbuEligibility.class);
		todayVerdicts.values().forEach(v -> todayReasons.merge(v, 1, Integer::sum));
		long eligibleToday = todayReasons.getOrDefault(RbuEligibility.ELIGIBLE, 0);
		long committed = store.committedInMonth(month.toString());
		long paidMonth = store.paidInMonth(month.toString());
		long reserved = distributor.reserveBalance();
		List<RbuCycle> cycles = store.recentCycles(30);
		List<Map<String, Object>> pendingCycles = cycles.stream()
			.filter(c -> c.state() != RbuCycle.State.DONE)
			.map(RbuService::cycleView).toList();
		long paidToday = store.creditedUsers(today).size();

		Map<String, Object> view = new LinkedHashMap<>();
		view.put("hoje", today.toString());
		view.put("fuso", PlatformClock.ZONE.getId());
		view.put("politica", policyView(policy));
		view.put("valorDiarioMf", policy.dailyMf());
		view.put("valorDiarioFaiscas", faiscas(policy.dailyMf()));
		view.put("elegiveisHoje", eligibleToday);
		view.put("pagamentosHoje", paidToday);
		view.put("motivosHoje", todayReasons);
		view.put("orcamentoMf", policy.monthlyBudgetMf());
		view.put("comprometidoMf", committed);
		view.put("disponivelMf", Math.max(0, policy.monthlyBudgetMf() - committed));
		view.put("distribuidoNoMesMf", paidMonth);
		view.put("reservaMf", reserved);
		view.put("projecaoMensalMf", projecao(eligibleToday, policy.dailyMf(), 30));
		view.put("projecaoAnualMf", projecao(eligibleToday, policy.dailyMf(), 365));
		view.put("ciclosPendentes", pendingCycles);
		view.put("falhas", pendingCycles.size());
		view.put("ciclosRecentes", cycles.stream().map(RbuService::cycleView).toList());
				view.put("baseContas", accounts.countProfiles());
		return view;
	}

	/**
	 * Emissão projetada com a base de HOJE, como direito: dias do período × elegíveis × valor.
	 * Sem cotação: o valor projetado em faíscas não muda porque a cotação mudou.
	 */
	static long projecao(long elegiveis, long dailyMf, int dias) {
		return dailyMf * elegiveis * dias;
	}

	private static Map<String, Object> cycleView(RbuCycle cycle) {
		Map<String, Object> view = new LinkedHashMap<>();
		view.put("dia", cycle.day());
		view.put("estado", cycle.state().name());
		view.put("elegiveis", cycle.eligible());
		view.put("pagos", cycle.paid());
		view.put("naoPagos", cycle.waived());
		view.put("valorPorPessoaMf", cycle.amountPerUserMf());
		view.put("pagoMf", cycle.paidMf());
		view.put("faltandoMf", cycle.missingMf());
		view.put("politica", cycle.policyId());
		view.put("em", cycle.attemptedAt().toString());
		view.put("fechadoEm", cycle.finishedAt() == null ? null : cycle.finishedAt().toString());
		view.put("mensagem", cycle.message());
		return view;
	}

	private static Map<String, Object> policyView(RbuPolicy policy) {
		Map<String, Object> view = new LinkedHashMap<>();
		view.put("id", policy.id());
		view.put("revisao", policy.revision());
		view.put("valorDiarioMf", policy.dailyMf());
		view.put("valorDiarioFaiscas", faiscas(policy.dailyMf()));
		view.put("orcamentoMensalMf", policy.monthlyBudgetMf());
		view.put("nota", policy.note());
		view.put("alteradoPor", policy.changedBy());
		view.put("vigenteDesde", policy.effectiveAt().toString());
		return view;
	}

	/** O histórico de revisões (a mais nova primeiro). */
	@Transactional(readOnly = true)
	public List<Map<String, Object>> history() {
		store.ensureInitial(clock.now());
		return store.history().stream().map(RbuService::policyHistoryView).toList();
	}

	private static Map<String, Object> policyHistoryView(RbuPolicy policy) {
		Map<String, Object> view = policyView(policy);
		view.put("criadoEm", policy.createdAt().toString());
		return view;
	}

	/**
	 * Muda o valor diário e/ou o orçamento: publica uma REVISÃO NOVA com vigência AGORA. O que
	 * já foi pago não muda — cada crédito guarda o valor e a revisão da época. Nunca retroativo
	 * (um valor "para ontem" mudaria o passado, então vigora a partir de agora).
	 */
	@Transactional
	public Map<String, Object> changePolicy(long dailyMf, Long monthlyBudgetMf, String note, String adminId) {
		if (dailyMf <= 0) {
			throw new ApiException(400, "INVALID_RBU_VALUE", "O valor diário do RBU precisa ser positivo.");
		}
		RbuPolicy current = store.currentPolicy(clock.now());
		long budget = monthlyBudgetMf == null ? current.monthlyBudgetMf() : monthlyBudgetMf;
		java.time.Instant now = clock.now();
		RbuPolicy saved = store.publish(new RbuPolicy("rbu_policy_" + UUID.randomUUID().toString().replace("-", ""),
			dailyMf, budget, 0, note, adminId, now, now));
		audit.record(adminId, AUDIT_POLICY, RbuPolicy.RESERVE_ACCOUNT, "{\"revisao\":" + saved.revision()
			+ ",\"valorDiarioMf\":" + saved.dailyMf() + ",\"orcamentoMensalMf\":" + saved.monthlyBudgetMf() + "}");
		LOG.info("rbu_policy_changed revision={} daily_mf={} budget_mf={} by={}", saved.revision(),
			saved.dailyMf(), saved.monthlyBudgetMf(), adminId);
		return policyView(saved);
	}

	/** Fecha (ou retoma) um dia agora. O mesmo comando do cron; idempotente. */
	public Map<String, Object> closeDay(String day, String adminId) {
		LocalDate date = parseDay(day);
		RbuDistributor.DayOutcome outcome = distributor.closeDay(date);
		audit.record(adminId, "RBU_DAY_CLOSED", date.toString(), "{\"paid\":" + outcome.paid() + ",\"eligible\":"
			+ outcome.eligible() + ",\"state\":\"" + outcome.state().name() + "\"}");
		Map<String, Object> view = new LinkedHashMap<>();
		view.put("dia", outcome.day());
		view.put("fechado", outcome.closed());
		view.put("estado", outcome.state().name());
		view.put("elegiveis", outcome.eligible());
		view.put("pagos", outcome.paid());
		view.put("naoPagos", outcome.waived());
		view.put("motivos", outcome.reasons());
		return view;
	}

	/** Roda a recuperação inteira agora (o que o cron faz de madrugada). */
	public Map<String, Object> runRecovery(String adminId) {
		RbuDistributor.RunSummary summary = distributor.runRecovery();
		Map<String, Object> view = new LinkedHashMap<>();
		view.put("fechados", summary.closed().stream().map(d -> Map.of("dia", d.day(), "pagos", d.paid())).toList());
		view.put("pendentes", summary.pending());
		audit.record(adminId, "RBU_RECOVERY", RbuPolicy.RESERVE_ACCOUNT,
			"{\"closed\":" + summary.closed().size() + ",\"pending\":" + summary.pending().size() + "}");
		return view;
	}

	/** Quem receberia (e quem não) num dia, sem pagar nada. */
	@Transactional(readOnly = true)
	public Map<String, Object> preview(String day) {
		LocalDate date = parseDay(day);
		Map<String, RbuEligibility> verdicts = distributor.preview(date);
		Map<RbuEligibility, Integer> reasons = new EnumMap<>(RbuEligibility.class);
		verdicts.values().forEach(v -> reasons.merge(v, 1, Integer::sum));
		Map<String, Object> view = new LinkedHashMap<>();
		view.put("dia", date.toString());
		view.put("motivos", reasons);
		view.put("elegiveis", reasons.getOrDefault(RbuEligibility.ELIGIBLE, 0));
		view.put("custoMf", (long) reasons.getOrDefault(RbuEligibility.ELIGIBLE, 0) * store.currentPolicy(clock.now()).dailyMf());
		return view;
	}

	private static LocalDate parseDay(String day) {
		try {
			return LocalDate.parse(day);
		}
		catch (RuntimeException bad) {
			throw new ApiException(400, "INVALID_DAY", "Dia inválido; use AAAA-MM-DD.");
		}
	}
}