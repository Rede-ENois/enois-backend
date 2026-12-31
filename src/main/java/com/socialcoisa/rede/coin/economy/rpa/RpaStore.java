package com.socialcoisa.rede.coin.economy.rpa;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.ObjectMapper;

/**
 * Acesso às tabelas do RPA ({@code coin_rpa_*}): ciclos, orçamento por domínio, candidatos e
 * decisões. Nada aqui mexe em saldo — a emissão é do {@code CoinService} (reserva → conta).
 */
@Component
public class RpaStore {

	/** A conta de reserva do RPA: o que o cofre separa para o programa sai do cofre para cá. */
	public static final String RESERVE_ACCOUNT = "coin_rpa_reserva";
	/** Ciclo semanal: cada ciclo cobre os 7 dias anteriores (domingo a sábado). */
	public static final int CYCLE_DAYS = 7;

	private final JdbcTemplate jdbc;
	private final ObjectMapper json;
	private final TransactionTemplate initialSettings;

	public RpaStore(JdbcTemplate jdbc, ObjectMapper json,
			org.springframework.transaction.PlatformTransactionManager transactionManager) {
		this.jdbc = jdbc;
		this.json = json;
		// A semeadura da linha inicial precisa de transação de ESCRITA própria: quem chama
		// (painel do admin, `publish`) pode estar num `@Transactional(readOnly = true)`, e o banco
		// recusa o INSERT lá dentro ("Connection is read-only"). Fora de transação a leitura segue
		// no chamador.
		this.initialSettings = new TransactionTemplate(transactionManager);
		this.initialSettings.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
	}

	// ------------------------------------------------------------------ parâmetros

	/** Os parâmetros vigentes (settings), gravando a linha inicial se ainda não existir. */
	public RpaParams params() {
		ensureInitialSettings();
		String raw = jdbc.queryForList("select value_json from coin_rpa_settings where name = 'rpa_params'",
			String.class).stream().findFirst().orElse(null);
		return RpaParams.fromJson(json, raw);
	}

	/** Publica os parâmetros (admins): grava o JSON com quem mudou e quando. */
	public RpaParams publish(RpaParams params, String adminId, Instant now) {
		String raw = params.toJson(json);
		ensureInitialSettings();
		jdbc.update("update coin_rpa_settings set value_json = ?, updated_by = ?, updated_at = ? where name = 'rpa_params'",
			raw, adminId, java.sql.Timestamp.from(now));
		return params;
	}

	public boolean paramsCustomized() {
		ensureInitialSettings();
		Integer count = jdbc.queryForObject("select count(*) from coin_rpa_settings where name = 'rpa_params' "
			+ "and updated_by is not null", Integer.class);
		return count != null && count > 0;
	}

	public Map<String, Object> settingsRow() {
		ensureInitialSettings();
		return jdbc.queryForMap("select name, value_json, updated_by, updated_at from coin_rpa_settings "
			+ "where name = 'rpa_params'");
	}

	private void ensureInitialSettings() {
		if (hasInitialSettings()) {
			return;
		}
		String initial = RpaParams.initial().toJson(json);
		initialSettings.executeWithoutResult(status -> {
			if (hasInitialSettings()) {
				return;
			}
			try {
				jdbc.update("insert into coin_rpa_settings (name, value_json, updated_by, updated_at) values "
					+ "('rpa_params', ?, null, current_timestamp)", initial);
			}
			catch (DataIntegrityViolationException raced) {
				// outra execução gravou primeiro: os parâmetros iniciais são os mesmos.
			}
		});
	}

	private boolean hasInitialSettings() {
		Integer count = jdbc.queryForObject("select count(*) from coin_rpa_settings where name = 'rpa_params'",
			Integer.class);
		return count != null && count > 0;
	}

	// ------------------------------------------------------------------ ciclos

	/** O ciclo em aberto (último não fechado), se houver. */
	public Optional<CycleRow> current() {
		return jdbc.query("select * from coin_rpa_cycles where closed_at is null order by id desc limit 1",
			RpaStore::cycle).stream().findFirst();
	}

	public Optional<CycleRow> cycle(String id) {
		return jdbc.query("select * from coin_rpa_cycles where id = ?", RpaStore::cycle, id).stream().findFirst();
	}

	public List<CycleRow> recentCycles(int limit) {
		return jdbc.query("select * from coin_rpa_cycles order by id desc limit ?", RpaStore::cycle,
			Math.max(1, Math.min(limit, 52)));
	}

	public CycleRow open(String id, long budgetMf, Instant now) {
		jdbc.update("insert into coin_rpa_cycles (id, state, budget_mf, distributed_mf, reserved_mf, redistributed_mf, "
			+ "opened_at, closed_at, closed_by) values (?, 'OPEN', ?, 0, 0, 0, ?, null, null)",
			id, budgetMf, java.sql.Timestamp.from(now));
		return cycle(id).orElseThrow();
	}

	/** O ciclo já foi calculado ou fechado? (idempotência da execução). */
	public boolean isSettled(String id) {
		return cycle(id).map(c -> "SETTLED".equals(c.state()) || "CLOSED".equals(c.state())).orElse(false);
	}

	public void reserve(String id, long amountMf) {
		jdbc.update("update coin_rpa_cycles set reserved_mf = reserved_mf + ? where id = ?", amountMf, id);
	}

	/** Os candidatos já pagos do ciclo (para o retry não tentar de novo um título já lançado). */
	public List<CandidateRow> paidCandidates(String cycleId) {
		return jdbc.query("select * from coin_rpa_candidates where cycle_id = ? and status = 'PAID'", RpaStore::candidate,
			cycleId);
	}

	public void settled(String id, long distributedMf, long redistributedMf) {
		jdbc.update("update coin_rpa_cycles set state = 'SETTLED', distributed_mf = ?, redistributed_mf = ? "
			+ "where id = ?", distributedMf, redistributedMf, id);
	}

	/** Fecha o ciclo (a sobra já foi devolvida à tesouraria pelo {@link RpaDistributor}). */
	public void close(String id, long reservedMf, long distributedMf, String by, Instant now) {
		jdbc.update("update coin_rpa_cycles set state = 'CLOSED', closed_at = ?, closed_by = ? where id = ?",
			java.sql.Timestamp.from(now), by, id);
	}

	// ------------------------------------------------------------------ orçamento por domínio

	public void initDomainBudget(String cycleId, String domain, long budgetMf) {
		jdbc.update("insert into coin_rpa_domain_budgets (cycle_id, domain, budget_mf, spent_mf, unused_mf) "
			+ "values (?, ?, ?, 0, 0)", cycleId, domain, budgetMf);
	}

	public void spendDomain(String cycleId, String domain, long amountMf) {
		jdbc.update("update coin_rpa_domain_budgets set spent_mf = spent_mf + ? where cycle_id = ? and domain = ?",
			amountMf, cycleId, domain);
	}

	public void unusedDomain(String cycleId, String domain, long unusedMf) {
		jdbc.update("update coin_rpa_domain_budgets set unused_mf = ? where cycle_id = ? and domain = ?",
			unusedMf, cycleId, domain);
	}

	/**
	 * Zera o cálculo de um ciclo aberto (execução anterior incompleta): candidatos, ciclos e
	 * gasto por domínio são refeitos; o ledger NÃO é tocado (a chave do ref barra pagamento
	 * repetido).
	 */
	public void resetUnsettled(String cycleId) {
		jdbc.update("delete from coin_rpa_candidates where cycle_id = ?", cycleId);
		jdbc.update("delete from coin_rpa_domain_budgets where cycle_id = ?", cycleId);
		jdbc.update("update coin_rpa_cycles set reserved_mf = 0, distributed_mf = 0, redistributed_mf = 0 where id = ? "
			+ "and state = 'OPEN'", cycleId);
	}

	public List<DomainBudgetRow> domainBudgets(String cycleId) {
		return jdbc.query("select * from coin_rpa_domain_budgets where cycle_id = ? order by domain",
			(rs, row) -> new DomainBudgetRow(rs.getString("cycle_id"), rs.getString("domain"),
				rs.getLong("budget_mf"), rs.getLong("spent_mf"), rs.getLong("unused_mf")),
			cycleId);
	}

	// ------------------------------------------------------------------ candidatos

	public void recordCandidate(String cycleId, RpaSelection.Decision decision, String ref, String status,
			Instant now) {
		RpaSelection.Entry e = decision.entry();
		jdbc.update("insert into coin_rpa_candidates (cycle_id, domain, origin_id, user_id, score, base_mf, title_mf, "
			+ "status, justification, signals, ref, decided_at, decided_by) "
			+ "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", cycleId, e.domain().name(), e.originId(),
			e.userId(), e.score(), decision.amountMf(), decision.amountMf(), status,
			trim(decision.reason() != null ? decision.reason() : e.justification(), 1000),
			trim(e.signals(), 1000), ref, java.sql.Timestamp.from(now), null);
	}

	public List<Map<String, Object>> candidatesOf(String cycleId, String userId) {
		return jdbc.queryForList("select candidate.*, c.title_mf as paid_mf, c.status, c.justification, c.ref "
			+ "from coin_rpa_candidates c where c.cycle_id = ? and c.user_id = ? order by c.decided_at desc",
			cycleId, userId);
	}

	/** Todas as contribuições registradas de um usuário (recebidas ou recusadas), mais novas primeiro. */
	public List<Map<String, Object>> titlesOf(String userId, int limit) {
		return jdbc.queryForList("select cycle_id, domain, origin_id, score, title_mf, status, justification, "
			+ "signals, ref, decided_at from coin_rpa_candidates where user_id = ? order by decided_at desc limit ?",
			userId, Math.max(1, Math.min(limit, 200)));
	}

	public long totalPaidTo(String userId) {
		Long total = jdbc.queryForObject("select coalesce(sum(title_mf), 0) from coin_rpa_candidates "
			+ "where user_id = ? and status = 'PAID'", Long.class, userId);
		return total == null ? 0L : total;
	}

	// ------------------------------------------------------------------ revisão do admin

	public void recordReview(String id, String candidateRef, String decision, String note, String reviewerId,
			Instant now) {
		jdbc.update("insert into coin_rpa_reviews (id, candidate_ref, decision, note, reviewer_id, created_at) "
			+ "values (?, ?, ?, ?, ?, ?)", id, candidateRef, decision, trim(note, 500), reviewerId,
			java.sql.Timestamp.from(now));
	}

	public Optional<CandidateRow> candidateByRef(String ref) {
		return jdbc.query("select * from coin_rpa_candidates where ref = ?", RpaStore::candidate, ref).stream()
			.findFirst();
	}

	public Map<String, Object> reviewOf(String candidateRef) {
		return jdbc.queryForList("select * from coin_rpa_reviews where candidate_ref = ? order by created_at desc "
			+ "limit 1", candidateRef).stream().findFirst().orElse(null);
	}

	// ------------------------------------------------------------------ mapeamento

	public record CycleRow(String id, String state, long budgetMf, long distributedMf, long reservedMf,
			long redistributedMf, Instant openedAt, Instant closedAt, String closedBy) {
	}

	public record DomainBudgetRow(String cycleId, String domain, long budgetMf, long spentMf, long unusedMf) {
	}

	public record CandidateRow(String cycleId, String domain, String originId, String userId, int score, long baseMf,
			long titleMf, String status, String justification, String signals, String ref) {
	}

	private static CycleRow cycle(ResultSet rs, int row) throws SQLException {
		return new CycleRow(rs.getString("id"), rs.getString("state"), rs.getLong("budget_mf"),
			rs.getLong("distributed_mf"), rs.getLong("reserved_mf"), rs.getLong("redistributed_mf"),
			rs.getTimestamp("opened_at").toInstant(),
			rs.getTimestamp("closed_at") == null ? null : rs.getTimestamp("closed_at").toInstant(),
			rs.getString("closed_by"));
	}

	private static CandidateRow candidate(ResultSet rs, int row) throws SQLException {
		return new CandidateRow(rs.getString("cycle_id"), rs.getString("domain"), rs.getString("origin_id"),
			rs.getString("user_id"), rs.getInt("score"), rs.getLong("base_mf"), rs.getLong("title_mf"),
			rs.getString("status"), rs.getString("justification"), rs.getString("signals"), rs.getString("ref"));
	}

	private static String trim(String value, int max) {
		if (value == null) {
			return null;
		}
		return value.length() <= max ? value : value.substring(0, max);
	}
}