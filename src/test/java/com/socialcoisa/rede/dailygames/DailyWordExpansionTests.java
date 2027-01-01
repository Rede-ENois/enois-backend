package com.socialcoisa.rede.dailygames;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.Map;
import static org.mockito.Mockito.mock;

import java.sql.Date;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import com.socialcoisa.rede.coin.application.CoinService;

class DailyWordExpansionTests {

	@Test
	void bancoDeRespostasTemMilPalavrasComDiversidadeCategoriasEDificuldades() {
		assertEquals(1000, DailyWordService.ANSWERS.size());
		assertTrue(DailyWordService.ANSWERS.stream().map(DailyWordService.Answer::word).distinct().count()
			== DailyWordService.ANSWERS.size());
		assertTrue(DailyWordService.ANSWERS.stream().allMatch(a -> a.word().matches("[A-Z]{5}")));
		var byDifficulty = DailyWordService.ANSWERS.stream()
			.collect(Collectors.groupingBy(DailyWordService.Answer::difficulty, Collectors.counting()));
		assertEquals(3, byDifficulty.size());
		assertTrue(byDifficulty.get("FACIL") >= 200);
		assertTrue(byDifficulty.get("MEDIO") >= 400);
		assertTrue(byDifficulty.get("DIFICIL") >= 150);
		var catalog = new DailyWordService(null, null, null).catalog();
		assertTrue(catalog.categories().size() >= 6);
		assertEquals(3, catalog.difficulties().size());
		assertEquals(DailyWordService.ANSWERS.size(), catalog.total());
	}

	@Test
	void rotacaoDiariaAlternaDificuldadeSemRepetirResposta() {
		DriverManagerDataSource ds = new DriverManagerDataSource(
			"jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
		new ResourceDatabasePopulator(new ClassPathResource("db/migration/V118__daily_word_games.sql"),
			new ClassPathResource("db/migration/V119__daily_maze_games.sql"),
			new ClassPathResource("db/migration/V247__daily_games_integrity_flag.sql")).execute(ds);
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		LocalDate firstDay = LocalDate.parse("2026-10-18");
		MutableClock clock = new MutableClock(Instant.parse("2026-10-18T12:00:00Z"));
		DailyWordService service = new DailyWordService(jdbc, clock, mock(CoinService.class));
		Map<String, String> difficultyByWord = DailyWordService.ANSWERS.stream()
			.collect(Collectors.toMap(DailyWordService.Answer::word, DailyWordService.Answer::difficulty,
				(a, b) -> a));
		String[] rotation = { "FACIL", "MEDIO", "DIFICIL", "MEDIO" };
		HashSet<String> seen = new HashSet<>();
		for (int day = 0; day < 12; day++) {
			service.start("u1");
			String answer = jdbc.queryForObject("select answer from daily_word_challenges where challenge_date=?",
				String.class, Date.valueOf(firstDay.plusDays(day)));
			assertTrue(seen.add(answer), "resposta repetida em " + day + " dias: " + answer);
			int slot = (int) Math.floorMod(firstDay.plusDays(day).toEpochDay(), rotation.length);
			assertEquals(rotation[slot], difficultyByWord.get(answer), "dificuldade do dia " + day);
			clock.advance(Duration.ofDays(1));
		}
	}

	@Test
	void escolhaDiariaNaoRepeteRespostaEmDiasConsecutivos() {
		DriverManagerDataSource ds = new DriverManagerDataSource(
			"jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
		new ResourceDatabasePopulator(new ClassPathResource("db/migration/V118__daily_word_games.sql"),
			new ClassPathResource("db/migration/V119__daily_maze_games.sql"),
			new ClassPathResource("db/migration/V247__daily_games_integrity_flag.sql")).execute(ds);
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		MutableClock clock = new MutableClock(Instant.parse("2026-10-18T12:00:00Z"));
		DailyWordService service = new DailyWordService(jdbc, clock, mock(CoinService.class));
		HashSet<String> seen = new HashSet<>();
		for (int day = 0; day < 30; day++) {
			service.start("u1");
			String answer = jdbc.queryForObject("select answer from daily_word_challenges where challenge_date=?",
				String.class, Date.valueOf("2026-10-18").toLocalDate().plusDays(day));
			assertTrue(seen.add(answer), "resposta repetida em " + day + " dias: " + answer);
			clock.advance(Duration.ofDays(1));
		}
		assertEquals(30, seen.size());
		assertEquals(30, jdbc.queryForObject("select count(*) from daily_word_challenges", Integer.class));
		assertTrue(List.of("FACIL", "MEDIO", "DIFICIL").stream()
			.allMatch(d -> DailyWordService.ANSWERS.stream().anyMatch(a -> a.difficulty().equals(d))));
	}
}
