package com.socialcoisa.rede.coin.economy.rbu;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.coin.domain.EmissionSource;
import com.socialcoisa.rede.coin.economy.PlatformClock;
import com.socialcoisa.rede.moderation.adapters.out.persistence.UserSanctionJpaEntity;
import com.socialcoisa.rede.profile.adapters.out.persistence.UserProfileJpaEntity;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * A Renda Básica Universal diária.
 *
 * <h2>Regras</h2>
 * <ul>
 *   <li><b>Direito, não engajamento</b>: é pago a todos os elegíveis do dia, mesmo sem login.</li>
 *   <li><b>Um pagamento por (usuário, dia)</b>: a chave única de {@code coin_rbu_credits} e o ref
 *   {@code rbu:<usuário>:<dia>} no ledger (idempotente por conta). Uma falha entre o crédito e o
 *   registro é corrigida pela próxima execução, que reconhece o ref já pago.</li>
 *   <li><b>Dia inteiro ou nada, decidido no PLANEJAMENTO</b>: antes de pagar, o dia é medido (quem
 *   é elegível e quanto custa). Se o orçamento do mês não cobre TODO o dia, ninguém é pago e o dia
 *   fica INSUFFICIENT — registrado, alertado no log e no painel do admin. Sem corte silencioso nem
 *   redução do valor. Depois do aceite, o valor é <b>reservado</b> (a conta de reserva do RBU) e o
 *   dia passa a RUNNING: só então os pagamentos começam.</li>
 *   <li><b>Recuperação</b> sem duplicar: a execução varre os últimos dias (padrão 7), retoma
 *   dias RUNNING (falha parcial) e nunca paga de novo um dia DONE.</li>
 *   <li><b>Execução única</b>: lock no processo + chave primária do dia (INSERT único).</li>
 *   <li><b>Falha parcial</b>: cada lote de {@link PlatformClock#BATCH} contas é uma transação
 *   própria; um lote que falha não impede os outros, o que foi pago fica no ledger, o dia NÃO é
 *   marcado como fechado e a execução seguinte paga só o que falta.</li>
 *   <li><b>Conta bloqueada no meio do dia</b>: quem foi suspenso/banido entre o planejamento e o
 *   pagamento não recebe naquele instante; o valor fica na reserva e é devolvido à tesouraria no
 *   fechamento do dia (a reserva não vira crédito de ninguém sem direito).</li>
 *   <li><b>Fuso</b>: o dia é o de São Paulo ({@link PlatformClock#ZONE}), o mesmo da presença.</li>
 * </ul>
 */
@Service
public class RbuDistributor {

	private static final Logger LOG = LoggerFactory.getLogger(RbuDistributor.class);

	private final RbuStore store;
	private final SpringDataRbuAccounts accounts;
	private final RbuEligibilityPolicy eligibility;
	private final CoinService coins;
	private final PlatformClock clock;
	private final int recoveryDays;
	private final boolean enabled;

	/** Lock por processo (o banco também tem a chave do dia; este evita duas threads brigando). */
	private final ReentrantLock running = new ReentrantLock();

	public RbuDistributor(RbuStore store, SpringDataRbuAccounts accounts, RbuEligibilityPolicy eligibility,
			CoinService coins, PlatformClock clock, @Value("${rede.coin.rbu.enabled:true}") boolean enabled,
			@Value("${rede.coin.rbu.recovery-days:7}") int recoveryDays) {
		this.store = store;
		this.accounts = accounts;
		this.eligibility = eligibility;
		this.coins = coins;
		this.clock = clock;
		this.enabled = enabled;
		this.recoveryDays = Math.max(1, Math.min(recoveryDays, 31));
	}

	/** O resultado de tentar fechar um dia. */
	public record DayOutcome(String day, boolean closed, RbuCycle.State state, int eligible, int paid, int waived,
			Map<RbuEligibility, Integer> reasons) {
	}

	/** Uma execução: os dias fechados agora e os que continuam pendentes. */
	public record RunSummary(List<DayOutcome> closed, List<String> pending) {
	}

	/** Fecha os dias que já terminaram e não foram fechados (hoje e os últimos `recovery-days`). */
	public RunSummary runRecovery() {
		if (!enabled) {
			return new RunSummary(List.of(), List.of());
		}
		if (!running.tryLock()) {
			return new RunSummary(List.of(), List.of("outra_execucao"));
		}
		try {
			store.ensureInitial(clock.now());
			List<DayOutcome> closed = new ArrayList<>();
			List<String> pending = new ArrayList<>();
			LocalDate today = clock.today();
			for (LocalDate day = today.minusDays(recoveryDays - 1L); !day.isAfter(today); day = day.plusDays(1)) {
				RbuCycle.State state = store.cycle(day).map(RbuCycle::state).orElse(null);
				if (state == RbuCycle.State.DONE) {
					continue;
				}
				DayOutcome outcome = closeDay(day);
				if (outcome.closed()) {
					closed.add(outcome);
					continue;
				}
				pending.add(day.toString());
				if (outcome.state() == RbuCycle.State.INSUFFICIENT) {
					// O orçamento do mês acabou: os dias seguintes do MESMO mês também não fecham.
					YearMonth month = YearMonth.from(day);
					for (LocalDate later = day.plusDays(1); !later.isAfter(today)
							&& YearMonth.from(later).equals(month); later = later.plusDays(1)) {
						pending.add(later.toString());
					}
					break;
				}
			}
			return new RunSummary(closed, pending);
		}
		finally {
			running.unlock();
		}
	}

	/** Comando do admin (e dos testes): tenta fechar UM dia específico. */
	public DayOutcome closeDay(LocalDate day) {
		if (day.isAfter(clock.today())) {
			throw new ApiException(400, "RBU_FUTURE_DAY", "Não dá para pagar o RBU de um dia que ainda não aconteceu.");
		}
		store.ensureInitial(clock.now());
		RbuPolicy policy = store.currentPolicy(clock.now());
		long amountPerUser = policy.dailyMf();
		long remainingBudget = policy.monthlyBudgetMf() - store.committedInMonth(YearMonth.from(day).toString());
		Instant now = clock.now();
		RbuCycle existing = store.cycle(day).orElse(null);

		// A varredura do dia serve para PLANEJAR (quem é elegível e quanto custa).
		Set<String> credited = store.creditedUsers(day);
		List<String> planned = new ArrayList<>();
		Map<RbuEligibility, Integer> reasons = new EnumMap<>(RbuEligibility.class);
		String cursor = "";
		while (true) {
			List<UserProfileJpaEntity> page = accounts.allAfter(cursor, PageRequest.of(0, PlatformClock.BATCH));
			if (page.isEmpty()) {
				break;
			}
			Map<String, UserSanctionJpaEntity> sanctions = activeSanctions(page);
			for (UserProfileJpaEntity profile : page) {
				RbuEligibility verdict = eligibility.evaluate(snapshot(profile, sanctions), day);
				reasons.merge(verdict, 1, Integer::sum);
				if (verdict.payable() && !credited.contains(profile.id())) {
					planned.add(profile.id());
				}
			}
			cursor = page.get(page.size() - 1).id();
		}

		// Dia inteiro ou nada: o orçamento tem que cobrir TODOS os que faltam pagar neste dia. A falta
		// só se registra se o ciclo não existe ou já estava INSUFFICIENT: uma execução concorrente que
		// reivindicou o ciclo (RUNNING) pode já estar pagando, e o orçamento lido antes do primeiro
		// crédito dela não diz mais nada — `finish` também não desfaz um DONE.
		long needed = amountPerUser * planned.size();
		if (needed > remainingBudget && (existing == null || existing.state() == RbuCycle.State.INSUFFICIENT)) {
			registerInsufficient(day, policy, planned.size(), needed - Math.max(0, remainingBudget), now);
			return new DayOutcome(day.toString(), false, RbuCycle.State.INSUFFICIENT, planned.size(), 0,
				planned.size(), reasons);
		}
		if (existing == null || existing.state() == RbuCycle.State.INSUFFICIENT) {
			store.claimCycle(day, planned.size(), amountPerUser, 0, policy.id(), now);
			existing = store.cycle(day).orElse(null);
		}
		if (existing != null && existing.state() == RbuCycle.State.DONE) {
			return new DayOutcome(day.toString(), true, RbuCycle.State.DONE, existing.eligible(), existing.paid(),
				existing.waived(), reasons);
		}

		// 1) Reserva: o valor do dia sai do cofre ANTES do primeiro crédito. Se a reserva falhar,
		//    não houve nenhum pagamento e o dia vai para INSUFFICIENT (a próxima execução tenta de
		//    novo). "Sem emissão sem lastro contábil" fica literalmente certo aqui.
		try {
			reserve(day, needed);
		}
		catch (RuntimeException reserveFailed) {
			LOG.error("rbu_reserve_failed day={} needed_mf={} error={}", day, needed, reserveFailed.toString());
			store.finish(RbuCycle.running(day.toString(), planned.size(), amountPerUser, needed, policy.id(), now)
				.insufficient("Sem lastro para reservar o dia: " + reserveFailed.getMessage(), clock.now()));
			return new DayOutcome(day.toString(), false, RbuCycle.State.INSUFFICIENT, planned.size(), 0,
				planned.size(), reasons);
		}

		// 2) Pagamento em lotes (uma transação por lote, em CoinService):
		//    reserva → conta, com o vínculo do crédito no mesmo commit.
		List<String> toPay = candidatesToPay(day, planned);
		int paidNow = 0;
		int failedBatches = 0;
		for (int start = 0; start < toPay.size(); start += PlatformClock.BATCH) {
			List<String> batch = toPay.subList(start, Math.min(toPay.size(), start + PlatformClock.BATCH));
			try {
				paidNow += payBatch(day, batch, amountPerUser, policy.id());
			}
			catch (RuntimeException failure) {
				failedBatches++;
				LOG.error("rbu_batch_failed day={} batch_start={} error={}", day, start, failure.toString());
			}
		}
		int totalPaid = Math.min(planned.size(), store.creditedUsers(day).size());
		int waived = Math.max(0, planned.size() - totalPaid);
		RbuCycle closing = new RbuCycle(day.toString(), RbuCycle.State.RUNNING, planned.size(), totalPaid, waived,
			amountPerUser, amountPerUser * totalPaid, 0, policy.id(), now, null, null);
		if (failedBatches > 0) {
			store.finish(closing.insufficient("Falha parcial: " + failedBatches
				+ " lote(s) não foram pagos; a próxima execução completa o dia.", clock.now()));
			return new DayOutcome(day.toString(), false, RbuCycle.State.RUNNING, planned.size(), totalPaid, waived,
				reasons);
		}
		// O dia fechou com menos gente do que a reserva previa (suspensão/exclusão no meio): o
		// valor não pago volta do RBU para a tesouraria.
		if (waived > 0) {
			long unusedMf = amountPerUser * waived;
			try {
				coins.release(RbuPolicy.RESERVE_ACCOUNT, unusedMf, "rbu-liberacao:" + day);
			}
			catch (RuntimeException releaseFailed) {
				LOG.warn("rbu_release_failed day={} unused_mf={} error={}", day, unusedMf, releaseFailed.toString());
			}
		}
		store.finish(closing.done(totalPaid, waived, amountPerUser * totalPaid, clock.now()));
		if (store.done(day) && waived > 0) {
			// O DONE gravado é de outra execução (a nossa chegou depois): a sobra que ela esperava
			// continua reservada, então devolvemos o que ela não pagou pelo mesmo motivo.
			long unusedMf = amountPerUser * waived;
			try {
				coins.release(RbuPolicy.RESERVE_ACCOUNT, unusedMf, "rbu-liberacao:" + day);
			}
			catch (RuntimeException releaseFailed) {
				LOG.warn("rbu_release_failed day={} unused_mf={} error={}", day, unusedMf, releaseFailed.toString());
			}
		}
		LOG.info("rbu_day_closed day={} eligible={} paid={} waived={} paid_mf={}", day, planned.size(), totalPaid,
			waived, amountPerUser * totalPaid);
		return new DayOutcome(day.toString(), true, RbuCycle.State.DONE, planned.size(), totalPaid, waived, reasons);
	}

	/** Quem ainda vai receber hoje: os sem crédito, conferidos de novo contra a sanção na hora de pagar. */
	private List<String> candidatesToPay(LocalDate day, List<String> planned) {
		Set<String> credited = store.creditedUsers(day);
		List<String> result = new ArrayList<>();
		for (String userId : planned) {
			if (credited.contains(userId)) {
				continue;
			}
			if (accounts.activeSanctionCount(userId) > 0) {
				continue;
			}
			result.add(userId);
		}
		return result;
	}

	/** Reserva o valor do dia (sai do cofre para a conta de reserva do RBU). */
	public void reserve(LocalDate day, long amountMf) {
		if (amountMf > 0) {
			coins.reserve(RbuPolicy.RESERVE_ACCOUNT, amountMf, "rbu:" + day,
				"Reserva do RBU de " + RbuStore.display(day));
		}
	}

	/** Preview para o admin: quem pode receber no dia e por quê, sem reservar nem pagar nada. */
	public Map<String, RbuEligibility> preview(LocalDate day) {
		Map<String, RbuEligibility> verdicts = new LinkedHashMap<>();
		String cursor = "";
		while (true) {
			List<UserProfileJpaEntity> page = accounts.allAfter(cursor, PageRequest.of(0, PlatformClock.BATCH));
			if (page.isEmpty()) {
				break;
			}
			Map<String, UserSanctionJpaEntity> sanctions = activeSanctions(page);
			for (UserProfileJpaEntity profile : page) {
				verdicts.put(profile.id(), eligibility.evaluate(snapshot(profile, sanctions), day));
			}
			cursor = page.get(page.size() - 1).id();
		}
		return verdicts;
	}

	/** A reserva do RBU: o que saiu do cofre e ainda não foi distribuído. */
	public long reserveBalance() {
		return coins.balance(RbuPolicy.RESERVE_ACCOUNT);
	}

	private void registerInsufficient(LocalDate day, RbuPolicy policy, int eligible, long missing, Instant now) {
		RbuCycle insufficient = RbuCycle.running(day.toString(), eligible, policy.dailyMf(), missing, policy.id(),
			now).insufficient(missing, "Orçamento do mês insuficiente para " + eligible + " pessoas: faltam "
				+ RbuStore.faiscas(missing) + " faíscas. Nada foi pago; o dia fica pendente.", now);
		if (store.claimCycle(day, eligible, policy.dailyMf(), missing, policy.id(), now)
				|| store.cycle(day).map(c -> c.state() == RbuCycle.State.INSUFFICIENT).orElse(false)) {
			store.finish(insufficient);
		}
		LOG.error("rbu_insufficient day={} eligible={} missing_mf={} budget_mf={}", day, eligible, missing,
			policy.monthlyBudgetMf());
	}

	/**
	 * Um lote = uma transação (tudo ou nada), aberta pelo {@code CoinService.rewardFromReserve}:
	 * o crédito e o registro do recibo entram no mesmo commit, então não existe "pago sem recibo"
	 * nem "recibo sem pago". Devolve quantos foram pagos nesta chamada.
	 */
	private int payBatch(LocalDate day, List<String> batch, long amountPerUser, String policyId) {
		int paid = 0;
		for (String userId : batch) {
			String ref = "rbu:" + userId + ":" + day;
			if (store.alreadyCredited(userId, day)) {
				continue;
			}
			coins.rewardFromReserve(RbuPolicy.RESERVE_ACCOUNT, userId, amountPerUser, ref,
				"Renda Básica Universal — " + RbuStore.display(day), EmissionSource.RBU,
				() -> store.recordCredit(userId, day, amountPerUser, policyId, ref, clock.now()));
			paid++;
		}
		return paid;
	}

	private Map<String, UserSanctionJpaEntity> activeSanctions(List<UserProfileJpaEntity> page) {
		Map<String, UserSanctionJpaEntity> sanctions = new HashMap<>();
		for (UserSanctionJpaEntity sanction : accounts
				.activeSanctions(page.stream().map(UserProfileJpaEntity::id).toList())) {
			sanctions.put(sanction.userId(), sanction);
		}
		return sanctions;
	}

	private static RbuEligibilityPolicy.AccountSnapshot snapshot(UserProfileJpaEntity profile,
			Map<String, UserSanctionJpaEntity> sanctions) {
		UserSanctionJpaEntity sanction = sanctions.get(profile.id());
		return new RbuEligibilityPolicy.AccountSnapshot(profile.toDomain(),
			sanction == null ? null : sanction.toDomain());
	}
}