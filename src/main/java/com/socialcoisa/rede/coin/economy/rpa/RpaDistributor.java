package com.socialcoisa.rede.coin.economy.rpa;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.socialcoisa.rede.coin.application.CoinEconomyService;
import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.coin.domain.EmissionSource;
import com.socialcoisa.rede.coin.economy.PlatformClock;
import com.socialcoisa.rede.presence.application.port.out.PresenceRepository;

/**
 * O núcleo do RPA: abre o ciclo, pergunta a cada avaliador, escolhe pela regra
 * ({@link RpaSelection}), reserva o orçamento e paga cada título por emissão RESERVADA.
 *
 * <h2>Regras</h2>
 * <ul>
 *   <li><b>Um ledger só</b>: o pagamento é {@code rewardFromReserve} (código REWARD com origem
 *   RPA), o mesmo ledger de tudo; nenhuma recompensa ganha conta própria.</li>
 *   <li><b>Orçamento do ciclo</b>: o valor inteiro do ciclo sai do cofre para a reserva do RPA
 *   UMA vez ({@code rpa:<ciclo>}). O que não foi pago volta no fechamento
 *   ({@code rpa-sobra:<ciclo>}); o que for pago sai da reserva por título. Reserva e pagamentos
 *   nunca ficam inconsistentes: o fechamento recusa fechar se ainda houver reserva parada.</li>
 *   <li><b>Idempotência</b>: o ref do título é {@code rpa:<ciclo>:<domínio>:<origem>}; a chave
 *   única do ledger garante que a mesma contribuição nunca paga duas vezes (nem se o ciclo for
 *   recalculado).</li>
 *   <li><b>Candidatos registrados</b>: cada contribuição vira uma linha (paga ou recusada com o
 *   motivo), com a justificativa e os sinais. Nada aparece pago sem a linha que explica.</li>
 *   <li><b>Anti-duplicação e auto-interação</b>: {@link RpaRisk} marca ping-pong, auto-interação,
 *   volume em bloco e domínio fabricado; o score abaixo do piso é recusado.</li>
 *   <li><b>Fuso</b>: o ciclo é o de São Paulo ({@link PlatformClock#ZONE}).</li>
 * </ul>
 */
@Service
public class RpaDistributor {

	private static final Logger LOG = LoggerFactory.getLogger(RpaDistributor.class);

	private final RpaStore store;
	private final CoinService coins;
	private final CoinEconomyService economy;
	private final PresenceRepository presence;
	private final PlatformClock clock;
	private final long budgetTreasuryBps;
	private final long budgetFloorMf;
	private final long budgetCeilingMf;
	private final List<RpaDomainEvaluator> evaluators;
	private final TransactionTemplate payments;
	private final boolean enabled;
	/**
	 * Uma execução por vez. O comando manual do admin espera a execução da vez terminar (as duas
	 * calculam o MEIO com atraso: uma reserva lida antes do primeiro pagamento da outra diz que o
	 * ciclo está vazio). O agendamento não espera: se o ciclo já está rodando, pula a vez.
	 */
	private final ReentrantLock running = new ReentrantLock();

	public RpaDistributor(RpaStore store, CoinService coins, CoinEconomyService economy, PresenceRepository presence,
			PlatformClock clock, List<RpaDomainEvaluator> evaluators,
			org.springframework.transaction.PlatformTransactionManager transactionManager,
			@Value("${rede.coin.rpa.enabled:true}") boolean enabled,
			@Value("${rede.coin.rpa.budget-treasury-bps:25}") long budgetTreasuryBps,
			@Value("${rede.coin.rpa.budget-floor-mf:2000000}") long budgetFloorMf,
			@Value("${rede.coin.rpa.budget-ceiling-mf:20000000}") long budgetCeilingMf) {
		this.store = store;
		this.coins = coins;
		this.economy = economy;
		this.presence = presence;
		this.clock = clock;
		this.budgetTreasuryBps = Math.max(0, budgetTreasuryBps);
		this.budgetFloorMf = Math.max(1, budgetFloorMf);
		this.budgetCeilingMf = Math.max(this.budgetFloorMf, budgetCeilingMf);
		this.evaluators = List.copyOf(evaluators);
		this.enabled = enabled;
		this.payments = new TransactionTemplate(transactionManager);
		this.payments.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
	}

	/** O resultado de calcular um ciclo. */
	public record CycleOutcome(String cycleId, boolean settled, long budgetMf, long reservedMf, long distributedMf,
			long redistributedMf, int paid, int rejected, Map<String, Long> perDomain) {
	}

	/** Avaliadores registrados (o painel do admin mostra quais domínios existem). */
	public List<RpaDomain> domains() {
		List<RpaDomain> domains = new ArrayList<>();
		for (RpaDomainEvaluator evaluator : evaluators) {
			domains.add(evaluator.domain());
		}
		return domains;
	}

	/**
	 * O ciclo que termina hoje: os 7 dias ANTERIORES a hoje (inclusive ontem). Calculado às 00:00
	 * de São Paulo, tem todos os títulos do período e nada pela metade.
	 */
	public String currentCycleId() {
		LocalDate first = clock.today().minusDays(RpaStore.CYCLE_DAYS);
		return cycleId(first);
	}

	/** "2026-11-30" → "rpa-2026W49" (o ano + a semana ISO do primeiro dia do ciclo). */
	static String cycleId(LocalDate firstDay) {
		int week = firstDay.get(java.time.temporal.WeekFields.ISO.weekOfWeekBasedYear());
		int year = firstDay.get(java.time.temporal.WeekFields.ISO.weekBasedYear());
		return String.format("rpa-%dW%02d", year, week);
	}

	/**
	 * Calcula o ciclo do dia de hoje. Idempotente: um ciclo já calculado não é refeito (as
	 * contribuições novas entrariam no próximo); uma falha no meio deixa o ciclo aberto, e a
	 * próxima execução recomeça do zero (o ref do ledger barra pagamento repetido).
	 */
	public CycleOutcome runOnce() {
		if (!enabled) {
			return null;
		}
		if (!running.tryLock()) {
			return null;
		}
		try {
			return settle(currentCycleId());
		}
		finally {
			running.unlock();
		}
	}

	/** Calcula um ciclo específico (comando do admin e dos testes). */
	public CycleOutcome settle(String cycleId) {
		running.lock();
		try {
			return settleOnce(cycleId);
		}
		finally {
			running.unlock();
		}
	}

	private CycleOutcome settleOnce(String cycleId) {
		if (store.isSettled(cycleId)) {
			RpaStore.CycleRow done = store.cycle(cycleId).orElseThrow();
			return outcome(done, 0, 0, Map.of());
		}
		Instant now = clock.now();
		RpaParams params = activeParams();
		RpaStore.CycleRow cycle = store.current().filter(c -> c.id().equals(cycleId))
			.orElseGet(() -> store.cycle(cycleId).orElseGet(() -> store.open(cycleId, params.cycleBudgetMf(), now)));
		if ("OPEN".equals(cycle.state()) && store.cycle(cycleId).map(RpaStore.CycleRow::reservedMf).orElse(0L) > 0) {
			// Execução anterior parou no meio: o cálculo é refeito do zero; o ledger (e o ref de
			// cada título) continua sendo o que barra pagamento repetido.
			store.resetUnsettled(cycleId);
		}

		LocalDate toDay = clock.today();
		Instant to = toDay.atStartOfDay(PlatformClock.ZONE).toInstant();
		Instant from = to.minus(RpaStore.CYCLE_DAYS, ChronoUnit.DAYS);
		RpaDomainEvaluator.RpaWindow window = new RpaDomainEvaluator.RpaWindow(from, to);
		java.util.Set<String> active = presence.usersSeenBetween(toDay.minusDays(RpaStore.CYCLE_DAYS), toDay);

		// Sinais de risco por domínio (ping-pong, auto-interação, bloco, domínio fabricado): o
		// avaliador descreve o contexto; o resultado entra no sinal e no registro do candidato.
		List<RpaSelection.Entry> entries = new ArrayList<>();
		for (RpaDomainEvaluator evaluator : evaluators) {
			List<RpaDomainEvaluator.Contribution> contributions = evaluator.evaluate(window);
			Map<String, RpaRisk.Signal> context = new LinkedHashMap<>();
			for (RpaDomainEvaluator.Contribution c : contributions) {
				if (!active.contains(c.authorId())) {
					continue;
				}
				RpaDomainEvaluator.Signal s = c.context();
				context.put(c.originId(), new RpaRisk.Signal(s.authorId(), s.interactedAuthors(),
					s.createdAtEpochSecond(), s.sameAuthorShare()));
			}
			Map<String, RpaRisk.Verdict> verdicts = RpaRisk.evaluate(context);
			for (RpaDomainEvaluator.Contribution c : contributions) {
				RpaRisk.Verdict verdict = verdicts.getOrDefault(c.originId(),
					new RpaRisk.Verdict(c.authorId(), c.selfInduced(), ""));
				int score = c.score();
				boolean fabricated = verdict.signals().contains("DOMINIO_FABRICADO");
				if (fabricated) {
					score = Math.min(score, RpaRisk.FABRICATED_SCORE);
				}
				boolean risky = c.selfInduced() || verdict.selfInduced() || fabricated;
				entries.add(new RpaSelection.Entry(evaluator.domain(), c.originId(), c.authorId(), score,
					c.justification(), c.signals(), risky));
			}
		}
		RpaSelection.Outcome selection = RpaSelection.select(params, entries);

		// Reserva do ciclo inteiro: uma vez, idempotente por ref.
		long budget = cycle.budgetMf() > 0 ? cycle.budgetMf() : params.cycleBudgetMf();
		coins.reserve(RpaStore.RESERVE_ACCOUNT, budget, "rpa:" + cycleId, "Reserva do RPA do ciclo " + cycleId);
		store.reserve(cycleId, budget);
		for (Map.Entry<RpaDomain, Long> domainBudget : RpaSelection.budgets(params).entrySet()) {
			if (store.domainBudgets(cycleId).stream().noneMatch(d -> d.domain().equals(domainBudget.getKey().name()))) {
				store.initDomainBudget(cycleId, domainBudget.getKey().name(), domainBudget.getValue());
			}
		}

		int paid = 0;
		long redistributed = 0;
		for (RpaSelection.Decision decision : selection.selected()) {
			String ref = "rpa:" + cycleId + ":" + decision.entry().domain().slug() + ":" + decision.entry().originId();
			if (coins.hasReward(ref)) {
				// Pago numa execução anterior incompleta (o ledger lembra; o cálculo foi refeito):
				// registra a decisão e o gasto do domínio sem lançar de novo.
				store.recordCandidate(cycleId, decision, ref, "PAID", now);
				store.spendDomain(cycleId, decision.entry().domain().name(), decision.amountMf());
				paid++;
				continue;
			}
			try {
				// O creditado e a decisão entram na MESMA transação: pagamento sem título registrado
				// (ou o contrário) não existe.
				payments.executeWithoutResult(status -> payOne(cycleId, decision, ref, now));
				paid++;
			}
			catch (RuntimeException failure) {
				LOG.warn("rpa_payment_failed cycle={} ref={} error={}", cycleId, ref, failure.getClass().getSimpleName());
				store.recordCandidate(cycleId, decision, ref, "FAILED", now);
			}
		}
		for (RpaSelection.Decision decision : selection.rejected()) {
			String ref = "rpa:" + cycleId + ":" + decision.entry().domain().slug() + ":" + decision.entry().originId();
			if (store.candidateByRef(ref).isEmpty()) {
				store.recordCandidate(cycleId, decision, ref, "REJECTED", now);
			}
		}

		Map<String, Long> perDomain = new LinkedHashMap<>();
		long distributed = 0;
		for (RpaStore.DomainBudgetRow row : store.domainBudgets(cycleId)) {
			RpaDomain domain = RpaDomain.of(row.domain());
			long spent = selection.domainSpent().getOrDefault(domain, 0L);
			long left = selection.domainLeft().getOrDefault(domain, 0L);
			if (left > 0) {
				// O domínio não usou o orçamento inteiro: a sobra foi redistribuída na seleção.
				store.unusedDomain(cycleId, row.domain(), left);
				redistributed += left;
			}
			perDomain.put(row.domain(), spent);
			distributed += spent;
		}
		store.settled(cycleId, distributed, redistributed);
		LOG.info("rpa_cycle_settled cycle={} paid={} rejected={} distributed_mf={}", cycleId, paid,
			selection.rejected().size(), distributed);
		RpaStore.CycleRow settled = store.cycle(cycleId).orElse(cycle);
		return outcome(settled, paid, selection.rejected().size(), perDomain);
	}

	/**
	 * Fecha um ciclo calculado: confere que a reserva inteira foi distribuída e devolve o que sobrou
	 * à tesouraria. Recusa fechar um ciclo que ainda pode pagar (não distribuído).
	 */
	public RpaStore.CycleRow close(String cycleId, String adminId) {
		RpaStore.CycleRow cycle = store.cycle(cycleId).orElseThrow(() -> new com.socialcoisa.rede.shared.web.ApiException(
			404, "RPA_CYCLE_NOT_FOUND", "Ciclo não encontrado: " + cycleId + "."));
		if ("CLOSED".equals(cycle.state())) {
			return cycle;
		}
		if (!"SETTLED".equals(cycle.state())) {
			throw new com.socialcoisa.rede.shared.web.ApiException(409, "RPA_CYCLE_NOT_SETTLED",
				"Calcule o ciclo antes de fechá-lo.");
		}
		long leftover = cycle.reservedMf() - cycle.distributedMf();
		if (leftover > 0) {
			coins.release(RpaStore.RESERVE_ACCOUNT, leftover, "rpa-sobra:" + cycleId);
		}
		store.close(cycleId, cycle.reservedMf(), cycle.distributedMf(), adminId, clock.now());
		return store.cycle(cycleId).orElse(cycle);
	}

	private void payOne(String cycleId, RpaSelection.Decision decision, String ref, Instant now) {
		coins.grantFromReserve(RpaStore.RESERVE_ACCOUNT, decision.entry().userId(), decision.amountMf(), ref,
			titleMessage(cycleId, decision.entry(), decision.amountMf()), EmissionSource.RPA);
		store.recordCandidate(cycleId, decision, ref, "PAID", now);
		store.spendDomain(cycleId, decision.entry().domain().name(), decision.amountMf());
	}

	private static String titleMessage(String cycleId, RpaSelection.Entry entry, long amountMf) {
		return "RPA " + cycleId + " — " + entry.domain().slug() + " (" + entry.originId() + ")";
	}

	/** Orçamento padrão = 0,25% do cofre por semana (piso/teto); admin pode sobrescrever nos parâmetros. */
	private RpaParams activeParams() {
		RpaParams stored = store.params();
		if (store.paramsCustomized()) {
			return stored;
		}
		long treasury = Math.max(0, economy.treasuryBalanceMf());
		long budget = Math.max(budgetFloorMf,
			Math.min(budgetCeilingMf, treasury * budgetTreasuryBps / 10_000));
		long base = Math.max(1, budget / 20);
		return new RpaParams(budget, base, stored.minScore(), stored.defaultMaxTitlesPerUser(), stored.perDomain());
	}

	private static CycleOutcome outcome(RpaStore.CycleRow row, int paid, int rejected, Map<String, Long> perDomain) {
		return new CycleOutcome(row.id(), "SETTLED".equals(row.state()) || "CLOSED".equals(row.state()), row.budgetMf(),
			row.reservedMf(), row.distributedMf(), row.redistributedMf(), paid, rejected, perDomain);
	}
}