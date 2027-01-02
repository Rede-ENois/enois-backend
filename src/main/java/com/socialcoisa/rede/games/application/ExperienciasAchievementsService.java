package com.socialcoisa.rede.games.application;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.socialcoisa.rede.games.domain.Experiencia;

/**
 * Conquistas compartilhadas das brincadeiras de /experiencias. São avaliadas no servidor a partir
 * de fatos já persistidos (rodadas validadas e melhores placares) e gravadas uma única vez por
 * pessoa/código; o catálogo de códigos fica aqui e os textos ficam no app.
 */
@Service
public class ExperienciasAchievementsService {

	public static final String FIRST_RUN = "PRIMEIRA_PARTIDA";
	public static final String FIRST_GOAL = "PRIMEIRA_META";
	public static final String EXPLORER = "EXPLORADOR";
	public static final String GOAL_THREE = "META_EM_TRES";
	public static final String TEN_RUNS = "DEZ_PARTIDAS";

	public static final List<String> CATALOG = List.of(FIRST_RUN, FIRST_GOAL, EXPLORER, GOAL_THREE, TEN_RUNS);

	public record AchievementStatus(String code, boolean unlocked, Long achievedAt) {
	}

	public record ConquistasView(int unlocked, int total, List<AchievementStatus> items) {
	}

	private final JdbcTemplate jdbc;

	public ExperienciasAchievementsService(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** Avalia e grava as conquistas alcançadas com a rodada recém-validada (idempotente). */
	public void evaluate(String userId, Experiencia jogo, int score, Instant now) {
		int runs = count("select count(*) from experiencia_runs where user_id = ? and status = 'SUBMITTED'",
			userId);
		if (runs >= 1) {
			unlock(userId, FIRST_RUN, now);
		}
		if (score >= jogo.goal()) {
			unlock(userId, FIRST_GOAL, now);
		}
		if (runs >= 10) {
			unlock(userId, TEN_RUNS, now);
		}
		int distinctGames = count(
			"select count(distinct game) from experiencia_runs where user_id = ? and status = 'SUBMITTED'",
			userId);
		if (distinctGames >= 5) {
			unlock(userId, EXPLORER, now);
		}
		if (gamesWithGoal(userId) >= 3) {
			unlock(userId, GOAL_THREE, now);
		}
	}

	/** Catálogo completo com o estado de cada conquista para a pessoa (ordem estável). */
	public List<AchievementStatus> list(String userId) {
		Map<String, Instant> achieved = new LinkedHashMap<>();
		jdbc.query("select code, achieved_at from experiencia_achievements where user_id = ? order by achieved_at",
			rs -> {
				achieved.putIfAbsent(rs.getString("code"), rs.getTimestamp("achieved_at").toInstant());
			}, userId);
		return CATALOG.stream()
			.map(code -> new AchievementStatus(code, achieved.containsKey(code),
				achieved.containsKey(code) ? achieved.get(code).toEpochMilli() : null))
			.toList();
	}

	/** Resumo pronto para o endpoint: quantas conquistas abertas, total e estado de cada uma. */
	public ConquistasView view(String userId) {
		List<AchievementStatus> items = list(userId);
		int unlocked = (int) items.stream().filter(AchievementStatus::unlocked).count();
		return new ConquistasView(unlocked, CATALOG.size(), items);
	}

	private int count(String sql, String userId) {
		Integer value = jdbc.queryForObject(sql, Integer.class, userId);
		return value == null ? 0 : value;
	}

	private int gamesWithGoal(String userId) {
		List<Map<String, Object>> rows = jdbc.queryForList(
			"select game, best_score from experiencia_scores where user_id = ?", userId);
		int total = 0;
		for (Map<String, Object> row : rows) {
			String game = String.valueOf(row.get("game"));
			int best = ((Number) row.get("best_score")).intValue();
			Optional<Experiencia> found = Experiencia.from(game);
			if (found.isPresent() && best >= found.get().goal()) {
				total++;
			}
		}
		return total;
	}

	private void unlock(String userId, String code, Instant now) {
		try {
			jdbc.update("""
				insert into experiencia_achievements (user_id, code, game, achieved_at)
				values (?, ?, '', ?)
				""", userId, code, Timestamp.from(now));
		}
		catch (DataIntegrityViolationException alreadyUnlocked) {
			// Conquista já registrada: a chave primária garante uma única linha por pessoa/código.
		}
	}
}
