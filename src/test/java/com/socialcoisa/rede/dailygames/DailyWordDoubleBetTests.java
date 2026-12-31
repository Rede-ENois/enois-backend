package com.socialcoisa.rede.dailygames;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.sql.Date;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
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

class DailyWordDoubleBetTests {

	private static final LocalDate DAY = LocalDate.parse("2026-10-18");

	private JdbcTemplate database() {
		DriverManagerDataSource ds = new DriverManagerDataSource(
			"jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
		new ResourceDatabasePopulator(new ClassPathResource("db/migration/V118__daily_word_games.sql"),
			new ClassPathResource("db/migration/V119__daily_maze_games.sql"),
			new ClassPathResource("db/migration/V247__daily_games_integrity_flag.sql"),
			new ClassPathResource("db/migration/V412__daily_word_double_bet.sql")).execute(ds);
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		jdbc.execute("create table users (id varchar(255), username varchar(80), name varchar(160))");
		jdbc.update("insert into users values "
			+ "('u1','ana','Ana'),('u2','bia','Bia'),('u3','caio','Caio'),('u4','dara','Dara')");
		return jdbc;
	}

	private String winMain(DailyWordService service, JdbcTemplate jdbc, MutableClock clock, String user,
			String requestId) {
		service.start(user);
		String answer = jdbc.queryForObject("select answer from daily_word_challenges where challenge_date=?",
			String.class, Date.valueOf(DAY));
		clock.advance(Duration.ofSeconds(5));
		var state = service.guess(user, answer, requestId, null);
		assertEquals("WON", state.status());
		return answer;
	}

	@Test
	void acertarAsDuasPalavrasNaMesmaSessaoDobraOBonus() {
		JdbcTemplate jdbc = database();
		MutableClock clock = new MutableClock(Instant.parse("2026-10-18T12:00:00Z"));
		DailyWordService service = new DailyWordService(jdbc, clock, mock(CoinService.class));
		winMain(service, jdbc, clock, "u1", "request_main_1");

		assertTrue(service.doubleState("u1", null).canStart());
		var started = service.startDouble("u1", null);
		assertEquals("IN_PROGRESS", started.status());
		assertFalse(started.canStart());
		assertNull(started.answerA());
		assertNull(started.answerB());

		var answers = jdbc.queryForMap("select answer_a,answer_b from daily_word_double_challenges where challenge_date=?",
			Date.valueOf(DAY));
		String answerA = String.valueOf(answers.get("answer_a"));
		String answerB = String.valueOf(answers.get("answer_b"));
		assertFalse(answerA.equals(answerB));

		clock.advance(Duration.ofSeconds(5));
		var afterA = service.guessDouble("u1", answerA, "double_req_01", null);
		assertEquals("IN_PROGRESS", afterA.status());
		assertEquals(1, afterA.guesses().size());
		assertTrue(afterA.guesses().get(0).marksA().stream().allMatch("CORRECT"::equals));
		assertEquals(5, afterA.guesses().get(0).marksB().size());

		clock.advance(Duration.ofSeconds(5));
		var won = service.guessDouble("u1", answerB, "double_req_02", null);
		assertEquals("WON", won.status());
		assertEquals(2, won.guesses().size());
		assertEquals(answerA, won.answerA());
		assertEquals(answerB, won.answerB());
		assertTrue(service.doubleBonus(DAY, "u1"));
		assertEquals("WON", service.state("u1", null).status());
		assertEquals("WON", jdbc.queryForObject("select double_status from daily_word_sessions where user_id='u1'",
			String.class));
		assertEquals(List.of("u1"), service.payoutOrder(DAY));
		var entry = service.leaderboard().items().get(0);
		assertEquals("ana", entry.username());
		assertTrue(entry.doubled());
		assertEquals(1, entry.doubleAttemptsA());
		assertEquals(2, entry.doubleAttemptsB());
	}

	@Test
	void falharEmUmaDasPalavrasPerdeAVitoriaESaiDoRanking() {
		JdbcTemplate jdbc = database();
		MutableClock clock = new MutableClock(Instant.parse("2026-10-18T12:00:00Z"));
		DailyWordService service = new DailyWordService(jdbc, clock, mock(CoinService.class));
		winMain(service, jdbc, clock, "u2", "request_main_2");
		service.startDouble("u2", null);
		var answers = jdbc.queryForMap("select answer_a,answer_b from daily_word_double_challenges where challenge_date=?",
			Date.valueOf(DAY));
		String answerA = String.valueOf(answers.get("answer_a"));
		String answerB = String.valueOf(answers.get("answer_b"));
		Set<String> used = new HashSet<>(Set.of(answerA, answerB));
		List<String> wrong = new ArrayList<>();
		for (DailyWordService.Answer answer : DailyWordService.ANSWERS) {
			if (used.add(answer.word())) {
				wrong.add(answer.word());
			}
			if (wrong.size() == 6) break;
		}
		DailyWordService.DoubleState last = null;
		for (int i = 0; i < 6; i++) {
			clock.advance(Duration.ofSeconds(5));
			last = service.guessDouble("u2", wrong.get(i), "double_wrong_0" + i, null);
		}
		assertEquals("LOST", last.status());
		assertEquals(answerA, last.answerA());
		assertEquals(answerB, last.answerB());
		assertFalse(service.doubleBonus(DAY, "u2"));
		var main = service.state("u2", null);
		assertEquals("LOST", main.status());
		assertEquals(0, service.payoutOrder(DAY).size());
		assertEquals("LOST", jdbc.queryForObject("select double_status from daily_word_sessions where user_id='u2'",
			String.class));
		assertTrue(service.leaderboard().items().isEmpty());
	}

	@Test
	void dobrouApostaSoDepoisDeVencerEAceitaIdempotenciaEGuardaIngles() {
		JdbcTemplate jdbc = database();
		MutableClock clock = new MutableClock(Instant.parse("2026-10-18T12:00:00Z"));
		DailyWordService service = new DailyWordService(jdbc, clock, mock(CoinService.class));
		service.start("u3");
		var notWon = assertThrows(ApiException.class, () -> service.startDouble("u3", null));
		assertEquals("DOUBLE_BET_REQUIRES_WIN", notWon.code());
		assertFalse(service.doubleState("u3", null).canStart());

		winMain(service, jdbc, clock, "u4", "request_main_4");
		service.startDouble("u4", null);
		var answers = jdbc.queryForMap("select answer_a,answer_b from daily_word_double_challenges where challenge_date=?",
			Date.valueOf(DAY));
		String answerA = String.valueOf(answers.get("answer_a"));
		clock.advance(Duration.ofSeconds(5));
		service.guessDouble("u4", answerA, "double_idem_01", null);
		// Mesmo requestId e mesmo palpite: replay sem consumir tentativa.
		var replay = service.guessDouble("u4", answerA, "double_idem_01", null);
		assertEquals(1, replay.guesses().size());
		var conflict = assertThrows(ApiException.class,
			() -> service.guessDouble("u4", "AMIGO".equals(answerA) ? "AMORA" : "AMIGO", "double_idem_01", null));
		assertEquals("IDEMPOTENCY_CONFLICT", conflict.code());
		var reused = assertThrows(ApiException.class,
			() -> service.guessDouble("u4", answerA, "double_idem_02", null));
		assertEquals("GUESS_ALREADY_USED", reused.code());
	}
}
