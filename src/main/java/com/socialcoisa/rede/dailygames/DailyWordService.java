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

	/** Banco curado de respostas (290 palavras, categorias e dificuldade) em pt-BR. */
	public static final List<Answer> ANSWERS = loadAnswers();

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

	public record Entry(String username, String name, int attempts, String completedAt) {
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

	/** Escolha diária determinística: mistura por ciclo e evita repetir qualquer resposta recente. */
	private String pickAnswer(LocalDate day) {
		List<String> recent = jdbc.query("select answer from daily_word_challenges "
			+ "where challenge_date<? order by challenge_date desc limit 120",
			(r, n) -> r.getString(1), Date.valueOf(day));
		Set<String> blocked = Set.copyOf(recent);
		List<Answer> order = new ArrayList<>(ANSWERS);
		int size = order.size();
		long epoch = day.toEpochDay();
		long cycle = Math.floorDiv(epoch, size);
		long seed = cycle * 0x9E3779B97F4A7C15L + 0x5DEECE66DL;
		Collections.shuffle(order, new Random(seed));
		int start = (int) Math.floorMod(epoch, size);
		for (int i = 0; i < size; i++) {
			String candidate = order.get((start + i) % size).word();
			if (!blocked.contains(candidate)) {
				return candidate;
			}
		}
		return order.get(start).word();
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

	@Transactional(readOnly = true)
	public Ranking leaderboard() {
		List<Entry> items = jdbc.query("select u.username,u.name,count(g.attempt_no) as attempts,s.completed_at "
			+ RANKED_WINS + "group by u.username,u.name,s.completed_at "
			+ "order by attempts asc,s.completed_at asc,u.username asc limit 100",
			(r, n) -> new Entry(r.getString(1), r.getString(2), r.getInt(3), r.getTimestamp(4).toInstant().toString()),
			Date.valueOf(today()));
		return new Ranking(items);
	}

	/** Accounts in the day's ranking order, without the 100 cap and without who missed: the prize queue. */
	@Transactional(readOnly = true)
	public List<String> payoutOrder(LocalDate day) {
		return jdbc.query("select s.user_id " + RANKED_WINS + "group by s.user_id,u.username "
			+ "order by count(g.attempt_no) asc,min(s.completed_at) asc,u.username asc",
			(r, n) -> r.getString(1), Date.valueOf(day));
	}
}
