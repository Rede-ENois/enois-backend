package com.socialcoisa.rede.dailygames;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.shared.web.ApiException;

class DailyWordAcheFacilTests {

	private static final LocalDate DAY = LocalDate.parse("2026-10-18");

	private JdbcTemplate database() {
		DriverManagerDataSource ds = new DriverManagerDataSource(
			"jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
		new ResourceDatabasePopulator(new ClassPathResource("db/migration/V118__daily_word_games.sql"),
			new ClassPathResource("db/migration/V119__daily_maze_games.sql"),
			new ClassPathResource("db/migration/V247__daily_games_integrity_flag.sql"),
			new ClassPathResource("db/migration/V412__daily_word_double_bet.sql"),
			new ClassPathResource("db/migration/V430__daily_word_ache_facil.sql")).execute(ds);
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		jdbc.execute("create table users (id varchar(255), username varchar(80), name varchar(160))");
		jdbc.update("insert into users values "
			+ "('u1','ana','Ana'),('u2','bia','Bia'),('u3','caio','Caio'),('u4','dara','Dara')");
		return jdbc;
	}

	private void winMain(DailyWordService service, JdbcTemplate jdbc, MutableClock clock, String user,
			String requestId) {
		service.start(user);
		String answer = jdbc.queryForObject("select answer from daily_word_challenges where challenge_date=?",
			String.class, Date.valueOf(dayAt(clock)));
		clock.advance(Duration.ofSeconds(5));
		var state = service.guess(user, answer, requestId, null);
		assertEquals("WON", state.status());
	}

	private List<String> challengeWords(JdbcTemplate jdbc, LocalDate day) {
		var row = jdbc.queryForMap("select answer_a,answer_b,answer_c,answer_d "
			+ "from daily_word_ache_facil_challenges where challenge_date=?", Date.valueOf(day));
		return List.of(String.valueOf(row.get("answer_a")), String.valueOf(row.get("answer_b")),
			String.valueOf(row.get("answer_c")), String.valueOf(row.get("answer_d")));
	}

	private List<String> wrongAllowedWords(JdbcTemplate jdbc, Set<String> avoid, int count) throws Exception {
		Set<String> answers = new HashSet<>(DailyWordService.ACHE_FACIL_ANSWERS);
		List<String> wrong = new ArrayList<>();
		try (var reader = new BufferedReader(new InputStreamReader(
				new ClassPathResource("dailygames/ache-facil-palpites-pt-br.txt").getInputStream(),
				StandardCharsets.UTF_8))) {
			reader.lines().map(String::trim).filter(w -> w.matches("[A-Z]{7}")).forEach(w -> {
				if (wrong.size() < count && !answers.contains(w) && !avoid.contains(w)) {
					wrong.add(w);
				}
			});
		}
		return wrong;
	}

	private static LocalDate dayAt(MutableClock clock) {
		return LocalDate.ofInstant(clock.instant(), ZoneId.of("America/Sao_Paulo"));
	}

	@Test
	void bancoProprioTem1200PalavrasDeSeteLetrasUnicas() {
		assertEquals(1200, DailyWordService.ACHE_FACIL_ANSWERS.size());
		assertEquals(1200, new HashSet<>(DailyWordService.ACHE_FACIL_ANSWERS).size());
		assertTrue(DailyWordService.ACHE_FACIL_ANSWERS.stream().allMatch(w -> w.matches("[A-Z]{7}")));
		assertEquals(7, WordRules.evaluate("ABACATE", "ABACAXI").length);
		assertArrayEquals(new String[] { "CORRECT", "CORRECT", "CORRECT", "CORRECT", "CORRECT", "ABSENT", "ABSENT" },
			WordRules.evaluate("ABACATE", "ABACAXI"));
	}

	@Test
	void comecaSoDepoisDeVencerODesafioPrincipalECriaQuatroPalavrasDistintas() {
		JdbcTemplate jdbc = database();
		MutableClock clock = new MutableClock(Instant.parse("2026-10-18T12:00:00Z"));
		DailyWordService service = new DailyWordService(jdbc, clock, mock(CoinService.class));
		service.start("u1");
		var blocked = assertThrows(ApiException.class, () -> service.startAcheFacil("u1", null));
		assertEquals("ACHE_FACIL_REQUIRES_WIN", blocked.code());
		assertFalse(service.acheFacilState("u1", null).canStart());

		winMain(service, jdbc, clock, "u1", "request_main_1");
		assertTrue(service.acheFacilState("u1", null).canStart());
		var started = service.startAcheFacil("u1", null);
		assertEquals("IN_PROGRESS", started.status());
		assertEquals(0, started.attempts());
		assertEquals(10, started.maxAttempts());
		assertFalse(started.canStart());
		assertNull(started.answerA());
		List<String> words = challengeWords(jdbc, DAY);
		assertEquals(4, words.size());
		assertEquals(4, new HashSet<>(words).size());
		assertTrue(words.stream().allMatch(w -> w.matches("[A-Z]{7}")));
		assertTrue(DailyWordService.ACHE_FACIL_ANSWERS.containsAll(words));
	}

	@Test
	void acertarAsQuatroPalavrasGanhaEBonusFicaAtivoEIdempotente() {
		JdbcTemplate jdbc = database();
		MutableClock clock = new MutableClock(Instant.parse("2026-10-18T12:00:00Z"));
		DailyWordService service = new DailyWordService(jdbc, clock, mock(CoinService.class));
		winMain(service, jdbc, clock, "u1", "request_main_2");
		service.startAcheFacil("u1", null);
		List<String> answers = challengeWords(jdbc, DAY);

		clock.advance(Duration.ofSeconds(5));
		var first = service.guessAcheFacil("u1", answers.get(0).toLowerCase(), "ache_req_01", null);
		assertEquals("IN_PROGRESS", first.status());
		assertEquals(1, first.attempts());
		assertEquals(1, first.guesses().size());
		assertTrue(first.guesses().get(0).marksA().stream().allMatch("CORRECT"::equals));
		assertEquals(7, first.guesses().get(0).marksB().size());
		assertNull(first.answerA());

		// Replay idempotente e conflito do mesmo requestId.
		var replay = service.guessAcheFacil("u1", answers.get(0), "ache_req_01", null);
		assertEquals(1, replay.attempts());
		String other = answers.get(1);
		var conflict = assertThrows(ApiException.class,
			() -> service.guessAcheFacil("u1", other, "ache_req_01", null));
		assertEquals("IDEMPOTENCY_CONFLICT", conflict.code());
		// Repetir palavra já usada não consome tentativa.
		var reused = assertThrows(ApiException.class,
			() -> service.guessAcheFacil("u1", answers.get(0), "ache_req_02", null));
		assertEquals("GUESS_ALREADY_USED", reused.code());
		// Palavra fora do dicionário de 7 letras ou com tamanho errado é recusada.
		var invalid = assertThrows(ApiException.class,
			() -> service.guessAcheFacil("u1", "AMIGO", "ache_req_03", null));
		assertEquals("INVALID_GUESS", invalid.code());
		var invalid7 = assertThrows(ApiException.class,
			() -> service.guessAcheFacil("u1", "ZZZZZZZ", "ache_req_04", null));
		assertEquals("INVALID_GUESS", invalid7.code());

		for (int i = 1; i < 4; i++) {
			clock.advance(Duration.ofSeconds(5));
			var state = service.guessAcheFacil("u1", answers.get(i), "ache_req_1" + i, null);
			assertEquals(i == 3 ? "WON" : "IN_PROGRESS", state.status());
		}
		var won = service.acheFacilState("u1", null);
		assertEquals("WON", won.status());
		assertEquals(4, won.guesses().size());
		assertEquals(answers.get(0), won.answerA());
		assertEquals(answers.get(1), won.answerB());
		assertEquals(answers.get(2), won.answerC());
		assertEquals(answers.get(3), won.answerD());
		assertTrue(service.acheFacilBonus(DAY, "u1"));
		assertFalse(service.doubleBonus(DAY, "u1"));
		assertEquals("WON", service.state("u1", null).status());
		assertEquals("WON", jdbc.queryForObject(
			"select ache_facil_status from daily_word_sessions where user_id='u1'", String.class));
		assertEquals(List.of("u1"), service.payoutOrder(DAY));
	}

	@Test
	void falharNasDezTentativasPerdeAVitoriaESaiDoRanking() throws Exception {
		JdbcTemplate jdbc = database();
		MutableClock clock = new MutableClock(Instant.parse("2026-10-18T12:00:00Z"));
		DailyWordService service = new DailyWordService(jdbc, clock, mock(CoinService.class));
		winMain(service, jdbc, clock, "u2", "request_main_3");
		service.startAcheFacil("u2", null);
		Set<String> answers = Set.copyOf(challengeWords(jdbc, DAY));
		List<String> wrong = wrongAllowedWords(jdbc, answers, 10);
		assertEquals(10, wrong.size());
		DailyWordService.AcheFacilState last = null;
		for (int i = 0; i < 10; i++) {
			clock.advance(Duration.ofSeconds(5));
			last = service.guessAcheFacil("u2", wrong.get(i), "ache_wrong_" + i, null);
		}
		assertEquals("LOST", last.status());
		assertEquals(10, last.attempts());
		assertEquals(answers, Set.of(last.answerA(), last.answerB(), last.answerC(), last.answerD()));
		assertFalse(service.acheFacilBonus(DAY, "u2"));
		assertEquals("LOST", service.state("u2", null).status());
		assertEquals(0, service.payoutOrder(DAY).size());
		var finished = assertThrows(ApiException.class,
			() -> service.guessAcheFacil("u2", wrong.get(0), "ache_after_end", null));
		assertEquals("GAME_FINISHED", finished.code());
	}

	@Test
	void desafiosDiariosNaoRepetemPalavrasNosUltimosDias() {
		JdbcTemplate jdbc = database();
		MutableClock clock = new MutableClock(Instant.parse("2026-10-18T12:00:00Z"));
		DailyWordService service = new DailyWordService(jdbc, clock, mock(CoinService.class));
		Set<String> seen = new HashSet<>();
		for (int day = 0; day < 15; day++) {
			if (day > 0) clock.advance(Duration.ofDays(1));
			LocalDate date = dayAt(clock);
			winMain(service, jdbc, clock, "u3", "request_main_day_" + day);
			service.startAcheFacil("u3", null);
			List<String> words = challengeWords(jdbc, date);
			assertEquals(4, new HashSet<>(words).size());
			for (String word : words) {
				assertTrue(seen.add(word), "palavra repetida em dias recentes: " + word);
			}
		}
		assertEquals(60, seen.size());
	}
}
