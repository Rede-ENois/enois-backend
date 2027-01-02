package com.socialcoisa.rede.games.application;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.games.domain.ExperienciaPersistente;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Orçamento de emissão de Faíscas dos jogos de longa duração: teto por jogador (dia e semana) e
 * teto global diário por jogo, além de idempotência por ref. O prêmio em si continua saindo pelo
 * ledger oficial ({@link CoinService#reward}); esta camada só garante que a torneira respeite o
 * orçamento antes de chamar o ledger, serializando a checagem por jogo.
 */
@Service
public class ExperienciaEmissionService {

	public static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");

	public record EmissionLimits(long playerDailyMf, long playerWeeklyMf, long globalDailyMf, long maxGrantMf) {
		public static final EmissionLimits DEFAULT = new EmissionLimits(10_000L, 40_000L, 2_000_000L, 10_000L);
	}

	public record EmissionGrant(String game, long amountMf, boolean alreadyGranted, long playerDailyUsedMf,
			long playerWeeklyUsedMf, long globalDailyUsedMf) {
	}

	public record EmissionBudget(String game, long playerDailyUsedMf, long playerDailyLimitMf,
			long playerWeeklyUsedMf, long playerWeeklyLimitMf, long globalDailyUsedMf, long globalDailyLimitMf) {
	}

	private final JdbcTemplate jdbc;
	private final CoinService coins;
	private final Clock clock;
	private final EmissionLimits limits;

	@Autowired
	public ExperienciaEmissionService(JdbcTemplate jdbc, CoinService coins, Clock clock) {
		this(jdbc, coins, clock, EmissionLimits.DEFAULT);
	}

	public ExperienciaEmissionService(JdbcTemplate jdbc, CoinService coins, Clock clock, EmissionLimits limits) {
		this.jdbc = jdbc;
		this.coins = coins;
		this.clock = clock;
		this.limits = limits;
	}

	/**
	 * Concede até o orçamento disponível, uma única vez por ref. Lança 429
	 * {@code EXPERIENCIA_ORCAMENTO_ESGOTADO} quando qualquer teto seria ultrapassado.
	 */
	@Transactional
	public EmissionGrant grant(String userId, ExperienciaPersistente game, long amountMf, String ref, String message) {
		if (amountMf <= 0 || amountMf > limits.maxGrantMf()) {
			throw new ApiException(400, "EXPERIENCIA_EMISSAO_INVALIDA",
				"Valor de emissao fora do limite por concessao.");
		}
		if (ref == null || !ref.matches("[A-Za-z0-9_.:-]{3,120}")) {
			throw new ApiException(400, "EXPERIENCIA_EMISSAO_INVALIDA", "Referencia de emissao invalida.");
		}
		lockGame(game.id());
		String fullRef = fullRef(game, userId, ref);
		List<Long> existing = jdbc.query("select amount_mf from experiencia_emissions where ref = ?",
			(rs, rowNum) -> rs.getLong(1), fullRef);
		LocalDate day = LocalDate.now(clock.withZone(ZONE));
		if (!existing.isEmpty()) {
			return new EmissionGrant(game.id(), existing.get(0), true,
				playerDailyUsed(userId, game, day), playerWeeklyUsed(userId, game, day),
				globalDailyUsed(game, day));
		}
		long playerDaily = playerDailyUsed(userId, game, day);
		long playerWeekly = playerWeeklyUsed(userId, game, day);
		long globalDaily = globalDailyUsed(game, day);
		if (playerDaily + amountMf > limits.playerDailyMf()
				|| playerWeekly + amountMf > limits.playerWeeklyMf()
				|| globalDaily + amountMf > limits.globalDailyMf()) {
			throw new ApiException(429, "EXPERIENCIA_ORCAMENTO_ESGOTADO",
				"Orcamento de emissao deste jogo esgotado para o periodo.");
		}
		jdbc.update("""
			insert into experiencia_emissions (user_id, game, ref, amount_mf, emitted_day, created_at)
			values (?, ?, ?, ?, ?, ?)
			""", userId, game.id(), fullRef, amountMf, Date.valueOf(day), Timestamp.from(clock.instant()));
		coins.reward(userId, amountMf, fullRef,
			message == null || message.isBlank() ? "Recompensa de " + game.id() : message);
		return new EmissionGrant(game.id(), amountMf, false, playerDaily + amountMf,
			playerWeekly + amountMf, globalDaily + amountMf);
	}

	@Transactional(readOnly = true)
	public EmissionBudget budget(String userId, ExperienciaPersistente game) {
		LocalDate day = LocalDate.now(clock.withZone(ZONE));
		return new EmissionBudget(game.id(), playerDailyUsed(userId, game, day), limits.playerDailyMf(),
			playerWeeklyUsed(userId, game, day), limits.playerWeeklyMf(),
			globalDailyUsed(game, day), limits.globalDailyMf());
	}

	private String fullRef(ExperienciaPersistente game, String userId, String ref) {
		return fullRefPrefix(game, userId) + ref;
	}

	private static String fullRefPrefix(ExperienciaPersistente game, String userId) {
		return "experiencias:" + game.id() + ":emissao:" + userId + ":";
	}

	private void lockGame(String game) {
		try {
			jdbc.update("insert into experiencia_emission_locks (game) values (?)", game);
		}
		catch (DataIntegrityViolationException alreadyLocked) {
			// A linha de trava já existe; o select for update abaixo é o que serializa o jogo.
		}
		jdbc.queryForList("select game from experiencia_emission_locks where game = ? for update", String.class, game);
	}

	private long playerDailyUsed(String userId, ExperienciaPersistente game, LocalDate day) {
		Long used = jdbc.queryForObject("""
			select coalesce(sum(amount_mf), 0) from experiencia_emissions
			where user_id = ? and game = ? and emitted_day = ?
			""", Long.class, userId, game.id(), Date.valueOf(day));
		return used == null ? 0L : used;
	}

	private long playerWeeklyUsed(String userId, ExperienciaPersistente game, LocalDate day) {
		Long used = jdbc.queryForObject("""
			select coalesce(sum(amount_mf), 0) from experiencia_emissions
			where user_id = ? and game = ? and emitted_day between ? and ?
			""", Long.class, userId, game.id(), Date.valueOf(day.minusDays(6)), Date.valueOf(day));
		return used == null ? 0L : used;
	}

	private long globalDailyUsed(ExperienciaPersistente game, LocalDate day) {
		Long used = jdbc.queryForObject("""
			select coalesce(sum(amount_mf), 0) from experiencia_emissions
			where game = ? and emitted_day = ?
			""", Long.class, game.id(), Date.valueOf(day));
		return used == null ? 0L : used;
	}
}
