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

import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.coin.application.port.out.CoinLedgerRepository;
import com.socialcoisa.rede.coin.domain.RewardEligibility;
import com.socialcoisa.rede.games.domain.Experiencia;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.profile.domain.UserProfile;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/**
 * Resultado das brincadeiras de /experiencias: prêmio diário pequeno em faíscas e, nos jogos
 * com risco, devolução de faíscas ao cofre por erro.
 *
 * <p>O prêmio é fixo por jogo (5 faíscas = R$ 0,05 pela cotação inicial), pago uma vez por jogo
 * ao dia apenas para conta verificada e estabelecida; a referência no ledger é
 * {@code experiencias:<jogo>:<dia>:<conta>}. Jogos com perda (hoje o Eco) devolvem ao cofre
 * {@code lossPerMistakeFais} por erro, limitado ao saldo disponível, com referência
 * {@code experiencias:<jogo>:perda:<conta>:<rodada>} para o retry da mesma rodada não cobrar
 * duas vezes.</p>
 */
@RestController
@RequestMapping("/experiencias")
class ExperienciasController {

	private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");

	private final CoinService coins;
	private final UserProfileRepository profiles;
	private final CurrentUserResolver currentUserResolver;
	private final Clock clock;

	ExperienciasController(CoinService coins, UserProfileRepository profiles,
			CurrentUserResolver currentUserResolver, Clock clock) {
		this.coins = coins;
		this.profiles = profiles;
		this.currentUserResolver = currentUserResolver;
		this.clock = clock;
	}

	record ResultadoRequest(String game, Integer score, Long durationMs, Integer mistakes, String runId) {
	}

	record ResultadoView(String game, int score, int goal, long rewardMf, String status, long lostMf) {
	}

	record RegraView(String id, int goal, long rewardMf, long minDurationMs, int maxScore, long lossPerMistakeMf) {
	}

	record RegrasView(List<RegraView> games) {
	}

	@GetMapping("/regras")
	RegrasView regras() {
		return new RegrasView(Arrays.stream(Experiencia.values())
			.map(jogo -> new RegraView(jogo.id(), jogo.goal(), rewardPerDay(jogo), jogo.minDurationMs(),
				jogo.maxScore(), CoinService.FAIS(jogo.lossPerMistakeFais())))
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
		int mistakes = request.mistakes() == null ? 0 : request.mistakes();
		if (mistakes < 0 || mistakes > jogo.maxMistakes()) {
			throw new ApiException(400, "EXPERIENCIA_ERROS_INVALIDOS",
				"Quantidade de erros fora da faixa desta brincadeira.");
		}
		LocalDate day = LocalDate.now(clock.withZone(ZONE));
		long lostMf = applyLoss(userId, jogo, mistakes, day, request.runId());
		long rewardMf = rewardPerDay(jogo);
		return new ResultadoView(jogo.id(), score, jogo.goal(), rewardMf,
			grantDailyReward(userId, jogo, score, rewardMf, day), lostMf);
	}

	/** Devolve ao cofre as faíscas dos erros; o retry da mesma rodada devolve o valor já debitado. */
	private long applyLoss(String userId, Experiencia jogo, int mistakes, LocalDate day, String runId) {
		if (jogo.lossPerMistakeFais() <= 0 || mistakes <= 0) {
			return 0L;
		}
		if (runId == null || !runId.trim().matches("[A-Za-z0-9_-]{8,80}")) {
			throw new ApiException(400, "EXPERIENCIA_RODADA_INVALIDA", "Identificador da rodada invalido.");
		}
		String ref = "experiencias:" + jogo.id() + ":perda:" + userId + ":" + runId.trim();
		long already = coins.lossOf(userId, ref);
		if (already > 0) {
			return already;
		}
		long requested = CoinService.FAIS((long) jogo.lossPerMistakeFais() * mistakes);
		try {
			return coins.loseToTreasury(userId, requested, ref,
				"Brincadeira " + jogo.id() + ": " + mistakes + " erro(s) em " + day);
		}
		catch (CoinLedgerRepository.DuplicateEntry raced) {
			return coins.lossOf(userId, ref);
		}
	}

	private String grantDailyReward(String userId, Experiencia jogo, int score, long rewardMf, LocalDate day) {
		if (score < jogo.goal()) {
			return "BELOW_GOAL";
		}
		Optional<UserProfile> profile = profiles.findById(userId);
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

	/** Prêmio diário fixo por jogo, em faíscas inteiras (5 faíscas = R$ 0,05 na cotação inicial). */
	private long rewardPerDay(Experiencia jogo) {
		return CoinService.FAIS(jogo.rewardFais());
	}
}
