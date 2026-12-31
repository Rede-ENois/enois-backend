package com.socialcoisa.rede.games.adapters.in.web;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.coin.application.CoinRateService;
import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.coin.domain.RewardEligibility;
import com.socialcoisa.rede.dailygames.DailyGameRewardsService;
import com.socialcoisa.rede.games.domain.Experiencia;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.profile.domain.UserProfile;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/**
 * Resultado das brincadeiras de /experiencias e recompensa diária em faíscas.
 *
 * <p>A regra econômica é a mesma dos jogos diários: R$ 0,50 de participação convertidos pela
 * cotação vigente (arredondado para faísca inteira), pagos uma vez por jogo ao dia apenas para
 * conta verificada e estabelecida. A referência no ledger é
 * {@code experiencias:<jogo>:<dia>:<conta>}, então repetir o envio não paga duas vezes.</p>
 */
@RestController
@RequestMapping("/experiencias")
class ExperienciasController {

	private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");

	private final CoinService coins;
	private final CoinRateService rates;
	private final UserProfileRepository profiles;
	private final CurrentUserResolver currentUserResolver;
	private final Clock clock;

	ExperienciasController(CoinService coins, CoinRateService rates, UserProfileRepository profiles,
			CurrentUserResolver currentUserResolver, Clock clock) {
		this.coins = coins;
		this.rates = rates;
		this.profiles = profiles;
		this.currentUserResolver = currentUserResolver;
		this.clock = clock;
	}

	record ResultadoRequest(String game, Integer score, Long durationMs) {
	}

	record ResultadoView(String game, int score, int goal, long rewardMf, String status) {
	}

	record RegraView(String id, int goal, long rewardMf, long minDurationMs, int maxScore) {
	}

	record RegrasView(List<RegraView> games) {
	}

	@GetMapping("/regras")
	RegrasView regras() {
		long rewardMf = rewardPerDay();
		return new RegrasView(Arrays.stream(Experiencia.values())
			.map(jogo -> new RegraView(jogo.id(), jogo.goal(), rewardMf, jogo.minDurationMs(), jogo.maxScore()))
			.toList());
	}

	@PostMapping("/resultado")
	ResultadoView resultado(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) ResultadoRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		if (request == null || request.game() == null) {
			throw new ApiException(400, "EXPERIENCIA_INVALIDA", "Informe a brincadeira.");
		}
		Experiencia jogo = Experiencia.from(request.game())
			.orElseThrow(() -> new ApiException(400, "EXPERIENCIA_DESCONHECIDA",
				"Brincadeira desconhecida."));
		int score = request.score() == null ? -1 : request.score();
		if (score < 0 || score > jogo.maxScore()) {
			throw new ApiException(400, "EXPERIENCIA_PONTUACAO_INVALIDA",
				"Pontuacao fora da faixa desta brincadeira.");
		}
		long duration = request.durationMs() == null ? -1L : request.durationMs();
		if (duration < jogo.minDurationMs() || duration > jogo.maxDurationMs()) {
			throw new ApiException(400, "EXPERIENCIA_DURACAO_INVALIDA",
				"Duracao da partida fora da faixa desta brincadeira.");
		}
		long rewardMf = rewardPerDay();
		return new ResultadoView(jogo.id(), score, jogo.goal(), rewardMf,
			grantDailyReward(userId, jogo, score, rewardMf));
	}

	private String grantDailyReward(String userId, Experiencia jogo, int score, long rewardMf) {
		if (score < jogo.goal()) {
			return "BELOW_GOAL";
		}
		Instant now = clock.instant();
		Optional<UserProfile> profile = profiles.findById(userId);
		LocalDate day = LocalDate.now(clock.withZone(ZONE));
		Instant dayStart = day.atStartOfDay(ZONE).toInstant();
		if (profile.isEmpty() || !profile.get().identityVerified()
				|| !RewardEligibility.isEstablished(profile.get().createdAt(), dayStart)) {
			return "INELIGIBLE";
		}
		String ref = "experiencias:" + jogo.id() + ":" + day + ":" + userId;
		if (coins.hasReward(ref)) {
			return "ALREADY_CLAIMED";
		}
		try {
			coins.reward(userId, rewardMf, ref, "Brincadeira " + jogo.id() + " de " + day + " (meta atingida)");
			return "GRANTED";
		}
		catch (DataIntegrityViolationException raced) {
			return "ALREADY_CLAIMED";
		}
	}

	/** Mesma regra de conversão dos jogos diários: R$ 0,50 de participação pela cotação vigente. */
	private long rewardPerDay() {
		return DailyGameRewardsService.faiscasForBrlCents(DailyGameRewardsService.PRIZE_PARTICIPATION_BRL_CENTS,
			rates.currentBrlMicros());
	}
}
