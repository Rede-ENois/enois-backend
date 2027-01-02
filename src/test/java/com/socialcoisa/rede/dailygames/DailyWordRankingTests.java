package com.socialcoisa.rede.dailygames;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.PlatformTransactionManager;

import com.socialcoisa.rede.coin.application.CoinRateService;
import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.coin.domain.CoinRate;
import com.socialcoisa.rede.notifications.application.NotificationService;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.profile.domain.UserProfile;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Regras de classificacao do Palavras: a palavra principal decide tentativas e horario; o
 * Dobrar aposta so marca o bonus (venceu) ou tira a vitoria (perdeu). Leaderboard publico, fila
 * de premio e notificacao usam a mesma ordem.
 */
class DailyWordRankingTests {

	private static final LocalDate DAY = LocalDate.parse("2026-10-18");
	private static final Instant START = Instant.parse("2026-10-18T12:00:00Z");
	private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
	private static final Instant DAY_START = DAY.atStartOfDay(ZONE).toInstant();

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
			+ "('u1','ana','Ana'),('u2','bia','Bia'),('u3','caio','Caio'),('u4','dara','Dara'),"
			+ "('u5','eli','Eli'),('u6','fabio','Fabio'),('u7','gabi','Gabi'),('u8','hugo','Hugo'),"
			+ "('u9','iris','Iris'),('u10','joao','Joao')");
		return jdbc;
	}

	private static LocalDate dayAt(Clock clock) {
		return LocalDate.now(clock.withZone(ZONE));
	}

	private static List<String> wrongWords(String avoidA, String avoidB, int count) {
		List<String> wrong = new ArrayList<>();
		if (count == 0) {
			return wrong;
		}
		for (DailyWordService.Answer answer : DailyWordService.ANSWERS) {
			String word = answer.word();
			if (word.equals(avoidA) || word.equals(avoidB) || wrong.contains(word)) {
				continue;
			}
			wrong.add(word);
			if (wrong.size() == count) {
				break;
			}
		}
		assertEquals(count, wrong.size());
		return wrong;
	}

	private static void winMain(DailyWordService service, JdbcTemplate jdbc, MutableClock clock, String user,
			int wrongGuesses, String prefix) {
		service.start(user);
		String answer = jdbc.queryForObject("select answer from daily_word_challenges where challenge_date=?",
			String.class, Date.valueOf(dayAt(clock)));
		List<String> wrong = wrongWords(answer, null, wrongGuesses);
		for (int i = 0; i < wrongGuesses; i++) {
			clock.advance(Duration.ofSeconds(1));
			service.guess(user, wrong.get(i), "request_" + prefix + "_w" + i, null);
		}
		clock.advance(Duration.ofSeconds(1));
		assertEquals("WON", service.guess(user, answer, "request_" + prefix + "_win", null).status());
	}

	private static void winDouble(DailyWordService service, JdbcTemplate jdbc, MutableClock clock, String user,
			String prefix) {
		service.startDouble(user, null);
		var answers = jdbc.queryForMap("select answer_a,answer_b from daily_word_double_challenges "
			+ "where challenge_date=?", Date.valueOf(dayAt(clock)));
		String answerA = String.valueOf(answers.get("answer_a"));
		String answerB = String.valueOf(answers.get("answer_b"));
		clock.advance(Duration.ofSeconds(1));
		assertEquals("IN_PROGRESS", service.guessDouble(user, answerA, "request_" + prefix + "_d1", null).status());
		clock.advance(Duration.ofSeconds(1));
		assertEquals("WON", service.guessDouble(user, answerB, "request_" + prefix + "_d2", null).status());
	}

	private static void loseDouble(DailyWordService service, JdbcTemplate jdbc, MutableClock clock, String user,
			String prefix) {
		service.startDouble(user, null);
		var answers = jdbc.queryForMap("select answer_a,answer_b from daily_word_double_challenges "
			+ "where challenge_date=?", Date.valueOf(dayAt(clock)));
		List<String> wrong = wrongWords(String.valueOf(answers.get("answer_a")),
			String.valueOf(answers.get("answer_b")), 6);
		DailyWordService.DoubleState last = null;
		for (int i = 0; i < 6; i++) {
			clock.advance(Duration.ofSeconds(1));
			last = service.guessDouble(user, wrong.get(i), "request_" + prefix + "_dw" + i, null);
		}
		assertEquals("LOST", last.status());
	}

	private static List<String> usernames(DailyWordService.Ranking ranking) {
		return ranking.items().stream().map(DailyWordService.Entry::username).toList();
	}

	private static String bodyFor(RewardProbe probe, String userId) {
		return probe.notifications.stream().filter(n -> n[0].equals(userId)).map(n -> n[1]).findFirst()
			.orElseThrow(() -> new AssertionError("sem notificacao para " + userId));
	}

	private static final class RewardProbe {
		final DailyGameRewardsService service;
		final Map<String, Long> paid = new LinkedHashMap<>();
		final Map<String, String> rewardMessages = new LinkedHashMap<>();
		final List<String[]> notifications = new ArrayList<>();

		RewardProbe(DailyWordService words, Set<String> eligibleIds) {
			CoinService coins = mock(CoinService.class);
			CoinRateService rates = mock(CoinRateService.class);
			NotificationService notificationService = mock(NotificationService.class);
			UserProfileRepository profiles = mock(UserProfileRepository.class);
			DailyMazeService maze = mock(DailyMazeService.class);
			DailyBlocksService blocks = mock(DailyBlocksService.class);
			Set<String> rewardedRefs = new HashSet<>();
			when(rates.currentBrlMicros()).thenReturn(CoinRate.INITIAL_BRL_MICROS);
			when(maze.payoutOrder(any())).thenReturn(List.of());
			when(blocks.payoutOrder(any())).thenReturn(List.of());
			when(coins.hasReward(anyString())).thenAnswer(call -> rewardedRefs.contains(call.getArgument(0)));
			doAnswer(call -> {
				String user = call.getArgument(0);
				long amount = call.getArgument(1);
				String ref = call.getArgument(2);
				if (rewardedRefs.add(ref)) {
					paid.put(user, amount);
					rewardMessages.put(user, call.getArgument(3));
				}
				return null;
			}).when(coins).reward(anyString(), anyLong(), anyString(), anyString());
			doAnswer(call -> {
				notifications.add(new String[] { call.getArgument(0), call.getArgument(4) });
				return null;
			}).when(notificationService).create(anyString(), anyString(), anyString(), anyString(), anyString(),
				anyString(), anyString());
			when(profiles.findAllByIds(anyCollection())).thenAnswer(call -> {
				Collection<String> ids = call.getArgument(0);
				List<UserProfile> found = new ArrayList<>();
				for (String id : ids) {
					if (!eligibleIds.contains(id)) {
						continue;
					}
					UserProfile profile = mock(UserProfile.class);
					when(profile.id()).thenReturn(id);
					when(profile.identityVerified()).thenReturn(true);
					when(profile.createdAt()).thenReturn(DAY_START.minus(Duration.ofDays(30)));
					found.add(profile);
				}
				return found;
			});
			Clock rewardClock = Clock.fixed(DAY.plusDays(2).atTime(15, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
			this.service = new DailyGameRewardsService(coins, rates, notificationService, profiles, rewardClock,
				mock(PlatformTransactionManager.class), words, maze, blocks);
		}
	}

	@Test
	void relatoPrimeiroLugarViraNonoQuandoOitoElegiveisFazemMenosTentativas() {
		JdbcTemplate jdbc = database();
		MutableClock clock = new MutableClock(START);
		DailyWordService service = new DailyWordService(jdbc, clock, mock(CoinService.class));

		// 1) A pessoa termina a palavra principal primeiro, com 4 tentativas, e esta em 1o lugar.
		winMain(service, jdbc, clock, "u1", 3, "u1");
		assertEquals(List.of("ana"), usernames(service.leaderboard()));
		assertEquals(List.of("u1"), service.payoutOrder(DAY));

		// 2) Ela dobra a aposta e ganha as duas palavras: bonus marcado, tentativas e horario intactos.
		winDouble(service, jdbc, clock, "u1", "u1d");
		var depoisDoDuetto = service.leaderboard().items().get(0);
		assertEquals("ana", depoisDoDuetto.username());
		assertEquals(4, depoisDoDuetto.attempts());
		assertTrue(depoisDoDuetto.doubled());
		assertEquals(1, depoisDoDuetto.doubleAttemptsA());
		assertEquals(2, depoisDoDuetto.doubleAttemptsB());
		assertEquals(List.of("u1"), service.payoutOrder(DAY));

		// 3) Oito participantes concluem depois com menos tentativas (1 a 3).
		int[] attempts = { 1, 1, 1, 2, 2, 2, 3, 3 };
		for (int i = 0; i < attempts.length; i++) {
			winMain(service, jdbc, clock, "u" + (i + 2), attempts[i] - 1, "u" + (i + 2));
		}

		// 4) O ranking final e a fila do premio concordam: ana cai para o 9o lugar; o Dobrar aposta
		// nao mudou as tentativas dela (4), so os outros a superaram por fazer menos tentativas.
		var board = service.leaderboard().items();
		assertEquals(List.of("bia", "caio", "dara", "eli", "fabio", "gabi", "hugo", "iris", "ana"),
			usernames(service.leaderboard()));
		assertEquals(9, board.size());
		assertEquals(4, board.get(8).attempts());
		assertTrue(board.get(8).doubled());
		for (int i = 0; i < 8; i++) {
			assertTrue(board.get(i).attempts() < 4);
		}
		assertEquals(List.of("u2", "u3", "u4", "u5", "u6", "u7", "u8", "u9", "u1"), service.payoutOrder(DAY));

		// 5) O fechamento paga e notifica exatamente na ordem do ranking exibido; ana recebe 9o lugar
		// e o premio dobrado por ter vencido o duetto.
		Set<String> elegiveis = Set.of("u1", "u2", "u3", "u4", "u5", "u6", "u7", "u8", "u9");
		RewardProbe rewards = new RewardProbe(service, elegiveis);
		assertEquals(9, rewards.service.settle(DAY));
		assertEquals(rewards.service.prizeFor(1), rewards.paid.get("u2"));
		assertEquals(rewards.service.prizeFor(9) * 2, rewards.paid.get("u1"));
		assertTrue(bodyFor(rewards, "u1").contains("Você ficou em 9º lugar em Palavras de 2026-10-18"));
		assertTrue(bodyFor(rewards, "u1").contains("(aposta dobrada)"));
		assertTrue(bodyFor(rewards, "u2").contains("Você ficou em 1º lugar em Palavras de 2026-10-18"));
		assertFalse(bodyFor(rewards, "u2").contains("aposta dobrada"));
	}

	@Test
	void dobrarApostaVencidaMantemAPosicaoEDobraOPremio() {
		JdbcTemplate jdbc = database();
		MutableClock clock = new MutableClock(START);
		DailyWordService service = new DailyWordService(jdbc, clock, mock(CoinService.class));
		winMain(service, jdbc, clock, "u1", 1, "u1");
		winMain(service, jdbc, clock, "u2", 1, "u2");
		winDouble(service, jdbc, clock, "u1", "u1d");

		var board = service.leaderboard().items();
		assertEquals(List.of("ana", "bia"), usernames(service.leaderboard()));
		assertEquals(2, board.get(0).attempts());
		assertTrue(board.get(0).doubled());
		assertEquals(1, board.get(0).doubleAttemptsA());
		assertEquals(2, board.get(0).doubleAttemptsB());
		assertEquals(2, board.get(1).attempts());
		assertFalse(board.get(1).doubled());
		assertEquals(List.of("u1", "u2"), service.payoutOrder(DAY));

		RewardProbe rewards = new RewardProbe(service, Set.of("u1", "u2"));
		assertEquals(2, rewards.service.settle(DAY));
		assertEquals(rewards.service.prizeFor(1) * 2, rewards.paid.get("u1"));
		assertEquals(rewards.service.prizeFor(2), rewards.paid.get("u2"));
		assertTrue(bodyFor(rewards, "u1").contains("1º lugar"));
		assertTrue(bodyFor(rewards, "u1").contains("(aposta dobrada)"));
		assertTrue(bodyFor(rewards, "u2").contains("2º lugar"));
		assertFalse(bodyFor(rewards, "u2").contains("aposta dobrada"));
	}

	@Test
	void perderODobrarApostaRemoveDoRankingSemAfetarOsDemais() {
		JdbcTemplate jdbc = database();
		MutableClock clock = new MutableClock(START);
		DailyWordService service = new DailyWordService(jdbc, clock, mock(CoinService.class));
		winMain(service, jdbc, clock, "u1", 0, "u1");
		winMain(service, jdbc, clock, "u2", 0, "u2");
		loseDouble(service, jdbc, clock, "u1", "u1d");

		assertEquals("LOST", service.state("u1", null).status());
		assertEquals("LOST", service.doubleState("u1", null).status());
		assertFalse(service.doubleBonus(DAY, "u1"));
		assertEquals("WON", service.state("u2", null).status());
		assertEquals(List.of("bia"), usernames(service.leaderboard()));
		assertEquals(List.of("u2"), service.payoutOrder(DAY));

		RewardProbe rewards = new RewardProbe(service, Set.of("u1", "u2"));
		assertEquals(1, rewards.service.settle(DAY));
		assertFalse(rewards.paid.containsKey("u1"));
		assertEquals(rewards.service.prizeFor(1), rewards.paid.get("u2"));
		assertEquals(1, rewards.notifications.size());
		assertEquals("u2", rewards.notifications.get(0)[0]);
		assertTrue(bodyFor(rewards, "u2").contains("1º lugar"));
	}

	@Test
	void quemNaoParticipaOuNaoTerminaODobrarMantemPosicaoEPremioNormal() {
		JdbcTemplate jdbc = database();
		MutableClock clock = new MutableClock(START);
		DailyWordService service = new DailyWordService(jdbc, clock, mock(CoinService.class));
		winMain(service, jdbc, clock, "u1", 0, "u1");
		winMain(service, jdbc, clock, "u2", 1, "u2");
		winMain(service, jdbc, clock, "u3", 2, "u3");
		// u3 comeca o duetto e nao responde nenhuma tentativa.
		assertEquals("IN_PROGRESS", service.startDouble("u3", null).status());
		assertEquals("IN_PROGRESS", service.doubleState("u3", null).status());

		var board = service.leaderboard().items();
		assertEquals(List.of("ana", "bia", "caio"), usernames(service.leaderboard()));
		assertEquals(1, board.get(0).attempts());
		assertEquals(2, board.get(1).attempts());
		assertEquals(3, board.get(2).attempts());
		assertTrue(board.stream().noneMatch(DailyWordService.Entry::doubled));
		assertEquals(List.of("u1", "u2", "u3"), service.payoutOrder(DAY));

		RewardProbe rewards = new RewardProbe(service, Set.of("u1", "u2", "u3"));
		assertEquals(3, rewards.service.settle(DAY));
		assertEquals(rewards.service.prizeFor(1), rewards.paid.get("u1"));
		assertEquals(rewards.service.prizeFor(2), rewards.paid.get("u2"));
		assertEquals(rewards.service.prizeFor(3), rewards.paid.get("u3"));
		assertTrue(bodyFor(rewards, "u3").contains("3º lugar"));
		assertFalse(bodyFor(rewards, "u3").contains("aposta dobrada"));
	}

	@Test
	void rankingPorDataSeparaHojeDeOntemEIncluiRetomadaDoDiaAnterior() {
		JdbcTemplate jdbc = database();
		MutableClock clock = new MutableClock(START);
		DailyWordService service = new DailyWordService(jdbc, clock, mock(CoinService.class));
		winMain(service, jdbc, clock, "u1", 0, "u1");

		clock.advance(Duration.ofDays(1));
		winMain(service, jdbc, clock, "u2", 0, "u2");

		// u3 comecou ontem e so termina hoje, pela retomada.
		jdbc.update("insert into daily_word_sessions (challenge_date,user_id,status,started_at) values (?,?,?,?)",
			Date.valueOf(DAY), "u3", "IN_PROGRESS", Timestamp.from(START.minusSeconds(600)));
		String answerDay = jdbc.queryForObject("select answer from daily_word_challenges where challenge_date=?",
			String.class, Date.valueOf(DAY));
		clock.advance(Duration.ofSeconds(1));
		var retomada = service.guess("u3", answerDay, "request_u3_retomada", DAY);
		assertEquals("WON", retomada.status());
		assertEquals(DAY, retomada.date());

		assertEquals(List.of("ana", "caio"), usernames(service.leaderboard(DAY)));
		assertEquals(List.of("bia"), usernames(service.leaderboard()));
		assertEquals(List.of("bia"), usernames(service.leaderboard(DAY.plusDays(1))));
		assertEquals(List.of("u1", "u3"), service.payoutOrder(DAY));
		assertEquals(List.of("u2"), service.payoutOrder(DAY.plusDays(1)));
		assertTrue(service.leaderboard(LocalDate.parse("2020-01-01")).items().isEmpty());

		ApiException futuro = assertThrows(ApiException.class, () -> service.leaderboard(DAY.plusDays(2)));
		assertEquals("INVALID_CHALLENGE_DATE", futuro.code());
	}

	@Test
	void empateUsaConclusaoMaisAntigaDepoisUsernameDeFormaDeterministica() {
		JdbcTemplate jdbc = database();
		MutableClock clock = new MutableClock(START);
		DailyWordService service = new DailyWordService(jdbc, clock, mock(CoinService.class));
		service.start("u3");
		service.start("u2");
		service.start("u1");
		clock.advance(Duration.ofSeconds(1));
		String answer = jdbc.queryForObject("select answer from daily_word_challenges where challenge_date=?",
			String.class, Date.valueOf(DAY));
		// Mesma tentativa (1) e mesmo completed_at, inseridos fora de ordem alfabetica.
		assertEquals("WON", service.guess("u3", answer, "request_tie_u3", null).status());
		assertEquals("WON", service.guess("u2", answer, "request_tie_u2", null).status());
		assertEquals("WON", service.guess("u1", answer, "request_tie_u1", null).status());

		assertEquals(List.of("ana", "bia", "caio"), usernames(service.leaderboard(DAY)));
		assertEquals(List.of("u1", "u2", "u3"), service.payoutOrder(DAY));
		assertEquals(usernames(service.leaderboard(DAY)), usernames(service.leaderboard(DAY)));

		// Quem concluiu antes vence o empate de tentativas mesmo com username posterior.
		clock.advance(Duration.ofSeconds(1));
		winMain(service, jdbc, clock, "u4", 0, "u4");
		winMain(service, jdbc, clock, "u10", 0, "u10");
		var board = service.leaderboard(DAY).items();
		assertEquals(List.of("ana", "bia", "caio", "dara", "joao"), board.stream()
			.map(DailyWordService.Entry::username).toList());
		assertEquals(List.of("u1", "u2", "u3", "u4", "u10"), service.payoutOrder(DAY));
	}

	@Test
	void fechamentoRepetidoNaoDuplicaPremioNemNotificacaoEMantemOMesmoRanking() {
		JdbcTemplate jdbc = database();
		MutableClock clock = new MutableClock(START);
		DailyWordService service = new DailyWordService(jdbc, clock, mock(CoinService.class));
		winMain(service, jdbc, clock, "u1", 0, "u1");
		winMain(service, jdbc, clock, "u2", 1, "u2");
		winMain(service, jdbc, clock, "u3", 1, "u3");
		winDouble(service, jdbc, clock, "u2", "u2d");
		loseDouble(service, jdbc, clock, "u3", "u3d");

		assertEquals(List.of("ana", "bia"), usernames(service.leaderboard()));
		assertEquals(List.of("u1", "u2"), service.payoutOrder(DAY));

		RewardProbe rewards = new RewardProbe(service, Set.of("u1", "u2", "u3"));
		assertEquals(2, rewards.service.settle(DAY));
		assertEquals(rewards.service.prizeFor(1), rewards.paid.get("u1"));
		assertEquals(rewards.service.prizeFor(2) * 2, rewards.paid.get("u2"));
		assertTrue(bodyFor(rewards, "u1").contains("1º lugar"));
		assertTrue(bodyFor(rewards, "u2").contains("2º lugar"));
		assertTrue(bodyFor(rewards, "u2").contains("(aposta dobrada)"));

		assertEquals(0, rewards.service.settle(DAY));
		assertEquals(2, rewards.paid.size());
		assertEquals(2, rewards.notifications.size());
		assertEquals(List.of("ana", "bia"), usernames(service.leaderboard()));
		assertEquals(List.of("u1", "u2"), service.payoutOrder(DAY));
	}
}
