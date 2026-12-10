package com.socialcoisa.rede.coin.economy.rbu;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * A conferência do RBU com o LEDGER, depois do fato.
 *
 * <p>O distribuidor garante idempotência por transação, mas a pergunta contábil é outra: "o que
 * os recibos dizem que o RBU pagou é exatamente o que há no ledger com a origem do RBU?". Este
 * componente mede os dois lados de um mês e grava o resultado como um ciclo de conferência:</p>
 * <ul>
 *   <li><b>Esperado</b>: os créditos de {@code coin_rbu_credits} — um por usuário/dia pago;</li>
 *   <li><b>Ledger</b>: os lançamentos {@code REWARD} com ref {@code rbu:%} do mesmo período.</li>
 * </ul>
 *
 * <p>Determinístico e somente leitura de dinheiro: rodar duas vezes o mesmo mês regrava a mesma
 * conferência. Divergência não corrige nada sozinha — fica registrada como INSUFFICIENT com
 * "DIVERGÊNCIA" na mensagem, para o painel e para a investigação manual. Não apagar um lançamento
 * para "fazer fechar" é regra: o ledger só se corrige com lançamento novo.</p>
 */
@Component
public class RbuReconciler {

	private static final Logger LOG = LoggerFactory.getLogger(RbuReconciler.class);

	private final JdbcTemplate jdbc;
	private final RbuStore store;

	public RbuReconciler(JdbcTemplate jdbc, RbuStore store) {
		this.jdbc = jdbc;
		this.store = store;
	}

	public record Result(YearMonth month, int credits, int entries, long creditsMf, long entriesMf, boolean coherent) {
	}

	/** Confere o mês de {@code now} e grava a conferência. */
	public Result reconcileMonth(Instant now) {
		return reconcile(now.atZone(com.socialcoisa.rede.coin.economy.PlatformClock.ZONE).toLocalDate(), now);
	}

	/** Confere o mês de {@code day} (e grava a conferência). */
	public Result reconcile(LocalDate day, Instant now) {
		YearMonth month = YearMonth.from(day);
		String prefix = month + "-";
		// Só DIAS: a conferência fica no mesmo histórico e não pode contar a si mesma.
		String days = "rbu_day like ? and rbu_day like '____-__-__'";
		int credits = count("select count(*) from coin_rbu_credits where " + days, prefix + "%");
		long creditsMf = sum("select coalesce(sum(amount_mf), 0) from coin_rbu_credits where " + days,
			prefix + "%");
		LocalDate from = month.atDay(1);
		LocalDate to = month.plusMonths(1).atDay(1);
		Timestamp start = Timestamp.from(from.atStartOfDay(com.socialcoisa.rede.coin.economy.PlatformClock.ZONE)
			.toInstant());
		Timestamp end = Timestamp.from(to.atStartOfDay(com.socialcoisa.rede.coin.economy.PlatformClock.ZONE)
			.toInstant());
		int entries = count("select count(*) from coin_entries where kind = 'REWARD' and ref_id like 'rbu:%' "
			+ "and created_at >= ? and created_at < ?", start, end);
		long entriesMf = sum("select coalesce(sum(amount), 0) from coin_entries where kind = 'REWARD' and "
			+ "ref_id like 'rbu:%' and created_at >= ? and created_at < ?", start, end);
		boolean coherent = credits == entries && creditsMf == entriesMf;
		store.recordReconciliation(month, credits, entries, creditsMf, entriesMf, now);
		if (!coherent) {
			LOG.error("rbu_reconciliation_divergence month={} credits={} credits_mf={} ledger={} ledger_mf={}", month,
				credits, creditsMf, entries, entriesMf);
		}
		return new Result(month, credits, entries, creditsMf, entriesMf, coherent);
	}

	private int count(String sql, Object... args) {
		Integer value = jdbc.queryForObject(sql, Integer.class, args);
		return value == null ? 0 : value;
	}

	private long sum(String sql, Object... args) {
		Long value = jdbc.queryForObject(sql, Long.class, args);
		return value == null ? 0L : value;
	}
}