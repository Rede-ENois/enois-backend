package com.socialcoisa.rede.coin.economy.fee;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Parâmetro da taxa e os registros de consumo ({@code coin_fee_*}), em SQL direto. Nada aqui
 * mexe em saldo — quem lança é o {@code CoinService}.
 *
 * <p>{@code coin_fee_franchise.used_mf} é o que a franquia do mês JÁ COBRIU (direito
 * consumido); {@code coin_fee_events.taxable_mf} é o que pagou taxa no evento.</p>
 */
@Component
public class FeeStore {

	private final JdbcTemplate jdbc;
	private final FeePolicy configured;
	private final ZoneId zone;

	public FeeStore(JdbcTemplate jdbc,
			@Value("${rede.coin.fee.bps:" + FeePolicy.DEFAULT_FEE_BPS + "}") int feeBps,
			@Value("${rede.coin.fee.franchise-mf:" + FeePolicy.DEFAULT_FRANCHISE_MF + "}") long franchiseMf,
			@Value("${rede.coin.fee.tip-exempt-max-mf:" + FeePolicy.DEFAULT_TIP_EXEMPT_MAX_MF + "}") long tipExemptMaxMf,
			@Value("${rede.coin.fee.zone:America/Sao_Paulo}") String zone) {
		this.jdbc = jdbc;
		this.zone = ZoneId.of(zone);
		FeePolicy base = FeePolicy.initial(Instant.EPOCH);
		this.configured = new FeePolicy(base.id(), feeBps, franchiseMf, tipExemptMaxMf, base.franchisePerTransfer(),
			0, base.note(), null, Instant.EPOCH, Instant.EPOCH);
	}

	/** O período da franquia: o mês-calendário no fuso da rede (São Paulo). */
	public String period(Instant now) {
		return YearMonth.from(now.atZone(zone)).toString();
	}

	public FeePolicy currentPolicy(Instant now) {
		List<FeePolicy> all = jdbc.query("select * from coin_fee_policy where effective_at <= ? "
			+ "order by revision desc, effective_at desc", FeeStore::policy, Timestamp.from(now));
		if (!all.isEmpty()) {
			return all.get(0);
		}
		return configured;
	}

	public List<FeePolicy> history() {
		return jdbc.query("select * from coin_fee_policy order by revision desc", FeeStore::policy);
	}

	/** Semeia a revisão inicial (idempotente) com a configuração corrente. */
	public void ensureInitial(Instant now) {
		if (jdbc.queryForObject("select count(*) from coin_fee_policy", Integer.class) != 0) {
			return;
		}
		try {
			jdbc.update("insert into coin_fee_policy (id, fee_bps, franchise_mf, tip_exempt_max_mf, revision, note, "
				+ "changed_by, effective_at, created_at) values (?, ?, ?, ?, 0, ?, null, ?, ?)", FeePolicy.INITIAL_ID,
				configured.feeBps(), configured.franchiseMf(), configured.tipExemptMaxMf(), configured.note(),
				Timestamp.from(now), Timestamp.from(now));
		}
		catch (DataIntegrityViolationException raced) {
			// outra execução gravou primeiro; a revisão existente vale.
		}
	}

	/** Publica uma revisão nova (revision = maior + 1); o passado não é tocado. */
	@Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.SERIALIZABLE)
	public FeePolicy publish(int feeBps, long franchiseMf, long tipExemptMaxMf, String note, String adminId,
			Instant now) {
		ensureInitial(now);
		Integer max = jdbc.queryForObject("select coalesce(max(revision), -1) from coin_fee_policy", Integer.class);
		int revision = (max == null ? -1 : max) + 1;
		FeePolicy next = new FeePolicy("fee_policy_" + revision, feeBps, franchiseMf, tipExemptMaxMf, true, revision,
			note, adminId, now, now);
		jdbc.update("insert into coin_fee_policy (id, fee_bps, franchise_mf, tip_exempt_max_mf, revision, note, "
			+ "changed_by, effective_at, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?)", next.id(), next.feeBps(),
			next.franchiseMf(), next.tipExemptMaxMf(), next.revision(), note, adminId, Timestamp.from(now),
			Timestamp.from(now));
		return next;
	}

	/**
	 * Quanto o pagador já usou da franquia neste mês, com a linha TRAVADA até o fim da
	 * transação. A primeira transferência do mês insere a linha (0, já travada); duas inserções
	 * simultâneas são resolvidas pelo banco (chave primária) e a perdedora relê a linha da
	 * vencedora para travar.
	 *
	 * <p>Chamado com a transação da transferência já aberta, a trava é liberada só no commit
	 * dela. Chamado fora de transação (teste, script), roda sozinho: a trava dura a consulta.</p>
	 */
	@Transactional(propagation = Propagation.SUPPORTS)
	public long usedMf(String payerId, String period, Instant now) {
		List<Long> used = jdbc.queryForList("select used_mf from coin_fee_franchise where payer_id = ? and period = ? "
			+ "for update", Long.class, payerId, period);
		if (!used.isEmpty()) {
			return used.get(0);
		}
		try {
			jdbc.update("insert into coin_fee_franchise (payer_id, period, used_mf, exempt_mf, fee_mf, transfers, "
				+ "updated_at) values (?, ?, 0, 0, 0, 0, ?)", payerId, period, Timestamp.from(now));
			return 0L;
		}
		catch (DataIntegrityViolationException raced) {
			Long existing = jdbc.queryForObject("select used_mf from coin_fee_franchise where payer_id = ? "
				+ "and period = ? for update", Long.class, payerId, period);
			return existing == null ? 0L : existing;
		}
	}

	/**
	 * Grava o consumo da franquia e o evento da transferência. Roda na MESMA transação do
	 * lançamento ({@code SUPPORTS}, que participa da transação aberta): se o lançamento falhar,
	 * este registro some junto e um retry recalcula com a mesma franquia.
	 */
	@Transactional(propagation = Propagation.SUPPORTS)
	public void record(String ref, String payerId, String receiverId, long amountMf, FeePolicy.FeeDecision decision,
			String period, String policyId, Instant now) {
		jdbc.update("update coin_fee_franchise set used_mf = used_mf + ?, exempt_mf = exempt_mf + ?, "
			+ "fee_mf = fee_mf + ?, transfers = transfers + 1, updated_at = ? where payer_id = ? and period = ?",
			decision.franchiseConsumedMf(), decision.franchiseUsedMf(), decision.feeMf(), Timestamp.from(now), payerId,
			period);
		// O consumo da franquia do mês é o valor COBERTO por ela (valor − tributado), é o que
		// diminui o direito restante; o valor tributado fica no evento para auditoria.
		jdbc.update("insert into coin_fee_events (ref, payer_id, receiver_id, amount_mf, fee_mf, franchise_used_mf, "
			+ "taxable_mf, exempt, period, policy_id, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", ref,
			payerId, receiverId, amountMf, decision.feeMf(), decision.franchiseUsedMf(), decision.taxableMf(),
			decision.exempt() ? 1 : 0, period, policyId, Timestamp.from(now));
	}

	/** Evento registrado para uma transferência (idempotência: a ref é a chave). */
	public Optional<FeeEventView> event(String ref) {
		List<FeeEventView> found = jdbc.query("select amount_mf, fee_mf, franchise_used_mf, exempt from coin_fee_events "
			+ "where ref = ?", (rs, i) -> new FeeEventView(rs.getLong("amount_mf"), rs.getLong("fee_mf"),
				rs.getLong("franchise_used_mf"), rs.getInt("exempt") == 1), ref);
		return found.isEmpty() ? Optional.empty() : Optional.of(found.get(0));
	}

	/** Resumo da franquia do pagador no período (para a tela e para a auditoria). */
	public FranchiseView franchise(String payerId, String period) {
		List<FranchiseView> found = jdbc.query("select used_mf, exempt_mf, fee_mf, transfers from coin_fee_franchise "
			+ "where payer_id = ? and period = ?", (rs, i) -> new FranchiseView(rs.getLong("used_mf"),
				rs.getLong("exempt_mf"), rs.getLong("fee_mf"), rs.getInt("transfers")), payerId, period);
		return found.isEmpty() ? new FranchiseView(0, 0, 0, 0) : found.get(0);
	}

	/** Soma das taxas registradas no período (conferência com o FEE_IN da tesouraria). */
	public long feesInPeriod(String period) {
		Long sum = jdbc.queryForObject("select coalesce(sum(fee_mf), 0) from coin_fee_events where period = ?",
			Long.class, period);
		return sum == null ? 0L : sum;
	}

	private static FeePolicy policy(ResultSet rs, int i) throws SQLException {
		return new FeePolicy(rs.getString("id"), rs.getInt("fee_bps"), rs.getLong("franchise_mf"),
			rs.getLong("tip_exempt_max_mf"), true, rs.getInt("revision"), rs.getString("note"),
			rs.getString("changed_by"), rs.getTimestamp("effective_at").toInstant(),
			rs.getTimestamp("created_at").toInstant());
	}

	/** O evento gravado de uma transferência. */
	public record FeeEventView(long amountMf, long feeMf, long franchiseUsedMf, boolean exempt) {
	}

	/** O que o pagador já usou no período. */
	public record FranchiseView(long usedMf, long exemptUsedMf, long feeMf, int transfers) {
	}
}