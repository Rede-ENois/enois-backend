package com.socialcoisa.rede.games.adapters.in.web;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.coin.application.CoinRateService;
import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.coin.domain.RewardEligibility;
import com.socialcoisa.rede.dailygames.DailyGameRewardsService;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.profile.domain.UserProfile;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/**
 * Recordes das experiências de /experiencias: valida a faixa do jogo, guarda o melhor por pessoa
 * e paga uma recompensa de participação (mesma regra em reais dos jogos diários, convertida pela
 * cotação vigente) uma vez por jogo ao dia para contas verificadas e com mais de 7 dias.
 */
@RestController
class ExperienceScoreController {

	private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");

	/** Teto de pontuação por experiência; o frontend nunca passa disso. */
	static final Map<String, Integer> MAX_SCORES = Map.ofEntries(
		Map.entry("senha", 800), Map.entry("mistureba", 2000), Map.entry("torrar", 1500),
		Map.entry("mosca", 1500), Map.entry("jose", 0), Map.entry("ligado", 2500),
		Map.entry("loucura", 500), Map.entry("marcha", 2500), Map.entry("sorte", 300),
		Map.entry("boca", 0), Map.entry("deuruim", 3000), Map.entry("sevira", 400),
		Map.entry("semcao", 500), Map.entry("quente", 500), Map.entry("vale", 400),
		Map.entry("ritmo", 6000), Map.entry("pesca", 3000), Map.entry("circuito", 2500),
		Map.entry("leilao", 5000));

	/** Pontuação mínima para merecer a recompensa do dia naquela experiência. */
	static final Map<String, Integer> MIN_REWARD_SCORES = Map.ofEntries(
		Map.entry("senha", 300), Map.entry("mistureba", 300), Map.entry("torrar", 400),
		Map.entry("mosca", 300), Map.entry("ligado", 300), Map.entry("marcha", 300),
		Map.entry("deuruim", 300), Map.entry("quente", 100), Map.entry("ritmo", 300),
		Map.entry("pesca", 200), Map.entry("circuito", 200), Map.entry("leilao", 200));

	private final JdbcTemplate jdbc;
	private final CurrentUserResolver currentUserResolver;
	private final CoinService coins;
	private final CoinRateService rates;
	private final UserProfileRepository profiles;
	private final Clock clock;

	ExperienceScoreController(JdbcTemplate jdbc, CurrentUserResolver currentUserResolver, CoinService coins,
			CoinRateService rates, UserProfileRepository profiles, Clock clock) {
		this.jdbc = jdbc;
		this.currentUserResolver = currentUserResolver;
		this.coins = coins;
		this.rates = rates;
		this.profiles = profiles;
		this.clock = clock;
	}

	record SubmitScoreRequest(String game, Integer score) {
	}

	record RankingEntry(String username, String name, int score) {
	}

	record RankingView(String game, List<RankingEntry> items) {
	}

	/** Resultado da recompensa diária: GRANTED, ALREADY_CLAIMED, INELIGIBLE ou BELOW_GOAL. */
	record RewardView(boolean granted, long amount, String status) {
	}

	record SubmitResult(String game, int bestScore, RewardView reward) {
	}

	record PrizeTier(String label, long amount) {
	}

	record PrizeTable(String rule, List<PrizeTier> tiers) {
	}

	@PostMapping("/experiences/scores")
	SubmitResult submit(@RequestHeader(value = "X-Session-Token", required = false) String token,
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
			""", userId, request.game(), request.score(), Timestamp.from(Instant.now(clock)));
		Integer best = jdbc.queryForObject(
			"select best_score from experience_scores where user_id = ? and game = ?",
			Integer.class, userId, request.game());
		int bestScore = best == null ? request.score() : best;
		return new SubmitResult(request.game(), bestScore, grantDailyReward(userId, request.game(), request.score()));
	}

	@GetMapping("/experiences/rewards")
	PrizeTable rewards() {
		long amount = participationPrize(rates.currentBrlMicros());
		return new PrizeTable(
			"Um prêmio de participação por experiência ao dia para contas verificadas com mais de 7 dias, "
				+ "convertido pela cotação vigente. A pontuação é validada e o recorde fica no ranking.",
			List.of(new PrizeTier("Meta atingida (1× por jogo ao dia)", amount)));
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

	private RewardView grantDailyReward(String userId, String game, int score) {
		long amount = participationPrize(rates.currentBrlMicros());
		int goal = MIN_REWARD_SCORES.getOrDefault(game, Integer.MAX_VALUE);
		if (score < goal) {
			return new RewardView(false, amount, "BELOW_GOAL");
		}
		Instant now = clock.instant();
		Optional<UserProfile> profile = profiles.findById(userId);
		if (profile.isEmpty() || !profile.get().identityVerified()
				|| !RewardEligibility.isEstablished(profile.get().createdAt(), now)) {
			return new RewardView(false, amount, "INELIGIBLE");
		}
		LocalDate day = LocalDate.now(clock.withZone(ZONE));
		String ref = "experiencias:" + game + ":" + day + ":" + userId;
		if (coins.hasReward(ref)) {
			return new RewardView(false, amount, "ALREADY_CLAIMED");
		}
		try {
			coins.reward(userId, amount, ref, "Experiência " + game + " de " + day + " (meta atingida)");
			return new RewardView(true, amount, "GRANTED");
		}
		catch (DataIntegrityViolationException raced) {
			return new RewardView(false, amount, "ALREADY_CLAIMED");
		}
	}

	/** Mesma regra de conversão dos jogos diários: R$ 0,50 de participação pela cotação vigente. */
	private static long participationPrize(long rateMicros) {
		return DailyGameRewardsService.faiscasForBrlCents(DailyGameRewardsService.PRIZE_PARTICIPATION_BRL_CENTS,
			rateMicros);
	}
}
