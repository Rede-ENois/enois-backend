package com.socialcoisa.rede.coin.economy.rbu;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.socialcoisa.rede.coin.economy.PlatformClock;

/**
 * Acesso às tabelas do RBU ({@code coin_rbu_*}) com SQL direto: são linhas de controle com
 * chaves naturais (dia, usuário+dia), e o que importa no RBU é a TRANSAÇÃO de cada lote, não
 * um grafo de entidades. Nada aqui mexe em saldo — quem credita é o {@code CoinService.reward}.
 */
@Component
public class RbuStore {

	private final JdbcTemplate jdbc;
	private final long initialMonthlyBudgetMf;
	private final Clock clock;
	private final int maxAutoPerDay;
	private final TransactionTemplate writeAuto;

	/** O default do TETO mensal da revisão inicial vem da configuração (o valor diário, não). */
	@org.springframework.beans.factory.annotation.Autowired
	public RbuStore(JdbcTemplate jdbc, Clock clock,
			@org.springframework.beans.factory.annotation.Value("${rede.coin.rbu.monthly-budget-mf:"
				+ RbuPolicy.DEFAULT_MONTHLY_BUDGET_MF + "}") long initialMonthlyBudgetMf,
			@org.springframework.beans.factory.annotation.Value("${rede.coin.rbu.dynamic.max-inserts-per-day:2}")
			int maxAutoPerDay, PlatformTransactionManager transactionManager) {
		this(jdbc, clock, initialMonthlyBudgetMf, maxAutoPerDay, writeTemplate(transactionManager));
	}

	/** Sem gerenciador de transação (testes que só leem): a escrita roda na transação do chamador. */
	public RbuStore(JdbcTemplate jdbc, Clock clock, long initialMonthlyBudgetMf, int maxAutoPerDay) {
		this(jdbc, clock, initialMonthlyBudgetMf, maxAutoPerDay, (TransactionTemplate) null);
	}

	/**
	 * O painel e o recibo leem em {@code @Transactional(readOnly = true)} e ainda assim a revisão
	 * automática é publicada ali (o "auto" que o painel mostra). No MariaDB a escrita nessa
	 * transação é recusada ("Cannot execute statement in a READ ONLY transaction"); a transação
	 * própria de escrita (REQUIRES_NEW) tira a gravação da leitura do chamador. Sem gerenciador
	 * (null), a escrita roda na transação do chamador.
	 */
	private static TransactionTemplate writeTemplate(PlatformTransactionManager manager) {
		if (manager == null) {
			return null;
		}
		TransactionTemplate template = new TransactionTemplate(manager);
		template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		return template;
	}

	private RbuStore(JdbcTemplate jdbc, Clock clock, long initialMonthlyBudgetMf, int maxAutoPerDay,
			TransactionTemplate writeAuto) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.initialMonthlyBudgetMf = initialMonthlyBudgetMf;
		this.maxAutoPerDay = Math.max(1, maxAutoPerDay);
		this.writeAuto = writeAuto;
	}

	// ------------------------------------------------------------------ política

	/**
	 * A revisão vigente: a inicial é gravada pela migração V396; se ninguém publicou nada depois,
	 * devolve a inicial (em memória), para o RBU nunca ficar sem parâmetro.
	 */
	public RbuPolicy currentPolicy(Instant now) {
		List<RbuPolicy> all = jdbc.query("select * from coin_rbu_policy where effective_at <= ? "
			+ "order by revision desc, effective_at desc", RbuStore::policy, java.sql.Timestamp.from(now));
		return all.isEmpty() ? RbuPolicy.initial(now, initialMonthlyBudgetMf) : all.get(0);
	}

	/** O histórico completo de revisões (a mais nova primeiro). */
	public List<RbuPolicy> history() {
		return jdbc.query("select * from coin_rbu_policy order by revision desc", RbuStore::policy);
	}

	/**
	 * Publica uma revisão nova (revision = maior + 1). O passado não é tocado. Devolve a revisão
	 * GRAVADA (com o número que a tabela atribuiu); quando outra gravação pegou o mesmo número
	 * antes, a corrida é resolvida pela {@link #currentPolicy} — e nesse caso a leitura é do fim do
	 * dia da gravação, para que o arredondamento de segundo do {@code effective_at} não esconda a
	 * revisão da outra execução.
	 */
	public RbuPolicy publishNew(RbuPolicy next) {
		ensureInitial(next.createdAt());
		return insertNew(next, saved -> currentPolicy(saved.createdAt().atZone(PlatformClock.ZONE).toLocalDate()
			.plusDays(1).atStartOfDay(PlatformClock.ZONE).toInstant()));
	}

	/**
	 * Grava a revisão AUTOMÁTICA. O id {@code auto} é único na tabela: antes de inserir, a revisão
	 * automática ANTERIOR é aposentada no histórico (id {@code auto@<revisão>}) — ela continua
	 * visível e referenciada pelos créditos/ciclos que a usaram, e a vigente é sempre a {@code auto}.
	 */
	private RbuPolicy publishAuto(RbuPolicy next) {
		return inWriteTransaction(() -> {
			ensureInitial(next.createdAt());
			jdbc.update("update coin_rbu_policy set id = concat(id, '@', revision) where id = ?", RbuPolicy.AUTO_ID);
			// Gravada: é a revisão `auto` que a próxima publicação aposenta.
			return insertNew(next, auto -> auto);
		});
	}

	private RbuPolicy inWriteTransaction(java.util.function.Supplier<RbuPolicy> work) {
		return writeAuto == null ? work.get() : writeAuto.execute(status -> work.get());
	}

	/**
	 * Grava a revisão e devolve a que ficou no banco. A atribuída aqui é a que foi gravada; a
	 * releitura só acontece quando o insert perde a corrida do número de revisão — e é pela CHAVE
	 * (o id é único na tabela), nunca pela busca da vigente no instante exato: {@code effective_at}
	 * e {@code created_at} são {@code timestamp} e arredondam a fração (MariaDB corta abaixo de
	 * 1 s), então "o vigente para o instante X" pode ser a revisão anterior à que acabou de entrar.
	 */
	private RbuPolicy insertNew(RbuPolicy next, java.util.function.Function<RbuPolicy, RbuPolicy> lostRace) {
		Integer max = jdbc.queryForObject("select coalesce(max(revision), -1) from coin_rbu_policy", Integer.class);
		int revision = (max == null ? -1 : max) + 1;
		RbuPolicy saved = new RbuPolicy(next.id(), next.dailyMf(), next.monthlyBudgetMf(), revision, next.note(),
			next.changedBy(), next.effectiveAt(), next.createdAt(), next.origin(), next.basisJson());
		try {
			jdbc.update("insert into coin_rbu_policy (id, daily_mf, monthly_budget_mf, revision, note, changed_by, "
				+ "effective_at, created_at, origin, basis_json) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", saved.id(),
				saved.dailyMf(), saved.monthlyBudgetMf(), saved.revision(), saved.note(), saved.changedBy(),
				java.sql.Timestamp.from(saved.effectiveAt()), java.sql.Timestamp.from(saved.createdAt()),
				saved.origin(), saved.basisJson());
			return saved;
		}
		catch (DataIntegrityViolationException raced) {
			return lostRace.apply(saved);
		}
	}

	/**
	 * Grava o valor DINÂMICO de uma data (revisão de id {@code auto}) e devolve a revisão que ficou
	 * vigente: a recém-gravada ou, quando o insert perdeu a corrida do número de revisão, a
	 * {@code auto} que a outra execução gravou (releitura por id). Com uma revisão MANUAL publicada
	 * desde a leitura, nada é gravado e volta a manual — um cálculo corrido nunca passa por cima de
	 * uma decisão manual. Sem ninguém elegível também não grava (o piso não passa a viger).
	 *
	 * <p>Uma revisão que nasceu com vigência FUTURA (planejou um dia à frente pelo comando do
	 * admin) não é substituída: ela guarda o plano daquele dia até o dia chegar.
	 *
	 * @param dayStart início do dia de plataforma que o cálculo está planejando
	 */
	public RbuPolicy saveAuto(RbuValueCalculator.Basis basis, long monthlyBudgetMf, Instant dayStart, Instant now) {
		RbuPolicy current = currentPolicy(now);
		// A vigente que não é dinâmica é decisão MANUAL do admin: o cálculo não passa por cima dela.
		if (!current.dynamical() || basis.eligible() == 0) {
			// Sem ninguém elegível não há emissão: gravar o piso faria a revisão dizer que o lastro
			// paga 1 faísca quando ninguém pode recebê-la. A vigente continua e o fechamento do dia
			// registra a pendência (INSUFFICIENT, "sem base elegível").
			return current;
		}
		// O teto de revisões por dia vale para as que JÁ VIGORAM hoje (a auto de agora e as
		// aposentadas como auto@<revisão>). A linha crua com id `auto` não entra nessa conta: é
		// sempre a mesma e vai ser aposentada agora — o que fica no histórico é a aposentada.
		if (current.id().startsWith(RbuPolicy.AUTO_ID)) {
			Integer today = jdbc.queryForObject("select count(*) from coin_rbu_policy where (id = ? or id like ?) "
				+ "and created_at >= ?", Integer.class, RbuPolicy.AUTO_ID, RbuPolicy.AUTO_ID + "@%",
				java.sql.Timestamp.from(dayStart));
			if (today != null && today >= maxAutoPerDay) {
				return current;
			}
		}
		RbuPolicy auto = new RbuPolicy(RbuPolicy.AUTO_ID, basis.dailyMf(), monthlyBudgetMf, 0, basis.note(),
			"calculo-automatico", now, now, "auto", toJson(basis.view()));
		return publishAuto(auto);
	}

	private static String toJson(Map<String, Object> view) {
		try {
			return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(view);
		}
		catch (com.fasterxml.jackson.core.JsonProcessingException failed) {
			return null;
		}
	}

	/**
	 * Garante a linha inicial (idempotente) para quem lê o histórico antes da primeira mudança. O
	 * relógio do repositório já é o da plataforma em produção; em testes ele pode ser anterior às
	 * revisões que o próprio teste gravou, e a inicial não pode "rejuvenescer" o histórico.
	 */
	public void ensureInitial(Instant now) {
		if (hasInitialPolicy()) {
			return;
		}
		if (writeAuto == null) {
			insertInitial(now);
			return;
		}
		// Quem chama pode estar lendo de `@Transactional(readOnly = true)` (o histórico do RBU): a
		// semeadura precisa de transação de escrita própria, como no RpaStore.
		writeAuto.executeWithoutResult(status -> {
			if (!hasInitialPolicy()) {
				insertInitial(now);
			}
		});
	}

	private boolean hasInitialPolicy() {
		Integer count = jdbc.queryForObject("select count(*) from coin_rbu_policy", Integer.class);
		return count != null && count > 0;
	}

	private void insertInitial(Instant now) {
		Instant when = now.isAfter(clock.instant()) ? now : clock.instant();
		RbuPolicy initial = RbuPolicy.initial(when, initialMonthlyBudgetMf);
		try {
			jdbc.update("insert into coin_rbu_policy (id, daily_mf, monthly_budget_mf, revision, note, "
				+ "changed_by, effective_at, created_at) values (?, ?, ?, ?, ?, ?, ?, ?)", initial.id(),
				initial.dailyMf(), initial.monthlyBudgetMf(), initial.revision(), initial.note(), null,
				java.sql.Timestamp.from(when), java.sql.Timestamp.from(when));
		}
		catch (DataIntegrityViolationException raced) {
			// outra execução gravou primeiro: a revisão inicial é a mesma.
		}
	}

	// ------------------------------------------------------------------ ciclos

	/** Reivindica o dia (a execução única). False quando outra execução está com ele. */
	public boolean claimCycle(LocalDate day, int eligible, long amountPerUserMf, long missingMf, String policyId,
			Instant now) {
		try {
			jdbc.update("insert into coin_rbu_cycles (rbu_day, state, eligible, paid, waived, amount_per_user_mf, paid_mf, "
				+ "missing_mf, policy_id, attempted_at) values (?, 'RUNNING', ?, 0, 0, ?, 0, ?, ?, ?)", day.toString(),
				eligible, amountPerUserMf, missingMf, policyId, java.sql.Timestamp.from(now));
			return true;
		}
		catch (DataIntegrityViolationException alreadyClaimed) {
			return false;
		}
	}

	/**
	 * Grava o desfecho do ciclo. O DONE de outra execução não é desfeito por esta: quem perdeu a
	 * corrida grava por cima de um RUNNING/INSUFFICIENT que leu antes de o dinheiro existir, e o
	 * "faltou orçamento" dele apagaria um dia que já foi pago (os créditos ficam, o ciclo mentiria).
	 */
	public void finish(RbuCycle cycle) {
		jdbc.update("update coin_rbu_cycles set state = ?, eligible = ?, paid = ?, waived = ?, amount_per_user_mf = ?, "
			+ "paid_mf = ?, missing_mf = ?, policy_id = ?, attempted_at = ?, finished_at = ?, message = ? "
			+ "where rbu_day = ? and state <> 'DONE'",
			cycle.state().name(), cycle.eligible(), cycle.paid(), cycle.waived(), cycle.amountPerUserMf(),
			cycle.paidMf(), cycle.missingMf(), cycle.policyId(), java.sql.Timestamp.from(cycle.attemptedAt()),
			cycle.finishedAt() == null ? null : java.sql.Timestamp.from(cycle.finishedAt()), cycle.message(),
			cycle.day());
	}

	/** true quando o ciclo do dia está DONE no banco (foi esta execução ou outra que pagou). */
	public boolean done(LocalDate day) {
		return cycle(day).map(c -> c.state() == RbuCycle.State.DONE).orElse(false);
	}

	/**
	 * O que uma execução atrasada faz: grava a falta que calculou, mesmo que o ciclo já tenha sido
	 * reivindicado (RUNNING) na leitura dela. Serve ao teste da corrida; na produção quem chega
	 * nesse ponto reivindica o ciclo e paga ou refaz a checagem de orçamento.
	 */
	public void registraFalta(LocalDate day, int eligible, long missingMf) {
		RbuCycle falta = RbuCycle.running(day.toString(), eligible, 0, missingMf, null, clock.instant())
			.insufficient(missingMf, "Orçamento do mês insuficiente", clock.instant());
		finish(falta);
	}

	public Optional<RbuCycle> cycle(LocalDate day) {
		return jdbc.query("select * from coin_rbu_cycles where rbu_day = ?", RbuStore::cycle, day.toString()).stream()
			.findFirst();
	}

	/** Os últimos ciclos de DIA (a conferência mensal tem chave própria e não entra). */
	public List<RbuCycle> recentCycles(int limit) {
		return jdbc.query("select * from coin_rbu_cycles where rbu_day like '____-__-__' order by rbu_day desc limit ?",
			RbuStore::cycle, Math.max(1, Math.min(limit, 90)));
	}

	/** Grava a conferência do mês de novo (rodar duas vezes regrava o mesmo resultado, não acumula). */
	private void replaceReconciliation(String key, boolean ok, int expected, int ledgerEntries, long expectedMf,
			long ledgerMf, String message, Instant now) {
		String state = ok ? "DONE" : "INSUFFICIENT";
		String text = message.substring(0, Math.min(300, message.length()));
		int updated = jdbc.update("update coin_rbu_cycles set state = ?, eligible = ?, paid = ?, amount_per_user_mf = 0, "
			+ "paid_mf = ?, missing_mf = ?, policy_id = null, attempted_at = ?, finished_at = ?, message = ? "
			+ "where rbu_day = ?", state, expected, ledgerEntries, ledgerMf, Math.max(0, expectedMf - ledgerMf),
			java.sql.Timestamp.from(now), java.sql.Timestamp.from(now), text, key);
		if (updated > 0) {
			return;
		}
		try {
			jdbc.update("insert into coin_rbu_cycles (rbu_day, state, eligible, paid, waived, amount_per_user_mf, "
				+ "paid_mf, missing_mf, policy_id, attempted_at, finished_at, message) values (?, ?, ?, ?, 0, 0, ?, ?, "
				+ "null, ?, ?, ?)", key, state, expected, ledgerEntries, ledgerMf, Math.max(0, expectedMf - ledgerMf),
				java.sql.Timestamp.from(now), java.sql.Timestamp.from(now), text);
		}
		catch (DataIntegrityViolationException raced) {
			// Outra execução gravou a mesma conferência entre o UPDATE e o INSERT: o dado é o mesmo.
		}
	}

	// ------------------------------------------------------------------ créditos

	public boolean alreadyCredited(String userId, LocalDate day) {
		Integer count = jdbc.queryForObject("select count(*) from coin_rbu_credits where user_id = ? and rbu_day = ?",
			Integer.class, userId, day.toString());
		return count != null && count > 0;
	}

	public Set<String> creditedUsers(LocalDate day) {
		return Set.copyOf(jdbc.queryForList("select user_id from coin_rbu_credits where rbu_day = ?", String.class,
			day.toString()));
	}

	/** Grava o crédito do dia (a chave única (user_id, day) é a garantia de "uma vez só"). */
	public void recordCredit(String userId, LocalDate day, long amountMf, String policyId, String ledgerRef,
			Instant now) {
		jdbc.update("insert into coin_rbu_credits (id, user_id, rbu_day, amount_mf, policy_id, ledger_ref, created_at) "
			+ "values (?, ?, ?, ?, ?, ?, ?)", creditId(userId, day), userId, day.toString(), amountMf,
			policyId, ledgerRef, java.sql.Timestamp.from(now));
	}

	/**
	 * Id do crédito: a chave única que importa é (user_id, rbu_day); o id só precisa ser estável
	 * e caber na coluna (ids de teste/import podem passar de 64 caracteres).
	 */
	static String creditId(String userId, LocalDate day) {
		String raw = "rbu_credit_" + userId + "_" + day;
		return raw.length() <= 64 ? raw : "rbu_credit_" + userHash(userId) + "_" + day;
	}

	private static String userHash(String userId) {
		try {
			byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(userId.getBytes(java.nio.charset.StandardCharsets.UTF_8));
			StringBuilder hex = new StringBuilder();
			for (int i = 0; i < 12; i++) {
				hex.append(String.format("%02x", d[i]));
			}
			return hex.toString();
		}
		catch (java.security.NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * Avalia a política VIGENTE (o que o app mostra antes do fechamento do dia). Na primeira vez,
	 * publica o valor inicial como revisão {@code auto} (com a vigência da revisão que ele
	 * substitui): enquanto ele for o vigente, o distribuidor calcula pela fórmula no próximo
	 * fechamento. Sem ninguém elegível não grava — a vigente continua a que é.
	 */
	public RbuPolicy evaluateFor(long eligible, RbuValueCalculator.Inputs inputs, RbuParams params, Instant now) {
		RbuPolicy current = currentPolicy(now);
		if (!current.dynamical() || eligible == 0) {
			return current;
		}
		RbuValueCalculator.Basis basis = RbuValueCalculator.calculate(inputs, current.dailyMf(), params);
		Instant effective = current.effectiveAt();
		return publishAuto(new RbuPolicy(RbuPolicy.AUTO_ID, basis.dailyMf(), current.monthlyBudgetMf(), 0,
			basis.note(), "calculo-automatico", effective, now, "auto", toJson(basis.view())));
	}

	/** A política vigente com as colunas de cálculo mapeadas (não nula quando vem da tabela). */
	public Optional<RbuPolicy> persistedPolicy(Instant now) {
		return jdbc.query("select * from coin_rbu_policy where effective_at <= ? order by revision desc, "
			+ "effective_at desc limit 1", RbuStore::policy, java.sql.Timestamp.from(now)).stream().findFirst();
	}

	/** Total emitido pelo RBU no mês (orçamento). */
	public long paidInMonth(String period) {
		Long paid = jdbc.queryForObject("select coalesce(sum(amount_mf), 0) from coin_rbu_credits where rbu_day like ?",
			Long.class, period + "-%");
		return paid == null ? 0L : paid;
	}

	/**
	 * Grava o ciclo de conciliação de um mês: {@code eligible} = os créditos esperados (um por
	 * usuário/dia pago, tirados de {@code coin_rbu_credits}) e {@code paid} = os lançamentos do
	 * ledger marcados como RBU. Divergência vai na {@code message}; o registro fica no mesmo
	 * histórico de ciclos (chave {@link #RECONCILIATION_KEY}), visível no painel.
	 */
	public void recordReconciliation(YearMonth month, int expected, int ledgerEntries, long expectedMf, long ledgerMf,
			Instant now) {
		boolean ok = expected == ledgerEntries && expectedMf == ledgerMf;
		String key = RECONCILIATION_KEY;
		String message = ok ? "Conciliação de " + month + " fechada: " + expected + " créditos, " + expectedMf + " mf nos dois lados."
			: "DIVERGÊNCIA em " + month + ": créditos " + expected + " (" + expectedMf + " mf) x ledger "
				+ ledgerEntries + " (" + ledgerMf + " mf)";
		replaceReconciliation(key, ok, expected, ledgerEntries, expectedMf, ledgerMf, message, now);
	}

	/** A revisão automática mais recente criada até {@code now} (a que o cálculo atual considera). */
	public Optional<RbuPolicy> previousAuto(Instant now) {
		return jdbc.query("select * from coin_rbu_policy where (id = ? or id like 'auto@%') and created_at <= ? "
			+ "order by revision desc", RbuStore::policy, RbuPolicy.AUTO_ID, java.sql.Timestamp.from(now)).stream()
			.findFirst();
	}

	/** A última conferência de um mês, se houve. */
	public Optional<RbuCycle> reconciliation(YearMonth month) {
		return jdbc.query("select * from coin_rbu_cycles where rbu_day = ?", RbuStore::cycle, RECONCILIATION_KEY)
			.stream().findFirst();
	}

	/**
	 * A chave da conferência no mesmo histórico de ciclos (a coluna do dia tem 10 caracteres: não
	 * cabe o mês; o mês conferido vai em {@code attempted_at}, e a mensagem diz qual foi).
	 */
	public static final String RECONCILIATION_KEY = "conf";

	/** O total JÁ COMPROMETIDO no mês: os créditos pagos mais o que os dias em execução vão pagar. */
	public long committedInMonth(String period) {
		Long planned = jdbc.queryForObject("select coalesce(sum(paid_mf), 0) from coin_rbu_cycles "
			+ "where rbu_day like ? and state = 'RUNNING'", Long.class, period + "-__-__");
		Long reserved = jdbc.queryForObject("select coalesce(sum(amount_per_user_mf * (eligible - paid)), 0) "
			+ "from coin_rbu_cycles where rbu_day like ? and state = 'RUNNING'", Long.class, period + "-__-__");
		return paidInMonth(period) + (planned == null ? 0L : planned) + (reserved == null ? 0L : reserved);
	}

	/** Nomes de exibição das contas do RBU (a tela do usuário mostra o recibo, não o id). */
	public Map<String, String> displayNames(java.util.Collection<String> userIds) {
		Map<String, String> names = new java.util.HashMap<>();
		if (userIds.isEmpty()) {
			return names;
		}
		for (java.util.Map<String, Object> row : jdbc.queryForList("select id, username from profiles where id in ("
				+ String.join(",", java.util.Collections.nCopies(userIds.size(), "?")) + ")", userIds.toArray())) {
			names.put((String) row.get("id"), (String) row.get("username"));
		}
		return names;
	}

	/** "2026-12-03" → "03/12/2026" (o recibo não mistura formatos). */
	public static String display(LocalDate day) {
		return String.format("%02d/%02d/%04d", day.getDayOfMonth(), day.getMonthValue(), day.getYear());
	}

	/** Milésimos de faísca → faíscas (texto com milhar, para mensagens de admin). */
	public static long faiscas(long mf) {
		return mf / 1_000L;
	}

	/** Quantos CRÉDITOS o RBU pagou no mês (títulos), para a view do usuário. */
	public long creditsInMonth(String period) {
		Long credits = jdbc.queryForObject("select count(*) from coin_rbu_credits where rbu_day like ?", Long.class,
			period + "-%");
		return credits == null ? 0L : credits;
	}

	/** O histórico do usuário: dia, valor, revisão da política e o recibo no ledger. */
	public List<Map<String, Object>> creditsOf(String userId, int limit) {
		return jdbc.queryForList("select rbu_day, amount_mf, policy_id, ledger_ref, created_at from coin_rbu_credits "
			+ "where user_id = ? order by rbu_day desc limit ?", userId, Math.max(1, Math.min(limit, 400)));
	}

	/** Quanto o RBU pagou no dia (o "distribuído no ciclo" do painel diminui o compromisso). */
	public long paidOn(LocalDate day) {
		Long paid = jdbc.queryForObject("select coalesce(sum(amount_mf), 0) from coin_rbu_credits where rbu_day = ?",
			Long.class, day.toString());
		return paid == null ? 0L : paid;
	}

	public long totalCreditedTo(String userId) {
		Long total = jdbc.queryForObject("select coalesce(sum(amount_mf), 0) from coin_rbu_credits where user_id = ?",
			Long.class, userId);
		return total == null ? 0L : total;
	}

	/** Dias pagos desde o primeiro crédito (para a autonomia exibida no resumo). */
	public long paidDaysInMonth(String period) {
		Long days = jdbc.queryForObject("select count(distinct rbu_day) from coin_rbu_credits where rbu_day like ?",
			Long.class, period + "-%");
		return days == null ? 0L : days;
	}

	// ------------------------------------------------------------------ mapeamento

	private static RbuPolicy policy(ResultSet rs, int row) throws SQLException {
		return new RbuPolicy(rs.getString("id"), rs.getLong("daily_mf"), rs.getLong("monthly_budget_mf"),
			rs.getInt("revision"), rs.getString("note"), rs.getString("changed_by"),
			rs.getTimestamp("effective_at").toInstant(), rs.getTimestamp("created_at").toInstant(),
			rs.getString("origin"), rs.getString("basis_json"));
	}

	private static RbuCycle cycle(ResultSet rs, int row) throws SQLException {
		return new RbuCycle(rs.getString("rbu_day"), RbuCycle.State.valueOf(rs.getString("state")), rs.getInt("eligible"),
			rs.getInt("paid"), rs.getInt("waived"), rs.getLong("amount_per_user_mf"), rs.getLong("paid_mf"),
			rs.getLong("missing_mf"), rs.getString("policy_id"), rs.getTimestamp("attempted_at").toInstant(),
			rs.getTimestamp("finished_at") == null ? null : rs.getTimestamp("finished_at").toInstant(),
			rs.getString("message"));
	}

}