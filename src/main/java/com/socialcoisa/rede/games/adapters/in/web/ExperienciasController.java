package com.socialcoisa.rede.games.adapters.in.web;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.coin.application.port.out.CoinLedgerRepository;
import com.socialcoisa.rede.coin.domain.RewardEligibility;
import com.socialcoisa.rede.games.application.ExperienciasAchievementsService;
import com.socialcoisa.rede.games.domain.Experiencia;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.profile.domain.UserProfile;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/**
 * Resultado das brincadeiras de /experiencias: prêmio pequeno em faíscas por partida, perda devolvida
 * ao cofre nos jogos com risco, rodada emitida pelo servidor e ranking com ordenação estável.
 *
 * <p>Cada partida começa em {@code POST /rodada}: o servidor cria a rodada com horário próprio e
 * um id único. No envio do resultado a rodada precisa existir, ser da mesma pessoa/jogo e ainda
 * estar aberta; a duração informada precisa bater com o tempo do servidor (tolerância de rede) e a
 * pontuação passa por uma checagem de plausibilidade (ritmo máximo de pontos no Na Mosca; no Eco,
 * só somas de níveis válidas e tempo mínimo para reproduzir a sequência). A rodada é marcada como
 * usada na mesma transação do resultado, então retry não paga nem pontua duas vezes.</p>
 */
@RestController
@RequestMapping("/experiencias")
class ExperienciasController {

	private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
	private static final int DAILY_RUN_LIMIT = 80;
	private static final int RANKING_LIMIT = 20;
	private static final long DURATION_TOLERANCE_MS = 10_000L;
	private static final long ECO_MIN_TIME_TOLERANCE_MS = 1_000L;
	/** Bônus único por rodada que supera o recorde global de outra conta (10 faíscas). */
	private static final int RECORD_BONUS_FAIS = 10;

	private final CoinService coins;
	private final UserProfileRepository profiles;
	private final CurrentUserResolver currentUserResolver;
	private final JdbcTemplate jdbc;
	private final Clock clock;
	private final ExperienciasAchievementsService achievements;

	ExperienciasController(CoinService coins, UserProfileRepository profiles,
			CurrentUserResolver currentUserResolver, JdbcTemplate jdbc, Clock clock,
			ExperienciasAchievementsService achievements) {
		this.coins = coins;
		this.profiles = profiles;
		this.currentUserResolver = currentUserResolver;
		this.jdbc = jdbc;
		this.clock = clock;
		this.achievements = achievements;
	}

	record RodadaRequest(String game) {
	}

	record RodadaView(String runId, String game, long seed, long startedAt) {
	}

	record ResultadoRequest(String game, Integer score, Long durationMs, Integer mistakes, String runId) {
	}

	record ResultadoView(String game, int score, int goal, long rewardMf, String status, long lostMf,
			boolean lossWaived, long recordBonusMf, int bestScore, int rank) {
	}

	record RegraView(String id, int goal, long rewardMf, long minDurationMs, int maxScore, long lossPerMistakeMf) {
	}

	record RegrasView(List<RegraView> games) {
	}

	record RankingEntryView(int position, String username, String name, int score) {
	}

	record RankingView(String game, List<RankingEntryView> entries) {
	}

	record PerfilJogoView(String id, int bestScore, int rank) {
	}

	record PerfilView(int streakDays, int longestStreak, boolean playedToday, List<PerfilJogoView> games) {
	}


	private record RunRow(String userId, String game, String status, Instant startedAt, Integer score, Long durationMs,
			Integer mistakes, long lostMf, String rewardStatus, boolean lossWaived, long recordBonusMf) {
	}

	private record RecordRow(String userId, int score) {
	}

	@GetMapping("/regras")
	RegrasView regras() {
		return new RegrasView(Arrays.stream(Experiencia.values())
			.map(jogo -> new RegraView(jogo.id(), jogo.goal(), rewardPerDay(jogo), jogo.minDurationMs(),
				jogo.maxScore(), CoinService.FAIS(jogo.lossPerMistakeFais())))
			.toList());
	}

	@PostMapping("/rodada")
	RodadaView rodada(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody(required = false) RodadaRequest request) {
		String userId = currentUserResolver.resolve(token).id().value();
		if (request == null || request.game() == null) {
			throw new ApiException(400, "EXPERIENCIA_INVALIDA", "Informe a brincadeira.");
		}
		Experiencia jogo = Experiencia.from(request.game())
			.orElseThrow(() -> new ApiException(400, "EXPERIENCIA_DESCONHECIDA",
				"Brincadeira desconhecida."));
		Instant now = clock.instant();
		Integer recent = jdbc.queryForObject(
			"select count(*) from experiencia_runs where user_id = ? and game = ? and started_at >= ?",
			Integer.class, userId, jogo.id(), Timestamp.from(now.minus(Duration.ofHours(24))));
		if (recent != null && recent >= DAILY_RUN_LIMIT) {
			throw new ApiException(429, "EXPERIENCIA_LIMITE_RODADAS",
				"Muitas rodadas em 24 horas; tente de novo mais tarde.");
		}
		String runId = UUID.randomUUID().toString();
		long seed = ThreadLocalRandom.current().nextLong(1, Integer.MAX_VALUE);
		jdbc.update("""
			insert into experiencia_runs (id, user_id, game, seed, started_at, status, mistakes, lost_mf)
			values (?, ?, ?, ?, ?, 'STARTED', 0, 0)
			""", runId, userId, jogo.id(), seed, Timestamp.from(now));
		return new RodadaView(runId, jogo.id(), seed, now.toEpochMilli());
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
		String runId = request.runId() == null ? "" : request.runId().trim();
		if (!runId.matches("[A-Za-z0-9_-]{8,80}")) {
			throw new ApiException(400, "EXPERIENCIA_RODADA_INVALIDA", "Identificador da rodada invalido.");
		}
		RunRow run = loadRun(runId);
		if (run == null || !run.userId().equals(userId) || !run.game().equals(jogo.id())) {
			throw new ApiException(400, "EXPERIENCIA_RODADA_INVALIDA", "Rodada desconhecida para esta brincadeira.");
		}
		if ("SUBMITTED".equals(run.status())) {
			int storedScore = run.score() == null ? 0 : run.score();
			long storedDuration = run.durationMs() == null ? duration : run.durationMs();
			int storedMistakes = run.mistakes() == null ? 0 : run.mistakes();
			if (storedScore != score || storedDuration != duration || storedMistakes != mistakes) {
				throw new ApiException(409, "EXPERIENCIA_RODADA_JA_USADA", "Esta rodada ja foi concluida.");
			}
			long rewardMf = rewardPerDay(jogo);
			String storedStatus = run.rewardStatus() == null ? "ALREADY_CLAIMED" : run.rewardStatus();
			int bestScore = updateScore(userId, jogo.id(), storedScore, clock.instant());
			return new ResultadoView(jogo.id(), storedScore, jogo.goal(), rewardMf, storedStatus, run.lostMf(),
				run.lossWaived(), run.recordBonusMf(), bestScore, rankOf(jogo.id(), userId));
		}
		if (!"STARTED".equals(run.status())) {
			throw new ApiException(409, "EXPERIENCIA_RODADA_JA_USADA", "Esta rodada ja foi concluida.");
		}
		Instant now = clock.instant();
		long serverElapsed = Math.max(0L, Duration.between(run.startedAt(), now).toMillis());
		if (serverElapsed > jogo.maxDurationMs() + 60_000L
				|| Math.abs(serverElapsed - duration) > DURATION_TOLERANCE_MS) {
			throw new ApiException(400, "EXPERIENCIA_DURACAO_INVALIDA",
				"Duracao da partida nao corresponde a rodada.");
		}
		long effectiveMs = Math.max(1L, Math.min(serverElapsed, duration));
		if (!scorePlausible(jogo, score, effectiveMs)) {
			throw new ApiException(400, "EXPERIENCIA_PONTUACAO_INVALIDA",
				"Pontuacao fora do plausivel para esta rodada.");
		}
		int claimed = jdbc.update("""
			update experiencia_runs
			set status = 'SUBMITTED', submitted_at = ?, score = ?, duration_ms = ?, mistakes = ?
			where id = ? and user_id = ? and status = 'STARTED'
			""", Timestamp.from(now), score, duration, mistakes, runId, userId);
		if (claimed != 1) {
			throw new ApiException(409, "EXPERIENCIA_RODADA_JA_USADA", "Esta rodada ja foi concluida.");
		}
		LocalDate day = LocalDate.now(clock.withZone(ZONE));
		// Competitividade: bater a meta, superar o próprio recorde ou superar o recorde global de
		// outra pessoa perdoa a perda de faíscas dos erros desta rodada.
		int personalBestBefore = personalBest(userId, jogo.id());
		RecordRow topBefore = topRecord(jogo.id());
		boolean beatsOtherRecord = topBefore != null && !topBefore.userId().equals(userId)
				&& score > topBefore.score();
		boolean lossWaived = mistakes > 0 && jogo.lossPerMistakeFais() > 0
				&& (score >= jogo.goal()
					|| (personalBestBefore > 0 && score > personalBestBefore) || beatsOtherRecord);
		long lostMf = lossWaived ? 0L : applyLoss(userId, jogo, mistakes, day, runId);
		if (lostMf > 0) {
			jdbc.update("update experiencia_runs set lost_mf = ? where id = ?", lostMf, runId);
		}
		long rewardMf = rewardPerDay(jogo);
		String status = grantMatchReward(userId, jogo, score, rewardMf, day, runId);
		long recordBonusMf = grantRecordBonus(userId, jogo, beatsOtherRecord, day, runId);
		jdbc.update("""
			update experiencia_runs
			set reward_status = ?, loss_waived = ?, record_bonus_mf = ?
			where id = ?
			""", status, lossWaived, recordBonusMf, runId);
		int bestScore = updateScore(userId, jogo.id(), score, now);
		achievements.evaluate(userId, jogo, score, now);
		int rank = rankOf(jogo.id(), userId);
		return new ResultadoView(jogo.id(), score, jogo.goal(), rewardMf, status, lostMf, lossWaived,
			recordBonusMf, bestScore, rank);
	}

	private RunRow loadRun(String runId) {
		List<RunRow> rows = jdbc.query(
			"select user_id, game, status, started_at, score, duration_ms, mistakes, lost_mf, reward_status, "
				+ "loss_waived, record_bonus_mf from experiencia_runs where id = ?",
			(rs, rowNum) -> new RunRow(rs.getString("user_id"), rs.getString("game"), rs.getString("status"),
				rs.getTimestamp("started_at").toInstant(), (Integer) rs.getObject("score"),
				rs.getObject("duration_ms") == null ? null : rs.getLong("duration_ms"), rs.getInt("mistakes"),
				rs.getLong("lost_mf"), rs.getString("reward_status"), rs.getBoolean("loss_waived"),
				rs.getLong("record_bonus_mf")),
			runId);
		return rows.isEmpty() ? null : rows.get(0);
	}

	/** Placar plausível para o tempo efetivo da rodada (servidor x cliente, o menor dos dois). */
	private boolean scorePlausible(Experiencia jogo, int score, long effectiveMs) {
		if (jogo == Experiencia.ECO) {
			if (ecoLevelsForScore(score) < 0) {
				return false;
			}
			int levels = ecoLevelsForScore(score);
			if (levels == 0) {
				return true;
			}
			return effectiveMs + ECO_MIN_TIME_TOLERANCE_MS >= ecoMinimumMs(levels);
		}
		if (jogo == Experiencia.PARES) {
			// Memória de pares: 100 por par + 20 de bônus por combo + 200 ao completar; ritmo generoso
			// para impedir salto instantâneo no ranking.
			long cap = 300L + (effectiveMs * 400L) / 1_000L;
			return score <= Math.min(jogo.maxScore(), cap);
		}
		if (jogo == Experiencia.GATOS) {
			// Gatos: 10 por peça encaixada + linhas (100/300/500/800) + 50 por combo; o teto
			// teórico com hard drops encadeados fica abaixo de ~450 pts/s, então 500 + 250 pts/s
			// cobre jogo rápido de verdade e barra saltos instantâneos no ranking.
			long cap = 500L + (effectiveMs * 250L) / 1_000L;
			return score <= Math.min(jogo.maxScore(), cap);
		}
		if (jogo == Experiencia.DESVIA) {
			// Desvia soma 16 pts/s de distância, 60 por estrela (uma a cada 1,7 s ou mais) e 25 por
			// rasante (meteoro a cada 0,42 s no mínimo): o teto teórico fica abaixo de 140 pts/s.
			long cap = 500L + (effectiveMs * 180L) / 1_000L;
			return score <= Math.min(jogo.maxScore(), cap);
		}
		if (jogo == Experiencia.LABIRINTO) {
			// Labirinto paga 300 por sala concluída e 100 por estrela; uma sala leva pelo menos ~2 s
			// rolando de verdade, então 250 pts/s (mais 400 de folga) cobre jogo rápido legítimo e
			// barra saltos instantâneos no ranking.
			long cap = 400L + (effectiveMs * 250L) / 1_000L;
			return score <= Math.min(jogo.maxScore(), cap);
		}
		if (jogo == Experiencia.CIRCUITO) {
			// Circuito paga 200 por quadro ligado; cada quadro exige girar vários tubos e energizar,
			// então 180 pts/s (mais 400 de folga) cobre jogo rápido legítimo e barra saltos no ranking.
			long cap = 400L + (effectiveMs * 180L) / 1_000L;
			return score <= Math.min(jogo.maxScore(), cap);
		}
		if (jogo == Experiencia.CESTA) {
			// Cesta paga 150 por bola mais 50 de bola limpa; cada arremesso leva ~1 s de voo e
			// reposicionamento, então 220 pts/s (mais 300 de folga) cobre jogo rápido e barra saltos.
			long cap = 300L + (effectiveMs * 220L) / 1_000L;
			return score <= Math.min(jogo.maxScore(), cap);
		}
		if (jogo == Experiencia.PULA) {
			// Pula soma 10 pts/s de distância e 100 por moeda (moedas espaçadas em ~1 s); o teto
			// teórico fica bem abaixo de 120 pts/s, então 220 pts/s (mais 300 de folga) cobre jogo
			// rápido legítimo e barra saltos instantâneos no ranking.
			long cap = 300L + (effectiveMs * 220L) / 1_000L;
			return score <= Math.min(jogo.maxScore(), cap);
		}
		if (jogo == Experiencia.BALANCA) {
			// Balanca soma 10 pts/s de sobrevivencia e 50 por peso equilibrado (um a cada ~1,8 s);
			// o teto teorico fica abaixo de 50 pts/s, entao 200 pts/s (mais 300 de folga) cobre
			// jogo rapido legitimo e barra saltos instantaneos no ranking.
			long cap = 300L + (effectiveMs * 200L) / 1_000L;
			return score <= Math.min(jogo.maxScore(), cap);
		}
		if (jogo == Experiencia.TRACO) {
			// Traco paga 200 por sala concluida; desenhar a rampa e rolar a bola leva pelo menos ~1 s
			// por sala, entao 220 pts/s (mais 300 de folga) cobre jogo rapido legitimo e barra saltos.
			long cap = 300L + (effectiveMs * 220L) / 1_000L;
			return score <= Math.min(jogo.maxScore(), cap);
		}
		if (jogo == Experiencia.QUEBRA_CABECA) {
			// Quebra-cabeca paga 200 por tabuleiro 3x3 e 400 por 4x4 (sempre multiplo de 200);
			// deslizar as pecas ate a solucao leva pelo menos ~1 s por tabuleiro, entao 240 pts/s
			// (mais 300 de folga) cobre jogo rapido legitimo e barra saltos instantaneos.
			if (score % 200 != 0) {
				return false;
			}
			long cap = 300L + (effectiveMs * 240L) / 1_000L;
			return score <= Math.min(jogo.maxScore(), cap);
		}
		long ratePerSecond = jogo == Experiencia.EMPILHA || jogo == Experiencia.RITMO
				|| jogo == Experiencia.ANZOL ? 600L : 1_200L;
		long cap = 500L + (effectiveMs * ratePerSecond) / 1_000L;
		return score <= Math.min(jogo.maxScore(), cap);
	}

	/** Soma triangular de 100 por nível (0, 100, 300, 600, ..., 7800); -1 quando não é placar válido. */
	private static int ecoLevelsForScore(int score) {
		if (score == 0) {
			return 0;
		}
		if (score % 100 != 0) {
			return -1;
		}
		int units = score / 100;
		long disc = 1L + 8L * units;
		long root = (long) Math.sqrt(disc);
		if (root * root != disc || (root - 1) % 2 != 0) {
			return -1;
		}
		int levels = (int) ((root - 1) / 2);
		return levels >= 1 && levels <= 12 ? levels : -1;
	}

	/** Tempo mínimo para o motor mostrar todos os níveis completados (sem contar o tempo de resposta). */
	private static long ecoMinimumMs(int levels) {
		long total = 0;
		for (int level = 1; level <= levels; level++) {
			long interval = Math.max(360L, 620L - (level - 1L) * 20L);
			long pads = level + 2L;
			total += (level == 1 ? 450L : 650L) + pads * interval + 160L;
		}
		return total;
	}

	/**
	 * Sequência diária: dias consecutivos com pelo menos uma rodada validada (Na Mosca ou Eco),
	 * considerando o fuso America/Sao_Paulo. Quem jogou ontem mantém a sequência viva até o fim de
	 * hoje; o recorde de cada jogo vem junto com a posição no ranking.
	 */
	@GetMapping("/perfil")
	PerfilView perfil(@RequestHeader(value = "X-Session-Token", required = false) String token) {
		String userId = currentUserResolver.resolve(token).id().value();
		Instant since = clock.instant().minus(Duration.ofDays(400));
		List<Instant> instants = jdbc.query("""
			select submitted_at from experiencia_runs
			where user_id = ? and status = 'SUBMITTED' and submitted_at >= ?
			""", (rs, rowNum) -> rs.getTimestamp("submitted_at").toInstant(), userId, Timestamp.from(since));
		LocalDate today = LocalDate.now(clock.withZone(ZONE));
		TreeSet<LocalDate> days = new TreeSet<>();
		for (Instant instant : instants) {
			if (instant != null) {
				days.add(instant.atZone(ZONE).toLocalDate());
			}
		}
		boolean playedToday = days.contains(today);
		int streak = 0;
		LocalDate cursor = playedToday ? today : today.minusDays(1);
		while (days.contains(cursor)) {
			streak++;
			cursor = cursor.minusDays(1);
		}
		int longest = 0;
		int run = 0;
		LocalDate previous = null;
		for (LocalDate day : days) {
			run = previous != null && day.equals(previous.plusDays(1)) ? run + 1 : 1;
			longest = Math.max(longest, run);
			previous = day;
		}
		List<PerfilJogoView> games = new ArrayList<>();
		for (Experiencia jogo : Experiencia.values()) {
			List<Integer> best = jdbc.query(
				"select best_score from experiencia_scores where user_id = ? and game = ?",
				(rs, rowNum) -> rs.getInt(1), userId, jogo.id());
			int bestScore = best.isEmpty() ? 0 : best.get(0);
			games.add(new PerfilJogoView(jogo.id(), bestScore, bestScore > 0 ? rankOf(jogo.id(), userId) : 0));
		}
		return new PerfilView(streak, longest, playedToday, games);
	}

	@GetMapping("/conquistas")
	ExperienciasAchievementsService.ConquistasView conquistas(
			@RequestHeader(value = "X-Session-Token", required = false) String token) {
		return achievements.view(currentUserResolver.resolve(token).id().value());
	}

	@GetMapping("/ranking")
	RankingView ranking(@RequestParam(name = "game", required = false) String game) {
		Experiencia jogo = Experiencia.from(game)
			.orElseThrow(() -> new ApiException(400, "EXPERIENCIA_DESCONHECIDA",
				"Brincadeira desconhecida."));
		List<RankingEntryView> entries = jdbc.query("""
			select u.username, u.name, s.best_score
			from experiencia_scores s join users u on u.id = s.user_id
			where s.game = ? and s.best_score > 0
			order by s.best_score desc, s.achieved_at asc, s.user_id asc
			limit ?
			""", (rs, rowNum) -> new RankingEntryView(rowNum + 1, rs.getString("username"), rs.getString("name"),
				rs.getInt("best_score")), jogo.id(), RANKING_LIMIT);
		return new RankingView(jogo.id(), entries);
	}

	private int updateScore(String userId, String game, int score, Instant now) {
		List<Integer> existing = jdbc.query(
			"select best_score from experiencia_scores where user_id = ? and game = ?",
			(rs, rowNum) -> rs.getInt(1), userId, game);
		if (existing.isEmpty()) {
			if (score <= 0) {
				return 0;
			}
			try {
				jdbc.update("""
					insert into experiencia_scores (user_id, game, best_score, achieved_at, updated_at)
					values (?, ?, ?, ?, ?)
					""", userId, game, score, Timestamp.from(now), Timestamp.from(now));
				return score;
			}
			catch (DataIntegrityViolationException raced) {
				existing = jdbc.query("select best_score from experiencia_scores where user_id = ? and game = ?",
					(rs, rowNum) -> rs.getInt(1), userId, game);
			}
		}
		int current = existing.isEmpty() ? 0 : existing.get(0);
		if (score > current) {
			jdbc.update("""
				update experiencia_scores set best_score = ?, achieved_at = ?, updated_at = ?
				where user_id = ? and game = ? and best_score < ?
				""", score, Timestamp.from(now), Timestamp.from(now), userId, game, score);
			return score;
		}
		return current;
	}

	private int rankOf(String game, String userId) {
		List<String> ordered = jdbc.queryForList("""
			select user_id from experiencia_scores
			where game = ? and best_score > 0
			order by best_score desc, achieved_at asc, user_id asc
			""", String.class, game);
		int index = ordered.indexOf(userId);
		return index < 0 ? 0 : index + 1;
	}

	private int personalBest(String userId, String game) {
		List<Integer> rows = jdbc.query(
			"select best_score from experiencia_scores where user_id = ? and game = ?",
			(rs, rowNum) -> rs.getInt(1), userId, game);
		return rows.isEmpty() ? 0 : rows.get(0);
	}

	private RecordRow topRecord(String game) {
		List<RecordRow> rows = jdbc.query("""
			select user_id, best_score from experiencia_scores
			where game = ? and best_score > 0
			order by best_score desc, achieved_at asc, user_id asc
			limit 1
			""", (rs, rowNum) -> new RecordRow(rs.getString(1), rs.getInt(2)), game);
		return rows.isEmpty() ? null : rows.get(0);
	}

	/**
	 * Bônus de recorde: quando a rodada supera o recorde global que estava com outra conta, paga
	 * 10 faíscas uma vez por rodada (ref com runId) para conta verificada e estabelecida. Bater o
	 * próprio recorde não paga bônus; só a perda é perdoada.
	 */
	private long grantRecordBonus(String userId, Experiencia jogo, boolean beatsOtherRecord, LocalDate day,
			String runId) {
		if (!beatsOtherRecord) {
			return 0L;
		}
		Optional<UserProfile> profile = profiles.findById(userId);
		Instant dayStart = day.atStartOfDay(ZONE).toInstant();
		if (profile.isEmpty() || !profile.get().identityVerified()
				|| !RewardEligibility.isEstablished(profile.get().createdAt(), dayStart)) {
			return 0L;
		}
		long bonus = CoinService.FAIS(RECORD_BONUS_FAIS);
		String ref = "experiencias:" + jogo.id() + ":recorde:" + userId + ":" + runId;
		if (coins.hasReward(ref)) {
			return bonus;
		}
		try {
			coins.reward(userId, bonus, ref,
				"Recorde de " + jogo.id() + " em " + day + " (superou recorde de outro jogador)");
			return bonus;
		}
		catch (DataIntegrityViolationException raced) {
			return bonus;
		}
	}

	/** Devolve ao cofre as faíscas dos erros; o retry da mesma rodada devolve o valor já debitado. */
	private long applyLoss(String userId, Experiencia jogo, int mistakes, LocalDate day, String runId) {
		if (jogo.lossPerMistakeFais() <= 0 || mistakes <= 0) {
			return 0L;
		}
		String ref = "experiencias:" + jogo.id() + ":perda:" + userId + ":" + runId;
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

	/**
	 * Prêmio POR PARTIDA: cada rodada validada que bate a meta paga uma vez (ref com o runId), e
	 * erros da mesma rodada continuam custando faíscas devolvidas ao cofre. O limite de 80 rodadas
	 * em 24 h por pessoa/jogo é o teto antiabuso dessa torneira.
	 */
	private String grantMatchReward(String userId, Experiencia jogo, int score, long rewardMf, LocalDate day,
			String runId) {
		if (score < jogo.goal()) {
			return "BELOW_GOAL";
		}
		Optional<UserProfile> profile = profiles.findById(userId);
		Instant dayStart = day.atStartOfDay(ZONE).toInstant();
		if (profile.isEmpty() || !profile.get().identityVerified()
				|| !RewardEligibility.isEstablished(profile.get().createdAt(), dayStart)) {
			return "INELIGIBLE";
		}
		String ref = "experiencias:" + jogo.id() + ":partida:" + userId + ":" + runId;
		if (coins.hasReward(ref)) {
			return "GRANTED";
		}
		try {
			coins.reward(userId, rewardMf, ref, "Partida de " + jogo.id() + " em " + day + " (meta atingida)");
			return "GRANTED";
		}
		catch (DataIntegrityViolationException raced) {
			return "GRANTED";
		}
	}

	/** Prêmio diário fixo por jogo, em faíscas inteiras (5 faíscas = R$ 0,05 na cotação inicial). */
	private long rewardPerDay(Experiencia jogo) {
		return CoinService.FAIS(jogo.rewardFais());
	}
}
