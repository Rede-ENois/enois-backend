package com.socialcoisa.rede.dailygames;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.dailygames.domain.PlayPlausibility;
import com.socialcoisa.rede.shared.web.ApiException;

@Service
public class DailyWordService {

	private static final Logger LOG = LoggerFactory.getLogger(DailyWordService.class);

	private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
	public static final int DOUBLE_ATTEMPTS = 6;
	public static final int ACHE_FACIL_WORDS = 4;
	public static final int ACHE_FACIL_ATTEMPTS = 10;
	public static final int ACHE_FACIL_WORD_LENGTH = 7;

	/** Banco de respostas (1.000 palavras, categorias e dificuldade) em pt-BR. */
	public static final List<Answer> ANSWERS = loadAnswers();

	/** Banco próprio do Ache Fácil: 1.200 palavras de 7 letras, sem repetição recente. */
	public static final List<String> ACHE_FACIL_ANSWERS = loadWordList(
		"dailygames/ache-facil-respostas-pt-br.txt", ACHE_FACIL_WORD_LENGTH);

	public record Answer(String word, String category, String difficulty) {}

	private static final Set<String> ALLOWED = loadAllowed();

	private static List<Answer> loadAnswers() {
		List<Answer> answers = new ArrayList<>();
		try (var reader = new BufferedReader(new InputStreamReader(
				new ClassPathResource("dailygames/respostas-pt-br.tsv").getInputStream(), StandardCharsets.UTF_8))) {
			reader.lines().map(String::trim).filter(line -> !line.isEmpty() && !line.startsWith("#"))
				.forEach(line -> {
					String[] parts = line.split("\t");
					String word = parts.length > 0 ? WordRules.normalize(parts[0]) : "";
					if (!word.matches("[A-Z]{5}")) {
						return;
					}
					String category = parts.length > 1 && !parts[1].isBlank() ? parts[1].trim() : "Cotidiano";
					String difficulty = parts.length > 2 && !parts[2].isBlank() ? parts[2].trim() : "MEDIO";
					answers.add(new Answer(word, category, difficulty));
				});
		}
		catch (Exception e) {
			throw new IllegalStateException("Banco de respostas do Palavra indisponivel", e);
		}
		if (answers.isEmpty()) {
			throw new IllegalStateException("Banco de respostas do Palavra vazio");
		}
		return List.copyOf(answers);
	}

	private static final String RANKED_WINS = "from daily_word_sessions s join users u on u.id=s.user_id "
		+ "join daily_word_guesses g on g.challenge_date=s.challenge_date and g.user_id=s.user_id "
		+ "where s.challenge_date=? and s.status='WON' and s.integrity_flag is null ";

	private static List<String> loadWordList(String resource, int length) {
		List<String> words = new ArrayList<>();
		try (var reader = new BufferedReader(new InputStreamReader(
				new ClassPathResource(resource).getInputStream(), StandardCharsets.UTF_8))) {
			reader.lines().map(String::trim).filter(line -> !line.isEmpty() && !line.startsWith("#"))
				.map(WordRules::normalize).filter(word -> word.matches("[A-Z]{" + length + "}"))
				.distinct().forEach(words::add);
		}
		catch (Exception e) {
			throw new IllegalStateException("Vocabulario do Ache Facil indisponivel", e);
		}
		if (words.isEmpty()) {
			throw new IllegalStateException("Vocabulario do Ache Facil vazio");
		}
		return List.copyOf(words);
	}

	private static Set<String> loadAcheFacilAllowed() {
		Set<String> words = new java.util.HashSet<>(ACHE_FACIL_ANSWERS);
		try (var reader = new BufferedReader(new InputStreamReader(
				new ClassPathResource("dailygames/ache-facil-palpites-pt-br.txt").getInputStream(),
				StandardCharsets.UTF_8))) {
			reader.lines().map(String::trim).filter(line -> !line.isEmpty() && !line.startsWith("#"))
				.map(WordRules::normalize).filter(word -> word.matches("[A-Z]{7}")).forEach(words::add);
		}
		catch (Exception e) {
			throw new IllegalStateException("Palpites do Ache Facil indisponiveis", e);
		}
		return Set.copyOf(words);
	}

	private static final Set<String> ACHE_FACIL_ALLOWED = loadAcheFacilAllowed();

	private static Set<String> loadAllowed() {
		try (var reader = new BufferedReader(new InputStreamReader(
				new ClassPathResource("dailygames/palpites-pt-br.txt").getInputStream(), StandardCharsets.UTF_8))) {
			var words = reader.lines().map(String::trim).filter(line -> !line.isEmpty())
				.collect(Collectors.toSet());
			ANSWERS.forEach(answer -> words.add(answer.word()));
			return Set.copyOf(words);
		}
		catch (Exception e) {
			throw new IllegalStateException("Vocabulario de palpites indisponivel", e);
		}
	}

	private final JdbcTemplate jdbc;
	private final Clock clock;
	private final CoinService coins;

	public DailyWordService(JdbcTemplate jdbc, Clock clock, CoinService coins) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.coins = coins;
	}

	public record Guess(String word, List<String> marks) {
	}

	/**
	 * {@code answer} só viaja quando o desafio terminou: quem perdeu vê a palavra certa no lugar do
	 * último palpite, e quem ainda joga não consegue ler a resposta no próprio estado.
	 */
	public record State(LocalDate date, String status, List<Guess> guesses, int streak, String answer) {
	}

	public record DoubleGuess(String word, List<String> marksA, List<String> marksB) {
	}

	/** Estado do duetto; as duas respostas só aparecem depois de a aposta terminar. */
	public record DoubleState(LocalDate date, String status, List<DoubleGuess> guesses, int attempts,
			boolean canStart, String answerA, String answerB) {
	}

	public record AcheFacilGuess(String word, List<String> marksA, List<String> marksB, List<String> marksC,
			List<String> marksD) {
	}

	/** Estado do Ache Fácil; as quatro respostas só aparecem depois de a sessão terminar. */
	public record AcheFacilState(LocalDate date, String status, List<AcheFacilGuess> guesses, int attempts,
			int maxAttempts, boolean canStart, String answerA, String answerB, String answerC, String answerD) {
	}

	public record Entry(String username, String name, int attempts, String completedAt, boolean doubled,
			Integer doubleAttemptsA, Integer doubleAttemptsB) {
	}

	public record Ranking(List<Entry> items) {
	}

	private record Session(String status, Timestamp started) {
	}

	LocalDate today() {
		return LocalDate.now(clock.withZone(ZONE));
	}

	private LocalDate requestedDay(LocalDate requested) {
		LocalDate day = requested == null ? today() : requested;
		if (day.isAfter(today()) || day.isBefore(today().minusDays(1))) {
			throw new ApiException(400, "INVALID_CHALLENGE_DATE", "Desafio fora do prazo de retomada.");
		}
		return day;
	}

	@Transactional(readOnly = true)
	public State state(String user, LocalDate date) {
		return stateFor(requestedDay(date), user);
	}

	private State stateFor(LocalDate day, String user) {
		List<String> statuses = jdbc.query("select status from daily_word_sessions where challenge_date=? and user_id=?",
			(r, n) -> r.getString(1), Date.valueOf(day), user);
		List<Guess> guesses = jdbc.query("select guess, marks from daily_word_guesses where challenge_date=? "
			+ "and user_id=? order by attempt_no",
			(r, n) -> new Guess(r.getString(1), Arrays.asList(r.getString(2).split(","))), Date.valueOf(day), user);
		List<LocalDate> dates = jdbc.query("select challenge_date from daily_word_sessions where user_id=? "
			+ "and status in ('WON','LOST') and challenge_date<=? order by challenge_date desc",
			(r, n) -> r.getDate(1).toLocalDate(), user, Date.valueOf(day));
		int streak = 0;
		LocalDate expected = dates.isEmpty() || dates.get(0).equals(day) ? day : day.minusDays(1);
		for (LocalDate d : dates) {
			if (!d.equals(expected)) {
				break;
			}
			streak++;
			expected = expected.minusDays(1);
		}
		String status = statuses.isEmpty() ? "NOT_STARTED" : statuses.get(0);
		String answer = "WON".equals(status) || "LOST".equals(status)
			? jdbc.queryForObject("select answer from daily_word_challenges where challenge_date=?", String.class,
				Date.valueOf(day))
			: null;
		return new State(day, status, guesses, streak, answer);
	}

	@Transactional
	public State start(String user) {
		LocalDate day = today();
		Date date = Date.valueOf(day);
		Integer exists = jdbc.queryForObject("select count(*) from daily_word_challenges where challenge_date=?",
			Integer.class, date);
		if (exists == null || exists == 0) {
			String answer = pickAnswer(day);
			jdbc.update("insert into daily_word_challenges (challenge_date,answer) values (?,?) "
				+ "on duplicate key update challenge_date=challenge_date", date, answer);
		}
		jdbc.update("insert into daily_word_sessions (challenge_date,user_id,status,started_at) "
			+ "values (?,?,'IN_PROGRESS',?) on duplicate key update user_id=user_id", date, user,
			Timestamp.from(clock.instant()));
		return stateFor(day, user);
	}

	private static final String[] DIFFICULTY_ROTATION = { "FACIL", "MEDIO", "DIFICIL", "MEDIO" };
	private static final int RECENT_ANSWER_LIMIT = 180;

	/**
	 * Escolha diária determinística: alterna a dificuldade do dia (FACIL, MEDIO, DIFICIL, MEDIO),
	 * percorre um ciclo embaralhado próprio de cada dificuldade e evita repetir qualquer resposta
	 * usada nos últimos 180 dias.
	 */
	private String pickAnswer(LocalDate day) {
		List<String> recent = jdbc.query("select answer from daily_word_challenges "
			+ "where challenge_date<? order by challenge_date desc limit " + RECENT_ANSWER_LIMIT,
			(r, n) -> r.getString(1), Date.valueOf(day));
		Set<String> blocked = Set.copyOf(recent);
		long epoch = day.toEpochDay();
		int slot = (int) Math.floorMod(epoch, DIFFICULTY_ROTATION.length);
		String difficulty = DIFFICULTY_ROTATION[slot];
		List<String> pool = ANSWERS.stream().filter(answer -> answer.difficulty().equals(difficulty))
			.map(Answer::word).collect(Collectors.toCollection(ArrayList::new));
		if (pool.isEmpty()) {
			throw new IllegalStateException("Banco de respostas sem dificuldade " + difficulty);
		}
		Collections.shuffle(pool, new Random(0x9E3779B97F4A7C15L + difficulty.hashCode()));
		int size = pool.size();
		long occurrence = switch (slot) {
			case 0 -> Math.floorDiv(epoch, DIFFICULTY_ROTATION.length);
			case 2 -> Math.floorDiv(epoch - 2, DIFFICULTY_ROTATION.length);
			default -> Math.floorDiv(epoch - 1, DIFFICULTY_ROTATION.length) * 2 + (slot == 3 ? 1 : 0);
		};
		int start = (int) Math.floorMod(occurrence, size);
		for (int i = 0; i < size; i++) {
			String candidate = pool.get((start + i) % size);
			if (!blocked.contains(candidate)) {
				return candidate;
			}
		}
		return pool.get(start);
	}

	public record CatalogEntry(String label, int count) {}
	public record WordCatalog(int total, List<CatalogEntry> categories, List<CatalogEntry> difficulties) {}

	/** Catálogo estatístico para a tela, sem expor as respostas do banco. */
	public WordCatalog catalog() {
		Map<String, Integer> categories = new LinkedHashMap<>();
		Map<String, Integer> difficulties = new LinkedHashMap<>();
		for (Answer answer : ANSWERS) {
			categories.merge(answer.category(), 1, Integer::sum);
			difficulties.merge(answer.difficulty(), 1, Integer::sum);
		}
		return new WordCatalog(ANSWERS.size(),
			categories.entrySet().stream().map(e -> new CatalogEntry(e.getKey(), e.getValue())).toList(),
			difficulties.entrySet().stream().map(e -> new CatalogEntry(e.getKey(), e.getValue())).toList());
	}

	@Transactional(readOnly = true)
	public DoubleState doubleState(String user, LocalDate requestedDate) {
		return doubleStateFor(requestedDay(requestedDate), user);
	}

	private DoubleState doubleStateFor(LocalDate day, String user) {
		Date date = Date.valueOf(day);
		List<String> mainStatuses = jdbc.query("select status from daily_word_sessions "
			+ "where challenge_date=? and user_id=?", (r, n) -> r.getString(1), date, user);
		String mainStatus = mainStatuses.isEmpty() ? "NOT_STARTED" : mainStatuses.get(0);
		List<String> statuses = jdbc.query("select status from daily_word_double_sessions "
			+ "where challenge_date=? and user_id=?", (r, n) -> r.getString(1), date, user);
		if (statuses.isEmpty()) {
			return new DoubleState(day, "NOT_STARTED", List.of(), 0, "WON".equals(mainStatus), null, null);
		}
		String status = statuses.get(0);
		List<DoubleGuess> guesses = jdbc.query("select guess,marks_a,marks_b from daily_word_double_guesses "
			+ "where challenge_date=? and user_id=? order by attempt_no",
			(r, n) -> new DoubleGuess(r.getString(1), Arrays.asList(r.getString(2).split(",")),
				Arrays.asList(r.getString(3).split(","))), date, user);
		String answerA = null;
		String answerB = null;
		if ("WON".equals(status) || "LOST".equals(status)) {
			var challenge = jdbc.queryForMap("select answer_a,answer_b from daily_word_double_challenges "
				+ "where challenge_date=?", date);
			answerA = String.valueOf(challenge.get("answer_a"));
			answerB = String.valueOf(challenge.get("answer_b"));
		}
		return new DoubleState(day, status, guesses, guesses.size(), false, answerA, answerB);
	}

	@Transactional
	public DoubleState startDouble(String user, LocalDate requestedDate) {
		LocalDate day = requestedDay(requestedDate);
		Date date = Date.valueOf(day);
		List<String> mainStatuses = jdbc.query("select status from daily_word_sessions "
			+ "where challenge_date=? and user_id=? for update", (r, n) -> r.getString(1), date, user);
		if (mainStatuses.isEmpty() || !"WON".equals(mainStatuses.get(0))) {
			throw new ApiException(409, "DOUBLE_BET_REQUIRES_WIN",
				"Venca o desafio do dia antes de dobrar a aposta.");
		}
		ensureDoubleChallenge(day);
		Timestamp now = Timestamp.from(clock.instant());
		jdbc.update("insert into daily_word_double_sessions "
			+ "(challenge_date,user_id,status,attempts,started_at) values (?,?,'IN_PROGRESS',0,?) "
			+ "on duplicate key update user_id=user_id", date, user, now);
		return doubleStateFor(day, user);
	}

	private void ensureDoubleChallenge(LocalDate day) {
		Date date = Date.valueOf(day);
		Integer exists = jdbc.queryForObject("select count(*) from daily_word_double_challenges where challenge_date=?",
			Integer.class, date);
		if (exists != null && exists > 0) {
			return;
		}
		String primary = jdbc.queryForObject("select answer from daily_word_challenges where challenge_date=?",
			String.class, date);
		List<Answer> order = new ArrayList<>(ANSWERS);
		Collections.shuffle(order, new Random(day.toEpochDay() * 0x9E3779B97F4A7C15L + 0xD1B54A32D192ED03L));
		List<String> chosen = new ArrayList<>();
		for (Answer candidate : order) {
			if (candidate.word().equals(primary) || chosen.contains(candidate.word())) {
				continue;
			}
			chosen.add(candidate.word());
			if (chosen.size() == 2) {
				break;
			}
		}
		jdbc.update("insert into daily_word_double_challenges (challenge_date,answer_a,answer_b) values (?,?,?) "
			+ "on duplicate key update challenge_date=challenge_date", date, chosen.get(0), chosen.get(1));
	}

	@Transactional
	public DoubleState guessDouble(String user, String rawGuess, String requestId, LocalDate requestedDate) {
		String guess = WordRules.normalize(rawGuess);
		if (!ALLOWED.contains(guess)) {
			throw new ApiException(400, "INVALID_GUESS", "Palavra fora do vocabulario disponivel.");
		}
		if (requestId == null || !requestId.matches("[A-Za-z0-9_-]{8,80}")) {
			throw new ApiException(400, "INVALID_REQUEST_ID", "Identificador de tentativa invalido.");
		}
		LocalDate day = requestedDay(requestedDate);
		Date date = Date.valueOf(day);
		List<Map<String, Object>> sessions = jdbc.queryForList("select status,started_at from daily_word_double_sessions "
			+ "where challenge_date=? and user_id=? for update", date, user);
		if (sessions.isEmpty()) {
			throw new ApiException(409, "GAME_NOT_STARTED", "Inicie o Dobrar aposta primeiro.");
		}
		String status = String.valueOf(sessions.get(0).get("status"));
		Timestamp started = (Timestamp) sessions.get(0).get("started_at");
		List<String> previous = jdbc.query("select guess from daily_word_double_guesses where challenge_date=? "
			+ "and user_id=? and request_id=?", (r, n) -> r.getString(1), date, user, requestId);
		if (!previous.isEmpty()) {
			if (!previous.get(0).equals(guess)) {
				throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "Identificador ja usado com outro palpite.");
			}
			return doubleStateFor(day, user);
		}
		if (!"IN_PROGRESS".equals(status)) {
			throw new ApiException(409, "GAME_FINISHED", "A aposta dupla do dia ja foi encerrada.");
		}
		List<String> already = jdbc.query("select guess from daily_word_double_guesses where challenge_date=? "
			+ "and user_id=? and guess=?", (r, n) -> r.getString(1), date, user, guess);
		if (!already.isEmpty()) {
			throw new ApiException(409, "GUESS_ALREADY_USED",
				"Voce ja usou essa palavra no Dobrar aposta; ela nao consome nova tentativa.");
		}
		var challenge = jdbc.queryForMap("select answer_a,answer_b from daily_word_double_challenges "
			+ "where challenge_date=?", date);
		String answerA = String.valueOf(challenge.get("answer_a"));
		String answerB = String.valueOf(challenge.get("answer_b"));
		Integer count = jdbc.queryForObject("select count(*) from daily_word_double_guesses where challenge_date=? "
			+ "and user_id=?", Integer.class, date, user);
		int attempt = (count == null ? 0 : count) + 1;
		String marksA = String.join(",", WordRules.evaluate(answerA, guess));
		String marksB = String.join(",", WordRules.evaluate(answerB, guess));
		jdbc.update("insert into daily_word_double_guesses "
			+ "(challenge_date,user_id,attempt_no,request_id,guess,marks_a,marks_b) values (?,?,?,?,?,?,?)",
			date, user, attempt, requestId, guess, marksA, marksB);
		boolean solvedA = countDoubleGuess(date, user, answerA) > 0;
		boolean solvedB = countDoubleGuess(date, user, answerB) > 0;
		boolean won = solvedA && solvedB;
		boolean finished = won || attempt >= DOUBLE_ATTEMPTS;
		jdbc.update("update daily_word_double_sessions set attempts=? where challenge_date=? and user_id=?",
			attempt, date, user);
		if (finished) {
			Timestamp now = Timestamp.from(clock.instant());
			String flag = null;
			long elapsed = Math.max(0, Duration.between(started.toInstant(), now.toInstant()).toMillis());
			if (won && PlayPlausibility.wordTooFast(elapsed, attempt)) {
				flag = PlayPlausibility.TOO_FAST;
				LOG.info("daily_game_run_flagged game=words_double day={} reason={}", day, flag);
			}
			jdbc.update("update daily_word_double_sessions set status=?,completed_at=?,integrity_flag=? "
				+ "where challenge_date=? and user_id=?", won ? "WON" : "LOST", now, flag, date, user);
			if (won) {
				jdbc.update("update daily_word_sessions set double_status='WON',double_bonus=?,"
					+ "integrity_flag=coalesce(integrity_flag,?) where challenge_date=? and user_id=?",
					flag == null, flag, date, user);
			}
			else {
				jdbc.update("update daily_word_sessions set status='LOST',double_status='LOST',double_bonus=false "
					+ "where challenge_date=? and user_id=?", date, user);
			}
		}
		return doubleStateFor(day, user);
	}

	private int countDoubleGuess(Date date, String user, String answer) {
		Integer count = jdbc.queryForObject("select count(*) from daily_word_double_guesses where challenge_date=? "
			+ "and user_id=? and guess=?", Integer.class, date, user, answer);
		return count == null ? 0 : count;
	}

	@Transactional(readOnly = true)
	public AcheFacilState acheFacilState(String user, LocalDate requestedDate) {
		return acheFacilStateFor(requestedDay(requestedDate), user);
	}

	private AcheFacilState acheFacilStateFor(LocalDate day, String user) {
		Date date = Date.valueOf(day);
		List<String> mainStatuses = jdbc.query("select status from daily_word_sessions "
			+ "where challenge_date=? and user_id=?", (r, n) -> r.getString(1), date, user);
		String mainStatus = mainStatuses.isEmpty() ? "NOT_STARTED" : mainStatuses.get(0);
		List<String> statuses = jdbc.query("select status from daily_word_ache_facil_sessions "
			+ "where challenge_date=? and user_id=?", (r, n) -> r.getString(1), date, user);
		if (statuses.isEmpty()) {
			return new AcheFacilState(day, "NOT_STARTED", List.of(), 0, ACHE_FACIL_ATTEMPTS,
				"WON".equals(mainStatus), null, null, null, null);
		}
		String status = statuses.get(0);
		List<AcheFacilGuess> guesses = jdbc.query("select guess,marks_a,marks_b,marks_c,marks_d "
			+ "from daily_word_ache_facil_guesses where challenge_date=? and user_id=? order by attempt_no",
			(r, n) -> new AcheFacilGuess(r.getString(1), Arrays.asList(r.getString(2).split(",")),
				Arrays.asList(r.getString(3).split(",")), Arrays.asList(r.getString(4).split(",")),
				Arrays.asList(r.getString(5).split(","))), date, user);
		String answerA = null;
		String answerB = null;
		String answerC = null;
		String answerD = null;
		if ("WON".equals(status) || "LOST".equals(status)) {
			var challenge = jdbc.queryForMap("select answer_a,answer_b,answer_c,answer_d "
				+ "from daily_word_ache_facil_challenges where challenge_date=?", date);
			answerA = String.valueOf(challenge.get("answer_a"));
			answerB = String.valueOf(challenge.get("answer_b"));
			answerC = String.valueOf(challenge.get("answer_c"));
			answerD = String.valueOf(challenge.get("answer_d"));
		}
		return new AcheFacilState(day, status, guesses, guesses.size(), ACHE_FACIL_ATTEMPTS, false,
			answerA, answerB, answerC, answerD);
	}

	@Transactional
	public AcheFacilState startAcheFacil(String user, LocalDate requestedDate) {
		LocalDate day = requestedDay(requestedDate);
		Date date = Date.valueOf(day);
		List<String> mainStatuses = jdbc.query("select status from daily_word_sessions "
			+ "where challenge_date=? and user_id=? for update", (r, n) -> r.getString(1), date, user);
		if (mainStatuses.isEmpty() || !"WON".equals(mainStatuses.get(0))) {
			throw new ApiException(409, "ACHE_FACIL_REQUIRES_WIN",
				"Venca o desafio do dia antes de tentar o Ache Facil.");
		}
		ensureAcheFacilChallenge(day);
		Timestamp now = Timestamp.from(clock.instant());
		jdbc.update("insert into daily_word_ache_facil_sessions "
			+ "(challenge_date,user_id,status,attempts,started_at) values (?,?,'IN_PROGRESS',0,?) "
			+ "on duplicate key update user_id=user_id", date, user, now);
		return acheFacilStateFor(day, user);
	}

	/**
	 * Escolha diária determinística do Ache Fácil: quatro palavras de 7 letras do banco próprio,
	 * embaralhadas pela data, sem repetir nenhuma palavra usada nos últimos 120 desafios.
	 */
	private void ensureAcheFacilChallenge(LocalDate day) {
		Date date = Date.valueOf(day);
		Integer exists = jdbc.queryForObject("select count(*) from daily_word_ache_facil_challenges "
			+ "where challenge_date=?", Integer.class, date);
		if (exists != null && exists > 0) {
			return;
		}
		Set<String> blocked = new java.util.HashSet<>();
		jdbc.query("select answer_a,answer_b,answer_c,answer_d from daily_word_ache_facil_challenges "
			+ "where challenge_date<? order by challenge_date desc limit 120", rs -> {
				blocked.add(rs.getString(1));
				blocked.add(rs.getString(2));
				blocked.add(rs.getString(3));
				blocked.add(rs.getString(4));
			}, date);
		List<String> order = new ArrayList<>(ACHE_FACIL_ANSWERS);
		Collections.shuffle(order, new Random(day.toEpochDay() * 0x9E3779B97F4A7C15L + 0xA24BAED4963EE407L));
		int size = order.size();
		int start = (int) Math.floorMod(day.toEpochDay() * (long) ACHE_FACIL_WORDS, size);
		List<String> chosen = new ArrayList<>();
		for (int i = 0; i < size && chosen.size() < ACHE_FACIL_WORDS; i++) {
			String candidate = order.get((start + i) % size);
			if (!blocked.contains(candidate) && !chosen.contains(candidate)) {
				chosen.add(candidate);
			}
		}
		for (int i = 0; chosen.size() < ACHE_FACIL_WORDS && i < size; i++) {
			String candidate = order.get((start + i) % size);
			if (!chosen.contains(candidate)) {
				chosen.add(candidate);
			}
		}
		jdbc.update("insert into daily_word_ache_facil_challenges "
			+ "(challenge_date,answer_a,answer_b,answer_c,answer_d) values (?,?,?,?,?) "
			+ "on duplicate key update challenge_date=challenge_date", date, chosen.get(0), chosen.get(1),
			chosen.get(2), chosen.get(3));
	}

	@Transactional
	public AcheFacilState guessAcheFacil(String user, String rawGuess, String requestId, LocalDate requestedDate) {
		String guess = WordRules.normalize(rawGuess);
		if (!guess.matches("[A-Z]{" + ACHE_FACIL_WORD_LENGTH + "}") || !ACHE_FACIL_ALLOWED.contains(guess)) {
			throw new ApiException(400, "INVALID_GUESS", "Palavra fora do vocabulario do Ache Facil.");
		}
		if (requestId == null || !requestId.matches("[A-Za-z0-9_-]{8,80}")) {
			throw new ApiException(400, "INVALID_REQUEST_ID", "Identificador de tentativa invalido.");
		}
		LocalDate day = requestedDay(requestedDate);
		Date date = Date.valueOf(day);
		List<Map<String, Object>> sessions = jdbc.queryForList("select status,started_at "
			+ "from daily_word_ache_facil_sessions where challenge_date=? and user_id=? for update", date, user);
		if (sessions.isEmpty()) {
			throw new ApiException(409, "GAME_NOT_STARTED", "Inicie o Ache Facil primeiro.");
		}
		String status = String.valueOf(sessions.get(0).get("status"));
		Timestamp started = (Timestamp) sessions.get(0).get("started_at");
		List<String> previous = jdbc.query("select guess from daily_word_ache_facil_guesses "
			+ "where challenge_date=? and user_id=? and request_id=?", (r, n) -> r.getString(1), date, user,
			requestId);
		if (!previous.isEmpty()) {
			if (!previous.get(0).equals(guess)) {
				throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "Identificador ja usado com outro palpite.");
			}
			return acheFacilStateFor(day, user);
		}
		if (!"IN_PROGRESS".equals(status)) {
			throw new ApiException(409, "GAME_FINISHED", "O Ache Facil do dia ja foi encerrado.");
		}
		List<String> already = jdbc.query("select guess from daily_word_ache_facil_guesses "
			+ "where challenge_date=? and user_id=? and guess=?", (r, n) -> r.getString(1), date, user, guess);
		if (!already.isEmpty()) {
			throw new ApiException(409, "GUESS_ALREADY_USED",
				"Voce ja usou essa palavra no Ache Facil; ela nao consome nova tentativa.");
		}
		var challenge = jdbc.queryForMap("select answer_a,answer_b,answer_c,answer_d "
			+ "from daily_word_ache_facil_challenges where challenge_date=?", date);
		List<String> answers = List.of(String.valueOf(challenge.get("answer_a")),
			String.valueOf(challenge.get("answer_b")), String.valueOf(challenge.get("answer_c")),
			String.valueOf(challenge.get("answer_d")));
		Integer count = jdbc.queryForObject("select count(*) from daily_word_ache_facil_guesses "
			+ "where challenge_date=? and user_id=?", Integer.class, date, user);
		int attempt = (count == null ? 0 : count) + 1;
		String[] marks = new String[ACHE_FACIL_WORDS];
		for (int i = 0; i < ACHE_FACIL_WORDS; i++) {
			marks[i] = String.join(",", WordRules.evaluate(answers.get(i), guess));
		}
		jdbc.update("insert into daily_word_ache_facil_guesses (challenge_date,user_id,attempt_no,request_id,"
			+ "guess,marks_a,marks_b,marks_c,marks_d) values (?,?,?,?,?,?,?,?,?)", date, user, attempt,
			requestId, guess, marks[0], marks[1], marks[2], marks[3]);
		boolean won = true;
		for (String answer : answers) {
			if (countAcheFacilGuess(date, user, answer) == 0) {
				won = false;
				break;
			}
		}
		boolean finished = won || attempt >= ACHE_FACIL_ATTEMPTS;
		jdbc.update("update daily_word_ache_facil_sessions set attempts=? where challenge_date=? and user_id=?",
			attempt, date, user);
		if (finished) {
			Timestamp now = Timestamp.from(clock.instant());
			String flag = null;
			long elapsed = Math.max(0, Duration.between(started.toInstant(), now.toInstant()).toMillis());
			if (won && PlayPlausibility.wordTooFast(elapsed, attempt)) {
				flag = PlayPlausibility.TOO_FAST;
				LOG.info("daily_game_run_flagged game=words_ache_facil day={} reason={}", day, flag);
			}
			jdbc.update("update daily_word_ache_facil_sessions set status=?,completed_at=?,integrity_flag=? "
				+ "where challenge_date=? and user_id=?", won ? "WON" : "LOST", now, flag, date, user);
			if (won) {
				jdbc.update("update daily_word_sessions set ache_facil_status='WON',ache_facil_bonus=?,"
					+ "integrity_flag=coalesce(integrity_flag,?) where challenge_date=? and user_id=?",
					flag == null, flag, date, user);
			}
			else {
				jdbc.update("update daily_word_sessions set status='LOST',double_bonus=false,"
					+ "ache_facil_status='LOST',ache_facil_bonus=false where challenge_date=? and user_id=?",
					date, user);
			}
		}
		return acheFacilStateFor(day, user);
	}

	private int countAcheFacilGuess(Date date, String user, String answer) {
		Integer count = jdbc.queryForObject("select count(*) from daily_word_ache_facil_guesses "
			+ "where challenge_date=? and user_id=? and guess=?", Integer.class, date, user, answer);
		return count == null ? 0 : count;
	}

	public boolean acheFacilBonus(LocalDate day, String user) {
		List<Boolean> values = jdbc.query("select ache_facil_bonus from daily_word_sessions "
			+ "where challenge_date=? and user_id=?", (r, n) -> r.getBoolean(1), Date.valueOf(day), user);
		return !values.isEmpty() && Boolean.TRUE.equals(values.get(0));
	}

	public boolean doubleBonus(LocalDate day, String user) {
		List<Boolean> values = jdbc.query("select double_bonus from daily_word_sessions "
			+ "where challenge_date=? and user_id=?", (r, n) -> r.getBoolean(1), Date.valueOf(day), user);
		return !values.isEmpty() && Boolean.TRUE.equals(values.get(0));
	}

	@Transactional
	public State guess(String user, String rawGuess, String requestId, LocalDate requestedDate) {
		String guess = WordRules.normalize(rawGuess);
		if (!ALLOWED.contains(guess)) {
			throw new ApiException(400, "INVALID_GUESS", "Palavra fora do vocabulario disponivel.");
		}
		if (requestId == null || !requestId.matches("[A-Za-z0-9_-]{8,80}")) {
			throw new ApiException(400, "INVALID_REQUEST_ID", "Identificador de tentativa invalido.");
		}
		LocalDate day = requestedDay(requestedDate);
		Date date = Date.valueOf(day);
		List<Session> sessions = jdbc.query("select status,started_at from daily_word_sessions "
			+ "where challenge_date=? and user_id=? for update",
			(r, n) -> new Session(r.getString(1), r.getTimestamp(2)), date, user);
		if (sessions.isEmpty()) {
			throw new ApiException(409, "GAME_NOT_STARTED", "Inicie o desafio primeiro.");
		}
		Session session = sessions.get(0);
		List<String> previous = jdbc.query("select guess from daily_word_guesses where challenge_date=? "
			+ "and user_id=? and request_id=?", (r, n) -> r.getString(1), date, user, requestId);
		if (!previous.isEmpty()) {
			if (!previous.get(0).equals(guess)) {
				throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "Identificador ja usado com outro palpite.");
			}
			return stateFor(day, user);
		}
		if (!"IN_PROGRESS".equals(session.status())) {
			throw new ApiException(409, "GAME_FINISHED", "Desafio do dia encerrado.");
		}
		List<String> already = jdbc.query("select guess from daily_word_guesses where challenge_date=? "
			+ "and user_id=? and guess=?", (r, n) -> r.getString(1), date, user, guess);
		if (!already.isEmpty()) {
			throw new ApiException(409, "GUESS_ALREADY_USED",
				"Voce ja usou essa palavra hoje; ela nao consome nova tentativa.");
		}
		String answer = jdbc.queryForObject("select answer from daily_word_challenges where challenge_date=?",
			String.class, date);
		Integer count = jdbc.queryForObject("select count(*) from daily_word_guesses where challenge_date=? "
			+ "and user_id=?", Integer.class, date, user);
		int attempt = count + 1;
		String marks = String.join(",", WordRules.evaluate(answer, guess));
		jdbc.update("insert into daily_word_guesses (challenge_date,user_id,attempt_no,request_id,guess,marks) "
			+ "values (?,?,?,?,?,?)", date, user, attempt, requestId, guess, marks);
		boolean won = guess.equals(answer);
		if (won || attempt == 6) {
			Timestamp now = Timestamp.from(clock.instant());
			String flag = null;
			long elapsed = Math.max(0, Duration.between(session.started().toInstant(), now.toInstant()).toMillis());
			if (won && PlayPlausibility.wordTooFast(elapsed, attempt)) {
				flag = PlayPlausibility.TOO_FAST;
				LOG.info("daily_game_run_flagged game=words day={} reason={}", day, flag);
			}
			jdbc.update("update daily_word_sessions set status=?, completed_at=?, integrity_flag=? "
				+ "where challenge_date=? and user_id=?", won ? "WON" : "LOST", now, flag, date, user);
			coins.recordPresence(user);
		}
		return stateFor(day, user);
	}

	/** Linha do ranking do dia antes de anexar os dados do Dobrar aposta. */
	private record Ranked(String userId, String username, String name, int attempts, String completedAt,
			boolean doubled) {
	}

	/**
	 * Fonte unica do ranking do Palavras para um dia: vitorias validas (sem flag de integridade),
	 * ordenadas por menor numero de tentativas na palavra principal, depois menor horario de
	 * conclusao no servidor, depois username e id. O Dobrar aposta nao entra nas tentativas nem no
	 * horario: ganhar so marca o bonus; perder muda a sessao principal para LOST e ela sai daqui.
	 */
	private List<Ranked> ranked(LocalDate day) {
		return jdbc.query("select s.user_id,u.username,u.name,count(g.attempt_no) as attempts,"
			+ "s.completed_at,s.double_bonus " + RANKED_WINS
			+ "group by s.user_id,u.username,u.name,s.completed_at,s.double_bonus "
			+ "order by count(g.attempt_no) asc,min(s.completed_at) asc,u.username asc,s.user_id asc",
			(r, n) -> new Ranked(r.getString(1), r.getString(2), r.getString(3), r.getInt(4),
				r.getTimestamp(5).toInstant().toString(), r.getBoolean(6)),
			Date.valueOf(day));
	}

	@Transactional(readOnly = true)
	public Ranking leaderboard() {
		return leaderboard(null);
	}

	/**
	 * Ranking publico do dia pedido (sem data = hoje; o historico aceita qualquer dia passado, mas
	 * nunca o futuro). A fila de premiacao e a notificacao usam exatamente a mesma ordem.
	 */
	@Transactional(readOnly = true)
	public Ranking leaderboard(LocalDate requestedDate) {
		LocalDate day = requestedDate == null ? today() : requestedDate;
		if (day.isAfter(today())) {
			throw new ApiException(400, "INVALID_CHALLENGE_DATE", "Ranking de um dia futuro nao existe.");
		}
		Map<String, int[]> doubleSolved = solvedDoubleAttempts(Date.valueOf(day));
		List<Entry> items = ranked(day).stream().limit(100).map(row -> {
			int[] solved = row.doubled() ? doubleSolved.get(row.userId()) : null;
			return new Entry(row.username(), row.name(), row.attempts(), row.completedAt(), row.doubled(),
				solved != null && solved[0] > 0 ? solved[0] : null,
				solved != null && solved[1] > 0 ? solved[1] : null);
		}).toList();
		return new Ranking(items);
	}

	/** Em que tentativa cada uma das duas palavras do "Dobrar aposta" foi resolvida, por conta. */
	private Map<String, int[]> solvedDoubleAttempts(Date day) {
		Map<String, int[]> solved = new HashMap<>();
		String allCorrect = "CORRECT,CORRECT,CORRECT,CORRECT,CORRECT";
		jdbc.query("select user_id,attempt_no,marks_a,marks_b from daily_word_double_guesses "
			+ "where challenge_date=? order by attempt_no", rs -> {
				int[] found = solved.computeIfAbsent(rs.getString(1), k -> new int[2]);
				int attempt = rs.getInt(2);
				if (found[0] == 0 && allCorrect.equals(rs.getString(3))) {
					found[0] = attempt;
				}
				if (found[1] == 0 && allCorrect.equals(rs.getString(4))) {
					found[1] = attempt;
				}
			}, day);
		return solved;
	}

	/** Accounts in the day's ranking order, without the 100 cap and without who missed: the prize queue. */
	@Transactional(readOnly = true)
	public List<String> payoutOrder(LocalDate day) {
		return ranked(day).stream().map(Ranked::userId).toList();
	}
}
