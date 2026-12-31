package com.socialcoisa.rede.games.adapters.in.web;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/** Recordes das experiências de /experiencias: valida a faixa do jogo e guarda o melhor por pessoa. */
@RestController
class ExperienceScoreController {

	private static final Map<String, Integer> MAX_SCORES = Map.ofEntries(
		Map.entry("senha", 800), Map.entry("mistureba", 700), Map.entry("torrar", 1000),
		Map.entry("mosca", 1000), Map.entry("jose", 0), Map.entry("ligado", 2000),
		Map.entry("loucura", 500), Map.entry("marcha", 2000), Map.entry("sorte", 300),
		Map.entry("boca", 0), Map.entry("deuruim", 600), Map.entry("sevira", 400),
		Map.entry("semcao", 500), Map.entry("quente", 400), Map.entry("vale", 400));

	private final JdbcTemplate jdbc;
	private final CurrentUserResolver currentUserResolver;

	ExperienceScoreController(JdbcTemplate jdbc, CurrentUserResolver currentUserResolver) {
		this.jdbc = jdbc;
		this.currentUserResolver = currentUserResolver;
	}

	record SubmitScoreRequest(String game, Integer score) {
	}

	record RankingEntry(String username, String name, int score) {
	}

	record RankingView(String game, List<RankingEntry> items) {
	}

	@PostMapping("/experiences/scores")
	Map<String, Object> submit(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) SubmitScoreRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		if (request == null || request.game() == null || !MAX_SCORES.containsKey(request.game())) {
			throw new ApiException(400, "INVALID_EXPERIENCE_GAME", "Experiência desconhecida.");
		}
		if (request.score() == null || request.score() < 0 || request.score() > MAX_SCORES.get(request.game())) {
			throw new ApiException(400, "INVALID_EXPERIENCE_SCORE", "Pontuação fora da faixa desta experiência.");
		}
		jdbc.update("""
			insert into experience_scores (user_id, game, best_score, updated_at) values (?, ?, ?, ?)
			on duplicate key update
				updated_at = case when values(best_score) > best_score then values(updated_at) else updated_at end,
				best_score = greatest(best_score, values(best_score))
			""", userId, request.game(), request.score(), Timestamp.from(Instant.now()));
		Integer best = jdbc.queryForObject(
			"select best_score from experience_scores where user_id = ? and game = ?",
			Integer.class, userId, request.game());
		return Map.of("game", request.game(), "bestScore", best == null ? request.score() : best);
	}

	@GetMapping("/experiences/leaderboard")
	RankingView leaderboard(@RequestParam(defaultValue = "senha") String game) {
		if (!MAX_SCORES.containsKey(game)) {
			throw new ApiException(400, "INVALID_EXPERIENCE_GAME", "Experiência desconhecida.");
		}
		List<RankingEntry> items = jdbc.query(
			"select u.username, u.name, s.best_score from experience_scores s join users u on u.id = s.user_id "
				+ "where s.game = ? order by s.best_score desc, s.updated_at asc, u.username asc limit 20",
			(rs, n) -> new RankingEntry(rs.getString(1), rs.getString(2), rs.getInt(3)), game);
		return new RankingView(game, items);
	}
}
