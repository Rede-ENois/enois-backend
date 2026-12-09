package com.socialcoisa.rede.coin.economy.rbu;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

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

	/** O default do TETO mensal da revisão inicial vem da configuração (o valor diário, não). */
	public RbuStore(JdbcTemplate jdbc, Clock clock,
			@org.springframework.beans.factory.annotation.Value("${rede.coin.rbu.monthly-budget-mf:"
				+ RbuPolicy.DEFAULT_MONTHLY_BUDGET_MF + "}") long initialMonthlyBudgetMf) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.initialMonthlyBudgetMf = initialMonthlyBudgetMf;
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

	/** Publica uma revisão nova (revision = maior + 1). O passado não é tocado. */
	public RbuPolicy publish(RbuPolicy next) {
		ensureInitial(next.effectiveAt());
		Integer max = jdbc.queryForObject("select coalesce(max(revision), -1) from coin_rbu_policy", Integer.class);
		int revision = (max == null ? -1 : max) + 1;
		RbuPolicy saved = new RbuPolicy(next.id(), next.dailyMf(), next.monthlyBudgetMf(), revision, next.note(),
			next.changedBy(), next.effectiveAt(), next.createdAt());
		jdbc.update("insert into coin_rbu_policy (id, daily_mf, monthly_budget_mf, revision, note, changed_by, "
			+ "effective_at, created_at) values (?, ?, ?, ?, ?, ?, ?, ?)", saved.id(), saved.dailyMf(),
			saved.monthlyBudgetMf(), saved.revision(), saved.note(), saved.changedBy(),
			java.sql.Timestamp.from(saved.effectiveAt()), java.sql.Timestamp.from(saved.createdAt()));
		return saved;
	}

	/** Garante a linha inicial (idempotente) para quem lê o histórico antes da primeira mudança. */
	public void ensureInitial(Instant now) {
		if (jdbc.queryForObject("select count(*) from coin_rbu_policy", Integer.class) == 0) {
			RbuPolicy initial = RbuPolicy.initial(now, initialMonthlyBudgetMf);
			try {
				jdbc.update("insert into coin_rbu_policy (id, daily_mf, monthly_budget_mf, revision, note, "
					+ "changed_by, effective_at, created_at) values (?, ?, ?, ?, ?, ?, ?, ?)", initial.id(),
					initial.dailyMf(), initial.monthlyBudgetMf(), initial.revision(), initial.note(), null,
					java.sql.Timestamp.from(now), java.sql.Timestamp.from(now));
			}
			catch (DataIntegrityViolationException raced) {
				// outra execução gravou primeiro: a revisão inicial é a mesma.
			}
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

	public List<RbuCycle> recentCycles(int limit) {
		return jdbc.query("select * from coin_rbu_cycles order by rbu_day desc limit ?", RbuStore::cycle,
			Math.max(1, Math.min(limit, 90)));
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

	/** Total emitido pelo RBU no mês (orçamento). */
	public long paidInMonth(String period) {
		Long paid = jdbc.queryForObject("select coalesce(sum(amount_mf), 0) from coin_rbu_credits where rbu_day like ?",
			Long.class, period + "-%");
		return paid == null ? 0L : paid;
	}

	/** O total JÁ COMPROMETIDO no mês: os créditos pagos mais o que os dias em execução vão pagar. */
	public long committedInMonth(String period) {
		Long planned = jdbc.queryForObject("select coalesce(sum(paid_mf), 0) from coin_rbu_cycles "
			+ "where rbu_day like ? and state = 'RUNNING'", Long.class, period + "-%");
		Long reserved = jdbc.queryForObject("select coalesce(sum(amount_per_user_mf * (eligible - paid)), 0) "
			+ "from coin_rbu_cycles where rbu_day like ? and state = 'RUNNING'", Long.class, period + "-%");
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
			rs.getTimestamp("effective_at").toInstant(), rs.getTimestamp("created_at").toInstant());
	}

	private static RbuCycle cycle(ResultSet rs, int row) throws SQLException {
		return new RbuCycle(rs.getString("rbu_day"), RbuCycle.State.valueOf(rs.getString("state")), rs.getInt("eligible"),
			rs.getInt("paid"), rs.getInt("waived"), rs.getLong("amount_per_user_mf"), rs.getLong("paid_mf"),
			rs.getLong("missing_mf"), rs.getString("policy_id"), rs.getTimestamp("attempted_at").toInstant(),
			rs.getTimestamp("finished_at") == null ? null : rs.getTimestamp("finished_at").toInstant(),
			rs.getString("message"));
	}

}