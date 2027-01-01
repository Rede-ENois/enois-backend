package com.socialcoisa.rede.dailygames;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.socialcoisa.rede.coin.application.CoinRateService;
import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.coin.domain.CoinRate;
import com.socialcoisa.rede.coin.domain.RewardEligibility;
import com.socialcoisa.rede.notifications.application.NotificationService;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.profile.domain.UserProfile;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * O prêmio em faísca dos jogos diários.
 *
 * Paga quando o dia fecha, nunca na hora da vitória: enquanto alguém pode subir de posição,
 * o placar não é definitivo. Como o desafio de ontem aceita retomada durante hoje, o dia só
 * fecha depois de amanhã — ver {@link #settleClosedDays(int)}.
 *
 * Cada crédito usa a referência `jogos:<jogo>:<dia>:<conta>`: o ledger da faísca é idempotente
 * por referência, então rodar o fechamento quantas vezes forem não duplica prêmio nem notificação.
 */
@Service
public class DailyGameRewardsService {

	private static final Logger LOG = LoggerFactory.getLogger(DailyGameRewardsService.class);

	private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");

	/**
	 * Prêmios em REAIS (centavos): R$ 5, R$ 3 e R$ 1 no pódio e R$ 0,50 para o resto que
	 * completou. O valor em faíscas sai da cotação vigente, arredondado para a faísca inteira.
	 * Quando a faísca passa de R$ 0,50, todos os prêmios em reais são multiplicados pela
	 * diferença (cotação / R$ 0,50): a R$ 0,60/faísca o multiplicador é 1,2, então R$ 0,50
	 * vira R$ 0,60, R$ 1 vira R$ 1,20 e R$ 5 viram R$ 6,00 — pagos em faíscas pela cotação.
	 */
	public static final long PRIZE_TOP1_BRL_CENTS = 500L;
	public static final long PRIZE_SECOND_BRL_CENTS = 300L;
	public static final long PRIZE_THIRD_BRL_CENTS = 100L;
	public static final long PRIZE_PARTICIPATION_BRL_CENTS = 50L;
	/** Teto da cotação usada no prêmio: R$ 0,50 por faísca (500.000 micro-reais). */
	public static final long PRIZE_RATE_CAP_MICROS = 50L * CoinRate.MICROS_PER_CENT;

	public record PrizeTier(String label, long amount) {
	}

	/** Faixa do placar (1º em diante) → faíscas, pela cotação vigente. */
	public long prizeFor(int rank) {
		return prizeFor(rank, rates.currentBrlMicros());
	}

	static long prizeFor(int rank, long rateMicros) {
		return faiscasForBrlCents(brlCentsFor(rank), rateMicros);
	}

	/**
	 * Prêmio em micro-reais depois do multiplicador: até R$ 0,50/faísca ele fica igual ao
	 * valor-base; acima disso multiplica por {@code cotação / R$ 0,50} (ex.: 60/50 = 1,2).
	 * Ex.: R$ 0,50 a R$ 0,60/faísca vira R$ 0,60; R$ 1 vira R$ 1,20; R$ 5 viram R$ 6,00.
	 */
	public static long prizeBrlMicrosAfterMultiplier(long brlCents, long rateMicros) {
		long prizeMicros = brlCents * CoinRate.MICROS_PER_CENT;
		long rate = Math.max(1L, rateMicros);
		if (rate <= PRIZE_RATE_CAP_MICROS) {
			return prizeMicros;
		}
		return (prizeMicros * rate + PRIZE_RATE_CAP_MICROS / 2) / PRIZE_RATE_CAP_MICROS;
	}

	/** Converte o prêmio (já com o multiplicador) para faíscas inteiras pela cotação vigente. */
	public static long faiscasForBrlCents(long brlCents, long rateMicros) {
		long rate = Math.max(1L, rateMicros);
		long prizeMicros = prizeBrlMicrosAfterMultiplier(brlCents, rate);
		long faiscas = Math.max(1L, (prizeMicros + rate / 2) / rate);
		return CoinService.FAIS(faiscas);
	}

	public List<PrizeTier> tiers() {
		long rateMicros = rates.currentBrlMicros();
		return List.of(
			new PrizeTier("1º lugar", prizeFor(1, rateMicros)),
			new PrizeTier("2º lugar", prizeFor(2, rateMicros)),
			new PrizeTier("3º lugar", prizeFor(3, rateMicros)),
			new PrizeTier("Demais que completaram", prizeFor(4, rateMicros)));
	}

	private static long brlCentsFor(int rank) {
		if (rank == 1) {
			return PRIZE_TOP1_BRL_CENTS;
		}
		if (rank == 2) {
			return PRIZE_SECOND_BRL_CENTS;
		}
		if (rank == 3) {
			return PRIZE_THIRD_BRL_CENTS;
		}
		return PRIZE_PARTICIPATION_BRL_CENTS;
	}

	private record Game(String key, String label, Function<LocalDate, List<String>> order) {
	}

	/** Attempts per credit when the ledger reports a concurrent movement or a lock timeout. */
	static final int MAX_ATTEMPTS = 3;

	private static final long RETRY_BACKOFF_MS = 50;

	private final CoinService coins;
	private final CoinRateService rates;
	private final NotificationService notifications;
	private final UserProfileRepository profiles;
	private final Clock clock;
	private final TransactionTemplate creditTransaction;
	private final TransactionTemplate readTransaction;
	private final List<Game> games;
	private final DailyWordService words;

	public DailyGameRewardsService(CoinService coins, CoinRateService rates, NotificationService notifications,
			UserProfileRepository profiles, Clock clock, PlatformTransactionManager transactionManager,
			DailyWordService word, DailyMazeService maze, DailyBlocksService blocks) {
		this.coins = coins;
		this.rates = rates;
		this.notifications = notifications;
		this.profiles = profiles;
		this.clock = clock;
		this.creditTransaction = new TransactionTemplate(transactionManager);
		this.creditTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		this.readTransaction = new TransactionTemplate(transactionManager);
		this.readTransaction.setReadOnly(true);
		this.words = word;
		this.games = List.of(
			new Game("palavras", "Palavras", word::payoutOrder),
			new Game("labirinto", "Labirinto", maze::payoutOrder),
			new Game("blocos", "Blocos", blocks::payoutOrder));
	}

	public LocalDate today() {
		return LocalDate.now(clock.withZone(ZONE));
	}

	/**
	 * Closes and pays the closed days up to `lookbackDays` ago. The lookback catches days that
	 * closed while the application was down; idempotency makes the repetition harmless, and a
	 * credit that failed in one run is paid by the next.
	 */
	public int settleClosedDays(int lookbackDays) {
		LocalDate today = today();
		int paid = 0;
		for (int ago = 2; ago <= lookbackDays; ago++) {
			paid += settle(today.minusDays(ago));
		}
		return paid;
	}

	/**
	 * Pays one day's ranking in the three games and returns how many new credits were made.
	 *
	 * Each credit (ledger entries + notification) commits on its own: a failure on one account
	 * leaves everybody else paid. Ranks are counted among the eligible accounts only, so the
	 * prize of an ineligible account goes to the next person instead of disappearing.
	 */
	public int settle(LocalDate day) {
		long rateMicros = rates.currentBrlMicros();
		int paid = 0;
		for (Game game : games) {
			List<String> ranked = eligible(game.order().apply(day), day);
			for (int i = 0; i < ranked.size(); i++) {
				if (grantWithRetry(game, day, ranked.get(i), i + 1, rateMicros)) {
					paid++;
				}
			}
		}
		return paid;
	}

	/**
	 * Same rule as the other farmable rewards: verified identity and an account that existed for
	 * the whole new-account window before the challenge day started, so the answer does not change
	 * between runs and accounts created on the day never qualify.
	 */
	private List<String> eligible(List<String> ranked, LocalDate day) {
		if (ranked.isEmpty()) {
			return ranked;
		}
		Instant dayStart = day.atStartOfDay(ZONE).toInstant();
		Set<String> allowed = readTransaction.execute(status -> profiles.findAllByIds(ranked).stream()
			.filter(profile -> profile.identityVerified()
				&& RewardEligibility.isEstablished(profile.createdAt(), dayStart))
			.map(UserProfile::id)
			.collect(Collectors.toSet()));
		return ranked.stream().filter(allowed::contains).toList();
	}

	private boolean grantWithRetry(Game game, LocalDate day, String userId, int rank, long rateMicros) {
		for (int attempt = 1;; attempt++) {
			try {
				return Boolean.TRUE.equals(
					creditTransaction.execute(status -> grant(game, day, userId, rank, rateMicros)));
			}
			catch (RuntimeException failure) {
				if (!isTransient(failure) || attempt >= MAX_ATTEMPTS) {
					LOG.warn("daily_game_reward_failed game={} day={} rank={} attempts={} error={}", game.key(), day, rank,
						attempt, failure instanceof ApiException api ? api.code() : failure.getClass().getSimpleName());
					return false;
				}
				pause(RETRY_BACKOFF_MS * attempt);
			}
		}
	}

	private static boolean isTransient(RuntimeException failure) {
		return failure instanceof ApiException api ? "COIN_CONCURRENCY".equals(api.code())
			: failure instanceof TransientDataAccessException;
	}

	private static void pause(long millis) {
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
		}
	}

	private boolean grant(Game game, LocalDate day, String userId, int rank, long rateMicros) {
		String ref = "jogos:" + game.key() + ":" + day + ":" + userId;
		if (coins.hasReward(ref)) {
			return false;
		}
		long amount = prizeFor(rank, rateMicros);
		boolean acheFacil = "palavras".equals(game.key()) && words != null && words.acheFacilBonus(day, userId);
		boolean doubled = !acheFacil && "palavras".equals(game.key()) && words != null
			&& words.doubleBonus(day, userId);
		if (acheFacil) {
			amount *= 4;
		}
		else if (doubled) {
			amount *= 2;
		}
		String bonusLabel = acheFacil ? " — Ache Fácil" : doubled ? " — aposta dobrada" : "";
		coins.reward(userId, amount, ref, "Jogo diário " + game.label() + " de " + day + " (" + rank + "º lugar)"
			+ bonusLabel);
		notifications.create(userId, "JOGO_DIARIO", "", "Faíscas do jogo diário",
			"Você ficou em " + rank + "º lugar em " + game.label() + " de " + day + " e ganhou "
				+ formatFaiscas(amount) + " faíscas" + (acheFacil ? " (Ache Fácil)." : doubled ? " (aposta dobrada)." : "."),
			"/carteira", "Ver carteira");
		return true;
	}

	/** Mostra o prêmio sem casas à toa. */
	private static String formatFaiscas(long mf) {
		return java.math.BigDecimal.valueOf(mf, 3).stripTrailingZeros().toPlainString();
	}
}
