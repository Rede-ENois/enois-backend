package com.socialcoisa.rede.games.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.shared.web.TestAuthHelper;
import com.socialcoisa.rede.shared.web.TestDatabase;

import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class ExperienciasTests {

	@Autowired
	private MockMvc mockMvc;
	@Autowired
	private ObjectMapper objectMapper;
	@Autowired
	private JdbcTemplate jdbc;
	@Autowired
	private CoinService coins;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
		jdbc.update("delete from experiencia_achievements");
		jdbc.update("delete from experiencia_scores");
		jdbc.update("delete from experiencia_runs");
	}

	private String body(String game, Integer score, Long durationMs, Integer mistakes, String runId) throws Exception {
		Map<String, Object> payload = new HashMap<>();
		payload.put("game", game);
		payload.put("score", score);
		payload.put("durationMs", durationMs);
		payload.put("mistakes", mistakes);
		payload.put("runId", runId);
		return objectMapper.writeValueAsString(payload);
	}

	private String body(String game, int score, long durationMs) throws Exception {
		return body(game, score, durationMs, 0, null);
	}

	private String iniciarRodada(TestAuthHelper.AuthSession session, String game, long elapsedMs) throws Exception {
		MvcResult result = mockMvc.perform(post("/experiencias/rodada")
				.header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("game", game))))
			.andExpect(status().isOk())
			.andReturn();
		Map<?, ?> response = objectMapper.readValue(result.getResponse().getContentAsString(), Map.class);
		String runId = response.get("runId").toString();
		jdbc.update("update experiencia_runs set started_at = ? where id = ?",
			Timestamp.from(Instant.now().minusMillis(elapsedMs)), runId);
		return runId;
	}

	private void submit(TestAuthHelper.AuthSession session, String game, int score, long durationMs, int mistakes,
			String runId) throws Exception {
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body(game, score, durationMs, mistakes, runId)))
			.andExpect(status().isOk());
	}

	@Test
	void regrasExpoemOsDoisJogosComMetaTetoPremioEPerda() throws Exception {
		mockMvc.perform(get("/experiencias/regras"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.games[0].id").value("na_mosca"))
			.andExpect(jsonPath("$.games[0].goal").value(1000))
			.andExpect(jsonPath("$.games[0].rewardMf").value(5000))
			.andExpect(jsonPath("$.games[0].minDurationMs").value(3000))
			.andExpect(jsonPath("$.games[0].maxScore").value(50000))
			.andExpect(jsonPath("$.games[0].lossPerMistakeMf").value(0))
			.andExpect(jsonPath("$.games[1].id").value("eco"))
			.andExpect(jsonPath("$.games[1].goal").value(600))
			.andExpect(jsonPath("$.games[1].rewardMf").value(5000))
			.andExpect(jsonPath("$.games[1].minDurationMs").value(2000))
			.andExpect(jsonPath("$.games[1].maxScore").value(10000))
			.andExpect(jsonPath("$.games[1].lossPerMistakeMf").value(2000))
			.andExpect(jsonPath("$.games[2].id").value("empilha"))
			.andExpect(jsonPath("$.games[2].goal").value(800))
			.andExpect(jsonPath("$.games[2].rewardMf").value(5000))
			.andExpect(jsonPath("$.games[2].maxScore").value(20000))
			.andExpect(jsonPath("$.games[2].lossPerMistakeMf").value(1000))
			.andExpect(jsonPath("$.games[3].id").value("ritmo"))
			.andExpect(jsonPath("$.games[3].goal").value(800))
			.andExpect(jsonPath("$.games[3].rewardMf").value(5000))
			.andExpect(jsonPath("$.games[3].minDurationMs").value(3000))
			.andExpect(jsonPath("$.games[3].maxScore").value(10000))
			.andExpect(jsonPath("$.games[3].lossPerMistakeMf").value(1000))
			.andExpect(jsonPath("$.games[4].id").value("anzol"))
			.andExpect(jsonPath("$.games[4].goal").value(800))
			.andExpect(jsonPath("$.games[4].rewardMf").value(5000))
			.andExpect(jsonPath("$.games[4].minDurationMs").value(2000))
			.andExpect(jsonPath("$.games[4].maxScore").value(10000))
			.andExpect(jsonPath("$.games[4].lossPerMistakeMf").value(1000))
			.andExpect(jsonPath("$.games[5].id").value("desvia"))
			.andExpect(jsonPath("$.games[5].goal").value(800))
			.andExpect(jsonPath("$.games[5].rewardMf").value(5000))
			.andExpect(jsonPath("$.games[5].minDurationMs").value(2000))
			.andExpect(jsonPath("$.games[5].maxScore").value(10000))
			.andExpect(jsonPath("$.games[5].lossPerMistakeMf").value(1000))
			.andExpect(jsonPath("$.games[6].id").value("pares"))
			.andExpect(jsonPath("$.games[6].goal").value(600))
			.andExpect(jsonPath("$.games[6].rewardMf").value(5000))
			.andExpect(jsonPath("$.games[6].maxScore").value(5000))
			.andExpect(jsonPath("$.games[6].lossPerMistakeMf").value(1000))
			.andExpect(jsonPath("$.games[7].id").value("gatos"))
			.andExpect(jsonPath("$.games[7].goal").value(600))
			.andExpect(jsonPath("$.games[7].rewardMf").value(5000))
			.andExpect(jsonPath("$.games[7].minDurationMs").value(3000))
			.andExpect(jsonPath("$.games[7].maxScore").value(10000))
			.andExpect(jsonPath("$.games[7].lossPerMistakeMf").value(1000))
			.andExpect(jsonPath("$.games[8].id").value("labirinto"))
			.andExpect(jsonPath("$.games[8].goal").value(800))
			.andExpect(jsonPath("$.games[8].rewardMf").value(5000))
			.andExpect(jsonPath("$.games[8].minDurationMs").value(2000))
			.andExpect(jsonPath("$.games[8].maxScore").value(10000))
			.andExpect(jsonPath("$.games[8].lossPerMistakeMf").value(1000))
			.andExpect(jsonPath("$.games[9].id").value("circuito"))
			.andExpect(jsonPath("$.games[9].goal").value(800))
			.andExpect(jsonPath("$.games[9].rewardMf").value(5000))
			.andExpect(jsonPath("$.games[9].minDurationMs").value(2000))
			.andExpect(jsonPath("$.games[9].maxScore").value(10000))
			.andExpect(jsonPath("$.games[9].lossPerMistakeMf").value(1000))
			.andExpect(jsonPath("$.games[10].id").value("cesta"))
			.andExpect(jsonPath("$.games[10].goal").value(800))
			.andExpect(jsonPath("$.games[10].rewardMf").value(5000))
			.andExpect(jsonPath("$.games[10].minDurationMs").value(2000))
			.andExpect(jsonPath("$.games[10].maxScore").value(10000))
			.andExpect(jsonPath("$.games[10].lossPerMistakeMf").value(1000))
			.andExpect(jsonPath("$.games[11].id").value("pula"))
			.andExpect(jsonPath("$.games[11].goal").value(800))
			.andExpect(jsonPath("$.games[11].rewardMf").value(5000))
			.andExpect(jsonPath("$.games[11].minDurationMs").value(2000))
			.andExpect(jsonPath("$.games[11].maxScore").value(10000))
			.andExpect(jsonPath("$.games[11].lossPerMistakeMf").value(1000))
			.andExpect(jsonPath("$.games[12].id").value("balanca"))
			.andExpect(jsonPath("$.games[12].goal").value(800))
			.andExpect(jsonPath("$.games[12].rewardMf").value(5000))
			.andExpect(jsonPath("$.games[12].minDurationMs").value(2000))
			.andExpect(jsonPath("$.games[12].maxScore").value(10000))
			.andExpect(jsonPath("$.games[12].lossPerMistakeMf").value(1000))
			.andExpect(jsonPath("$.games[13].id").value("traco"))
			.andExpect(jsonPath("$.games[13].goal").value(800))
			.andExpect(jsonPath("$.games[13].rewardMf").value(5000))
			.andExpect(jsonPath("$.games[13].minDurationMs").value(2000))
			.andExpect(jsonPath("$.games[13].maxScore").value(10000))
			.andExpect(jsonPath("$.games[13].lossPerMistakeMf").value(1000))
			.andExpect(jsonPath("$.games[14].id").value("quebra_cabeca"))
			.andExpect(jsonPath("$.games[14].goal").value(800))
			.andExpect(jsonPath("$.games[14].rewardMf").value(5000))
			.andExpect(jsonPath("$.games[14].minDurationMs").value(2000))
			.andExpect(jsonPath("$.games[14].maxScore").value(10000))
			.andExpect(jsonPath("$.games[14].lossPerMistakeMf").value(1000));
	}

	@Test
	void rodadaExigeSessaoEValidaJogo() throws Exception {
		mockMvc.perform(post("/experiencias/rodada").contentType(MediaType.APPLICATION_JSON)
				.content("{\"game\":\"eco\"}"))
			.andExpect(status().isUnauthorized());
		var session = auth.authenticate("exp_rodada");
		mockMvc.perform(post("/experiencias/rodada").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content("{\"game\":\"nao_existe\"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_DESCONHECIDA"));
		mockMvc.perform(post("/experiencias/rodada").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content("{\"game\":\"eco\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("eco"))
			.andExpect(jsonPath("$.runId").isNotEmpty())
			.andExpect(jsonPath("$.seed").isNumber())
			.andExpect(jsonPath("$.startedAt").isNumber());
		Integer runs = jdbc.queryForObject(
			"select count(*) from experiencia_runs where user_id = ? and status = 'STARTED'", Integer.class,
			session.userId());
		assertThat(runs).isEqualTo(1);
	}

	@Test
	void resultadoExigeSessaoEValidaCamposERodada() throws Exception {
		mockMvc.perform(post("/experiencias/resultado").contentType(MediaType.APPLICATION_JSON)
				.content(body("na_mosca", 1200, 20000L)))
			.andExpect(status().isUnauthorized());

		var session = auth.authenticate("exp_invalid");
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("nao_existe", 1200, 20000L)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_DESCONHECIDA"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 50001, 20000L)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1200, 2999L)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_DURACAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1200, 20000L, 1, null)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ERROS_INVALIDOS"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1200, 20000L, 0, null)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_RODADA_INVALIDA"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1200, 20000L, 0, "rodada-inexistente")))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_RODADA_INVALIDA"));

		String ecoRun = iniciarRodada(session, "eco", 20_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1200, 20000L, 0, ecoRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_RODADA_INVALIDA"));
		var other = auth.authenticate("exp_other");
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", other.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("eco", 0, 20000L, 0, ecoRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_RODADA_INVALIDA"));
	}

	@Test
	void resultadoFelizRetornaRankingEBestScore() throws Exception {
		var session = auth.authenticate("exp_rank");
		TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
		jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());
		String runId = iniciarRodada(session, "na_mosca", 10_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1200, 10_000L, 0, runId)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("na_mosca"))
			.andExpect(jsonPath("$.score").value(1200))
			.andExpect(jsonPath("$.goal").value(1000))
			.andExpect(jsonPath("$.rewardMf").value(5000))
			.andExpect(jsonPath("$.status").value("GRANTED"))
			.andExpect(jsonPath("$.lostMf").value(0))
			.andExpect(jsonPath("$.bestScore").value(1200))
			.andExpect(jsonPath("$.rank").value(1));

		mockMvc.perform(get("/experiencias/ranking").param("game", "na_mosca"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("na_mosca"))
			.andExpect(jsonPath("$.entries[0].position").value(1))
			.andExpect(jsonPath("$.entries[0].score").value(1200))
			.andExpect(jsonPath("$.entries[0].username").isNotEmpty())
			.andExpect(jsonPath("$.entries[0].name").isNotEmpty());
		mockMvc.perform(get("/experiencias/ranking").param("game", "nao_existe"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_DESCONHECIDA"));

		// Retry idempotente da mesma rodada: mesmo resultado e sem pagar duas vezes.
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1200, 10_000L, 0, runId)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"))
			.andExpect(jsonPath("$.bestScore").value(1200))
			.andExpect(jsonPath("$.rank").value(1));
		Integer rewards = jdbc.queryForObject(
			"select count(*) from coin_entries where account_id = ? and kind = 'REWARD' and ref_id like ?",
			Integer.class, session.userId(), "experiencias:na_mosca:partida:" + session.userId() + ":%");
		assertThat(rewards).isEqualTo(1);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1300, 10_000L, 0, runId)))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_RODADA_JA_USADA"));

		// Placar maior de outra pessoa assume o topo; recorde menor não rebaixa o próprio.
		var second = auth.authenticate("exp_rank_2");
		TestDatabase.setCreatedAt(second.userId(), LocalDate.now().minusDays(30));
		submit(second, "na_mosca", 1500, 10_000, 0, iniciarRodada(second, "na_mosca", 10_000));
		String lowerRun = iniciarRodada(session, "na_mosca", 10_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1100, 10_000L, 0, lowerRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"))
			.andExpect(jsonPath("$.bestScore").value(1200))
			.andExpect(jsonPath("$.rank").value(2));
		mockMvc.perform(get("/experiencias/ranking").param("game", "na_mosca"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.entries[0].score").value(1500))
			.andExpect(jsonPath("$.entries[1].score").value(1200));

		// Duração que não bate com o relógio do servidor e placar rápido demais são recusados.
		String mismatchRun = iniciarRodada(session, "na_mosca", 5_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1200, 20_000L, 0, mismatchRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_DURACAO_INVALIDA"));
		String fastRun = iniciarRodada(session, "na_mosca", 10_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 50000, 10_000L, 0, fastRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
	}

	@Test
	void pagaUmaVezPorPartidaAceitaVariasPartidasNoMesmoDia() throws Exception {
		var session = auth.authenticate("exp_reward");
		TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
		jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());

		submit(session, "na_mosca", 1200, 10_000, 0, iniciarRodada(session, "na_mosca", 10_000));
		String secondRun = iniciarRodada(session, "na_mosca", 10_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1500, 10_000L, 0, secondRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"))
			.andExpect(jsonPath("$.bestScore").value(1500));

		Integer rewards = jdbc.queryForObject(
			"select count(*) from coin_entries where account_id = ? and kind = 'REWARD' and ref_id like ?",
			Integer.class, session.userId(), "experiencias:na_mosca:partida:" + session.userId() + ":%");
		assertThat(rewards).isEqualTo(2);
	}

	@Test
	void pagaEcoSeparadoDoNaMoscaNoMesmoDia() throws Exception {
		var session = auth.authenticate("exp_eco_reward");
		TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
		jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());

		submit(session, "na_mosca", 1200, 10_000, 0, iniciarRodada(session, "na_mosca", 10_000));
		submit(session, "eco", 600, 30_000, 0, iniciarRodada(session, "eco", 30_000));
		String ecoAgain = iniciarRodada(session, "eco", 30_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("eco", 1000, 30_000L, 0, ecoAgain)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"));
		String ecoBelow = iniciarRodada(session, "eco", 20_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("eco", 100, 20_000L, 0, ecoBelow)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"));

		Integer eco = jdbc.queryForObject(
			"select count(*) from coin_entries where account_id = ? and kind = 'REWARD' and ref_id like ?",
			Integer.class, session.userId(), "experiencias:eco:partida:" + session.userId() + ":%");
		Integer mosca = jdbc.queryForObject(
			"select count(*) from coin_entries where account_id = ? and kind = 'REWARD' and ref_id like ?",
			Integer.class, session.userId(), "experiencias:na_mosca:partida:" + session.userId() + ":%");
		// Eco jogou duas partidas vencedoras (600 e 1000) e uma abaixo da meta; Na Mosca uma.
		assertThat(eco).isEqualTo(2);
		assertThat(mosca).isEqualTo(1);
	}

	@Test
	void ecoDevolveAoCofrePorErroComSaldoEPreservaIdempotenciaDaRodada() throws Exception {
		var session = auth.authenticate("exp_eco_loss");
		TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
		jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());
		jdbc.update("delete from coin_entries where account_id = ?", session.userId());
		coins.reward(session.userId(), CoinService.FAIS(10), "teste-credito:" + session.userId(), "Credito de teste");
		long before = coins.walletSnapshot(session.userId(), "exp_eco_loss", 10).balance();
		assertThat(before).isEqualTo(CoinService.FAIS(10));

		String runId = iniciarRodada(session, "eco", 30_000);
		String payload = body("eco", 0, 30_000L, 2, runId);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.rewardMf").value(5000))
			.andExpect(jsonPath("$.lostMf").value(4000))
			.andExpect(jsonPath("$.lossWaived").value(false))
			.andExpect(jsonPath("$.bestScore").value(0));
		long afterFirst = coins.walletSnapshot(session.userId(), "exp_eco_loss", 10).balance();
		assertThat(afterFirst).isEqualTo(before - 4000);

		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(4000));
		assertThat(coins.walletSnapshot(session.userId(), "exp_eco_loss", 10).balance()).isEqualTo(afterFirst);

		String secondRun = iniciarRodada(session, "eco", 20_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("eco", 0, 20_000L, 1, secondRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000));
		assertThat(coins.walletSnapshot(session.userId(), "exp_eco_loss", 10).balance())
			.isEqualTo(afterFirst - 2000);

		Integer losses = jdbc.queryForObject(
			"select count(*) from coin_entries where account_id = ? and kind = 'GAME_LOSS'", Integer.class,
			session.userId());
		Integer treasury = jdbc.queryForObject(
			"select count(*) from coin_entries where account_id = 'coin_tesouraria' and ref_id like ?",
			Integer.class, "perda-jogo-tesouraria:experiencias:eco:perda:" + session.userId() + ":%");
		assertThat(losses).isEqualTo(2);
		assertThat(treasury).isEqualTo(2);
	}

	@Test
	void ecoLimitaPerdaAoSaldoEDepoisZera() throws Exception {
		var session = auth.authenticate("exp_eco_nobalance");
		String runId = iniciarRodada(session, "eco", 20_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("eco", 0, 20_000L, 3, runId)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(0));
		assertThat(coins.walletSnapshot(session.userId(), "exp_eco_nobalance", 10).balance()).isZero();
	}

	@Test
	void ecoRecusaPlacarEPercursoImplausiveis() throws Exception {
		var session = auth.authenticate("exp_eco_plausivel");
		String runId = iniciarRodada(session, "eco", 30_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("eco", 250, 30_000L, 0, runId)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
		String fastRun = iniciarRodada(session, "eco", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("eco", 600, 3_000L, 0, fastRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
	}

	@Test
	void empilhaAceitaPlacarNoRitmoERecusaSaltoGrande() throws Exception {
		var session = auth.authenticate("exp_empilha");
		String okRun = iniciarRodada(session, "empilha", 5_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("empilha", 900, 5_000L, 1, okRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("empilha"))
			.andExpect(jsonPath("$.goal").value(800))
			.andExpect(jsonPath("$.lostMf").value(0));
		String fastRun = iniciarRodada(session, "empilha", 2_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("empilha", 20000, 2_000L, 0, fastRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
	}

	@Test
	void ritmoAceitaPlacarNoRitmoERecusaSaltoGrande() throws Exception {
		var session = auth.authenticate("exp_ritmo");
		String okRun = iniciarRodada(session, "ritmo", 10_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("ritmo", 900, 10_000L, 1, okRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("ritmo"))
			.andExpect(jsonPath("$.goal").value(800));
		String fastRun = iniciarRodada(session, "ritmo", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("ritmo", 10000, 3_000L, 0, fastRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
	}

	@Test
	void anzolPagaAceitaRitmoDePlacarECobraPerdaIdempotente() throws Exception {
		var session = auth.authenticate("exp_anzol");
		TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
		jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());
		jdbc.update("delete from coin_entries where account_id = ?", session.userId());
		coins.reward(session.userId(), CoinService.FAIS(10), "teste-credito:" + session.userId(), "Credito de teste");
		long before = coins.walletSnapshot(session.userId(), "exp_anzol", 10).balance();

		String runId = iniciarRodada(session, "anzol", 10_000);
		String payload = body("anzol", 500, 10_000L, 2, runId);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("anzol"))
			.andExpect(jsonPath("$.goal").value(800))
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000))
			.andExpect(jsonPath("$.lossWaived").value(false))
			.andExpect(jsonPath("$.bestScore").value(500));
		long afterFirst = coins.walletSnapshot(session.userId(), "exp_anzol", 10).balance();
		assertThat(afterFirst).isEqualTo(before - 2000);

		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000));
		assertThat(coins.walletSnapshot(session.userId(), "exp_anzol", 10).balance()).isEqualTo(afterFirst);

		String winRun = iniciarRodada(session, "anzol", 10_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("anzol", 900, 10_000L, 0, winRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"))
			.andExpect(jsonPath("$.lostMf").value(0))
			.andExpect(jsonPath("$.bestScore").value(900));
		assertThat(coins.walletSnapshot(session.userId(), "exp_anzol", 10).balance())
			.isEqualTo(afterFirst + 5000);

		String fastRun = iniciarRodada(session, "anzol", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("anzol", 10000, 3_000L, 0, fastRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("anzol", 900, 10_000L, 4, runId)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ERROS_INVALIDOS"));
	}

	@Test
	void desviaPagaAceitaRitmoDePlacarECobraPerdaIdempotente() throws Exception {
		var session = auth.authenticate("exp_desvia");
		TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
		jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());
		jdbc.update("delete from coin_entries where account_id = ?", session.userId());
		coins.reward(session.userId(), CoinService.FAIS(10), "teste-credito:" + session.userId(), "Credito de teste");
		long before = coins.walletSnapshot(session.userId(), "exp_desvia", 10).balance();

		String runId = iniciarRodada(session, "desvia", 10_000);
		String payload = body("desvia", 500, 10_000L, 2, runId);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("desvia"))
			.andExpect(jsonPath("$.goal").value(800))
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000))
			.andExpect(jsonPath("$.lossWaived").value(false))
			.andExpect(jsonPath("$.bestScore").value(500));
		long afterFirst = coins.walletSnapshot(session.userId(), "exp_desvia", 10).balance();
		assertThat(afterFirst).isEqualTo(before - 2000);

		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000));
		assertThat(coins.walletSnapshot(session.userId(), "exp_desvia", 10).balance()).isEqualTo(afterFirst);

		String fastRun = iniciarRodada(session, "desvia", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("desvia", 1500, 3_000L, 0, fastRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
		String edgeRun = iniciarRodada(session, "desvia", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("desvia", 900, 3_000L, 1, edgeRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"))
			.andExpect(jsonPath("$.lostMf").value(0))
			.andExpect(jsonPath("$.lossWaived").value(true));
		assertThat(coins.walletSnapshot(session.userId(), "exp_desvia", 10).balance())
			.isEqualTo(afterFirst + 5000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("desvia", 900, 10_000L, 4, runId)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ERROS_INVALIDOS"));
	}

	@Test
	void labirintoPagaAceitaRitmoDePlacarECobraPerdaIdempotente() throws Exception {
		var session = auth.authenticate("exp_labirinto");
		TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
		jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());
		jdbc.update("delete from coin_entries where account_id = ?", session.userId());
		coins.reward(session.userId(), CoinService.FAIS(10), "teste-credito:" + session.userId(), "Credito de teste");
		long before = coins.walletSnapshot(session.userId(), "exp_labirinto", 10).balance();

		String runId = iniciarRodada(session, "labirinto", 10_000);
		String payload = body("labirinto", 700, 10_000L, 2, runId);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("labirinto"))
			.andExpect(jsonPath("$.goal").value(800))
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000))
			.andExpect(jsonPath("$.lossWaived").value(false))
			.andExpect(jsonPath("$.bestScore").value(700));
		long afterFirst = coins.walletSnapshot(session.userId(), "exp_labirinto", 10).balance();
		assertThat(afterFirst).isEqualTo(before - 2000);

		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000));
		assertThat(coins.walletSnapshot(session.userId(), "exp_labirinto", 10).balance()).isEqualTo(afterFirst);

		String fastRun = iniciarRodada(session, "labirinto", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("labirinto", 5000, 3_000L, 0, fastRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
		String edgeRun = iniciarRodada(session, "labirinto", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("labirinto", 900, 3_000L, 1, edgeRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"))
			.andExpect(jsonPath("$.lostMf").value(0))
			.andExpect(jsonPath("$.lossWaived").value(true));
		assertThat(coins.walletSnapshot(session.userId(), "exp_labirinto", 10).balance())
			.isEqualTo(afterFirst + 5000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("labirinto", 900, 10_000L, 4, runId)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ERROS_INVALIDOS"));
	}

	@Test
	void circuitoPagaAceitaRitmoDePlacarECobraPerdaIdempotente() throws Exception {
		var session = auth.authenticate("exp_circuito");
		TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
		jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());
		jdbc.update("delete from coin_entries where account_id = ?", session.userId());
		coins.reward(session.userId(), CoinService.FAIS(10), "teste-credito:" + session.userId(), "Credito de teste");
		long before = coins.walletSnapshot(session.userId(), "exp_circuito", 10).balance();

		String runId = iniciarRodada(session, "circuito", 10_000);
		String payload = body("circuito", 600, 10_000L, 2, runId);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("circuito"))
			.andExpect(jsonPath("$.goal").value(800))
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000))
			.andExpect(jsonPath("$.lossWaived").value(false))
			.andExpect(jsonPath("$.bestScore").value(600));
		long afterFirst = coins.walletSnapshot(session.userId(), "exp_circuito", 10).balance();
		assertThat(afterFirst).isEqualTo(before - 2000);

		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000));
		assertThat(coins.walletSnapshot(session.userId(), "exp_circuito", 10).balance()).isEqualTo(afterFirst);

		String fastRun = iniciarRodada(session, "circuito", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("circuito", 5000, 3_000L, 0, fastRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
		String edgeRun = iniciarRodada(session, "circuito", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("circuito", 900, 3_000L, 1, edgeRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"))
			.andExpect(jsonPath("$.lostMf").value(0))
			.andExpect(jsonPath("$.lossWaived").value(true));
		assertThat(coins.walletSnapshot(session.userId(), "exp_circuito", 10).balance())
			.isEqualTo(afterFirst + 5000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("circuito", 900, 10_000L, 4, runId)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ERROS_INVALIDOS"));
	}

	@Test
	void cestaPagaAceitaRitmoDePlacarECobraPerdaIdempotente() throws Exception {
		var session = auth.authenticate("exp_cesta");
		TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
		jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());
		jdbc.update("delete from coin_entries where account_id = ?", session.userId());
		coins.reward(session.userId(), CoinService.FAIS(10), "teste-credito:" + session.userId(), "Credito de teste");
		long before = coins.walletSnapshot(session.userId(), "exp_cesta", 10).balance();

		String runId = iniciarRodada(session, "cesta", 10_000);
		String payload = body("cesta", 700, 10_000L, 2, runId);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("cesta"))
			.andExpect(jsonPath("$.goal").value(800))
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000))
			.andExpect(jsonPath("$.lossWaived").value(false))
			.andExpect(jsonPath("$.bestScore").value(700));
		long afterFirst = coins.walletSnapshot(session.userId(), "exp_cesta", 10).balance();
		assertThat(afterFirst).isEqualTo(before - 2000);

		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000));
		assertThat(coins.walletSnapshot(session.userId(), "exp_cesta", 10).balance()).isEqualTo(afterFirst);

		String fastRun = iniciarRodada(session, "cesta", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("cesta", 5000, 3_000L, 0, fastRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
		String edgeRun = iniciarRodada(session, "cesta", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("cesta", 900, 3_000L, 1, edgeRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"))
			.andExpect(jsonPath("$.lostMf").value(0))
			.andExpect(jsonPath("$.lossWaived").value(true));
		assertThat(coins.walletSnapshot(session.userId(), "exp_cesta", 10).balance())
			.isEqualTo(afterFirst + 5000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("cesta", 900, 10_000L, 4, runId)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ERROS_INVALIDOS"));
	}

	@Test
	void pulaPagaAceitaRitmoDePlacarECobraPerdaIdempotente() throws Exception {
		var session = auth.authenticate("exp_pula");
		TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
		jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());
		jdbc.update("delete from coin_entries where account_id = ?", session.userId());
		coins.reward(session.userId(), CoinService.FAIS(10), "teste-credito:" + session.userId(), "Credito de teste");
		long before = coins.walletSnapshot(session.userId(), "exp_pula", 10).balance();

		String runId = iniciarRodada(session, "pula", 10_000);
		String payload = body("pula", 700, 10_000L, 2, runId);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("pula"))
			.andExpect(jsonPath("$.goal").value(800))
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000))
			.andExpect(jsonPath("$.lossWaived").value(false))
			.andExpect(jsonPath("$.bestScore").value(700));
		long afterFirst = coins.walletSnapshot(session.userId(), "exp_pula", 10).balance();
		assertThat(afterFirst).isEqualTo(before - 2000);

		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000));
		assertThat(coins.walletSnapshot(session.userId(), "exp_pula", 10).balance()).isEqualTo(afterFirst);

		String fastRun = iniciarRodada(session, "pula", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("pula", 5000, 3_000L, 0, fastRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
		String edgeRun = iniciarRodada(session, "pula", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("pula", 900, 3_000L, 1, edgeRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"))
			.andExpect(jsonPath("$.lostMf").value(0))
			.andExpect(jsonPath("$.lossWaived").value(true));
		assertThat(coins.walletSnapshot(session.userId(), "exp_pula", 10).balance())
			.isEqualTo(afterFirst + 5000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("pula", 900, 10_000L, 4, runId)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ERROS_INVALIDOS"));
	}

	@Test
	void balancaPagaAceitaRitmoDePlacarECobraPerdaIdempotente() throws Exception {
		var session = auth.authenticate("exp_balanca");
		TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
		jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());
		jdbc.update("delete from coin_entries where account_id = ?", session.userId());
		coins.reward(session.userId(), CoinService.FAIS(10), "teste-credito:" + session.userId(), "Credito de teste");
		long before = coins.walletSnapshot(session.userId(), "exp_balanca", 10).balance();

		String runId = iniciarRodada(session, "balanca", 10_000);
		String payload = body("balanca", 700, 10_000L, 2, runId);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("balanca"))
			.andExpect(jsonPath("$.goal").value(800))
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000))
			.andExpect(jsonPath("$.lossWaived").value(false))
			.andExpect(jsonPath("$.bestScore").value(700));
		long afterFirst = coins.walletSnapshot(session.userId(), "exp_balanca", 10).balance();
		assertThat(afterFirst).isEqualTo(before - 2000);

		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000));
		assertThat(coins.walletSnapshot(session.userId(), "exp_balanca", 10).balance()).isEqualTo(afterFirst);

		String fastRun = iniciarRodada(session, "balanca", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("balanca", 5000, 3_000L, 0, fastRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
		String edgeRun = iniciarRodada(session, "balanca", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("balanca", 900, 3_000L, 1, edgeRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"))
			.andExpect(jsonPath("$.lostMf").value(0))
			.andExpect(jsonPath("$.lossWaived").value(true));
		assertThat(coins.walletSnapshot(session.userId(), "exp_balanca", 10).balance())
			.isEqualTo(afterFirst + 5000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("balanca", 900, 10_000L, 4, runId)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ERROS_INVALIDOS"));
	}

	@Test
	void tracoPagaAceitaRitmoDePlacarECobraPerdaIdempotente() throws Exception {
		var session = auth.authenticate("exp_traco");
		TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
		jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());
		jdbc.update("delete from coin_entries where account_id = ?", session.userId());
		coins.reward(session.userId(), CoinService.FAIS(10), "teste-credito:" + session.userId(), "Credito de teste");
		long before = coins.walletSnapshot(session.userId(), "exp_traco", 10).balance();

		String runId = iniciarRodada(session, "traco", 10_000);
		String payload = body("traco", 600, 10_000L, 2, runId);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("traco"))
			.andExpect(jsonPath("$.goal").value(800))
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000))
			.andExpect(jsonPath("$.lossWaived").value(false))
			.andExpect(jsonPath("$.bestScore").value(600));
		long afterFirst = coins.walletSnapshot(session.userId(), "exp_traco", 10).balance();
		assertThat(afterFirst).isEqualTo(before - 2000);

		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000));
		assertThat(coins.walletSnapshot(session.userId(), "exp_traco", 10).balance()).isEqualTo(afterFirst);

		String fastRun = iniciarRodada(session, "traco", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("traco", 5000, 3_000L, 0, fastRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
		String edgeRun = iniciarRodada(session, "traco", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("traco", 800, 3_000L, 1, edgeRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"))
			.andExpect(jsonPath("$.lostMf").value(0))
			.andExpect(jsonPath("$.lossWaived").value(true));
		assertThat(coins.walletSnapshot(session.userId(), "exp_traco", 10).balance())
			.isEqualTo(afterFirst + 5000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("traco", 800, 10_000L, 4, runId)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ERROS_INVALIDOS"));
	}

	@Test
	void quebraCabecaPagaAceitaRitmoDePlacarECobraPerdaIdempotente() throws Exception {
		var session = auth.authenticate("exp_quebra");
		TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
		jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());
		jdbc.update("delete from coin_entries where account_id = ?", session.userId());
		coins.reward(session.userId(), CoinService.FAIS(10), "teste-credito:" + session.userId(), "Credito de teste");
		long before = coins.walletSnapshot(session.userId(), "exp_quebra", 10).balance();

		String runId = iniciarRodada(session, "quebra_cabeca", 10_000);
		String payload = body("quebra_cabeca", 600, 10_000L, 2, runId);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("quebra_cabeca"))
			.andExpect(jsonPath("$.goal").value(800))
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000))
			.andExpect(jsonPath("$.lossWaived").value(false))
			.andExpect(jsonPath("$.bestScore").value(600));
		long afterFirst = coins.walletSnapshot(session.userId(), "exp_quebra", 10).balance();
		assertThat(afterFirst).isEqualTo(before - 2000);

		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000));
		assertThat(coins.walletSnapshot(session.userId(), "exp_quebra", 10).balance()).isEqualTo(afterFirst);

		String fastRun = iniciarRodada(session, "quebra_cabeca", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("quebra_cabeca", 5000, 3_000L, 0, fastRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
		String shapeRun = iniciarRodada(session, "quebra_cabeca", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("quebra_cabeca", 850, 3_000L, 0, shapeRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
		String edgeRun = iniciarRodada(session, "quebra_cabeca", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("quebra_cabeca", 800, 3_000L, 1, edgeRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"))
			.andExpect(jsonPath("$.lostMf").value(0))
			.andExpect(jsonPath("$.lossWaived").value(true));
		assertThat(coins.walletSnapshot(session.userId(), "exp_quebra", 10).balance())
			.isEqualTo(afterFirst + 5000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("quebra_cabeca", 800, 10_000L, 4, runId)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ERROS_INVALIDOS"));
	}

	@Test
	void paresAceitaPlacarNoRitmoERecusaSaltoGrande() throws Exception {
		var session = auth.authenticate("exp_pares");
		String okRun = iniciarRodada(session, "pares", 10_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("pares", 900, 10_000L, 1, okRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("pares"))
			.andExpect(jsonPath("$.goal").value(600));
		String fastRun = iniciarRodada(session, "pares", 1_500);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("pares", 5000, 1_500L, 0, fastRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
	}

	@Test
	void gatosPagaAceitaRitmoDePlacarECobraPerdaIdempotente() throws Exception {
		var session = auth.authenticate("exp_gatos");
		TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
		jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());
		jdbc.update("delete from coin_entries where account_id = ?", session.userId());
		coins.reward(session.userId(), CoinService.FAIS(10), "teste-credito:" + session.userId(), "Credito de teste");
		long before = coins.walletSnapshot(session.userId(), "exp_gatos", 10).balance();

		String runId = iniciarRodada(session, "gatos", 10_000);
		String payload = body("gatos", 500, 10_000L, 2, runId);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("gatos"))
			.andExpect(jsonPath("$.goal").value(600))
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000))
			.andExpect(jsonPath("$.lossWaived").value(false))
			.andExpect(jsonPath("$.bestScore").value(500));
		long afterFirst = coins.walletSnapshot(session.userId(), "exp_gatos", 10).balance();
		assertThat(afterFirst).isEqualTo(before - 2000);

		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(2000));
		assertThat(coins.walletSnapshot(session.userId(), "exp_gatos", 10).balance()).isEqualTo(afterFirst);

		String edgeRun = iniciarRodada(session, "gatos", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("gatos", 800, 3_000L, 1, edgeRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"))
			.andExpect(jsonPath("$.lostMf").value(0))
			.andExpect(jsonPath("$.lossWaived").value(true));
		assertThat(coins.walletSnapshot(session.userId(), "exp_gatos", 10).balance())
			.isEqualTo(afterFirst + 5000);
		String fastRun = iniciarRodada(session, "gatos", 3_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("gatos", 5000, 3_000L, 0, fastRun)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("gatos", 900, 10_000L, 4, runId)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ERROS_INVALIDOS"));
	}

	@Test
	void perdoaPerdaAoBaterMetaOuRecordeEPagaBonusPorRecordeDeOutroJogador() throws Exception {
		var playerA = auth.authenticate("exp_comp_a");
		var playerB = auth.authenticate("exp_comp_b");
		for (var session : new TestAuthHelper.AuthSession[] { playerA, playerB }) {
			TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
			jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());
			jdbc.update("delete from coin_entries where account_id = ?", session.userId());
			coins.reward(session.userId(), CoinService.FAIS(10), "teste-credito:" + session.userId(),
				"Credito de teste");
		}
		long initialA = coins.walletSnapshot(playerA.userId(), "exp_comp_a", 10).balance();
		assertThat(initialA).isEqualTo(CoinService.FAIS(10));

		// B estabelece o recorde global de Gatos (500, ainda abaixo da meta de 600).
		submit(playerB, "gatos", 500, 10_000, 0, iniciarRodada(playerB, "gatos", 10_000));

		// A: primeira partida abaixo da meta e sem recorde -> perde 3 faíscas (3 fugas).
		String run1 = iniciarRodada(playerA, "gatos", 10_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", playerA.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("gatos", 300, 10_000L, 3, run1)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(3000))
			.andExpect(jsonPath("$.lossWaived").value(false))
			.andExpect(jsonPath("$.recordBonusMf").value(0));
		long balanceA = coins.walletSnapshot(playerA.userId(), "exp_comp_a", 10).balance();
		assertThat(balanceA).isEqualTo(initialA - 3000);

		// A: segunda partida supera o próprio recorde (400 > 300) mesmo abaixo da meta -> perda perdoada.
		String run2 = iniciarRodada(playerA, "gatos", 10_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", playerA.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("gatos", 400, 10_000L, 3, run2)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(0))
			.andExpect(jsonPath("$.lossWaived").value(true))
			.andExpect(jsonPath("$.recordBonusMf").value(0))
			.andExpect(jsonPath("$.bestScore").value(400));
		assertThat(coins.walletSnapshot(playerA.userId(), "exp_comp_a", 10).balance()).isEqualTo(balanceA);

		// A: terceira partida bate a meta e o recorde global que era de B (700 > 500) -> sem perda,
		// prêmio de 5 faíscas + bônus de recorde de 10 faíscas.
		String run3 = iniciarRodada(playerA, "gatos", 10_000);
		String payload3 = body("gatos", 700, 10_000L, 3, run3);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", playerA.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload3))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"))
			.andExpect(jsonPath("$.lostMf").value(0))
			.andExpect(jsonPath("$.lossWaived").value(true))
			.andExpect(jsonPath("$.recordBonusMf").value(10000))
			.andExpect(jsonPath("$.bestScore").value(700));
		balanceA = coins.walletSnapshot(playerA.userId(), "exp_comp_a", 10).balance();
		assertThat(balanceA).isEqualTo(initialA - 3000 + 5000 + 10000);

		// Retry idempotente devolve o mesmo bônus sem pagar de novo.
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", playerA.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload3))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.lostMf").value(0))
			.andExpect(jsonPath("$.lossWaived").value(true))
			.andExpect(jsonPath("$.recordBonusMf").value(10000));
		assertThat(coins.walletSnapshot(playerA.userId(), "exp_comp_a", 10).balance()).isEqualTo(balanceA);
		Integer bonusEntries = jdbc.queryForObject(
			"select count(*) from coin_entries where account_id = ? and ref_id = ?", Integer.class,
			playerA.userId(), "experiencias:gatos:recorde:" + playerA.userId() + ":" + run3);
		assertThat(bonusEntries).isEqualTo(1);

		// A: quarta partida supera o próprio recorde global (800 > 700): perda perdoada, prêmio
		// normal, mas sem bônus de recorde (o recorde já é de A).
		String run4 = iniciarRodada(playerA, "gatos", 10_000);
		String payload4 = body("gatos", 800, 10_000L, 3, run4);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", playerA.token())
				.contentType(MediaType.APPLICATION_JSON).content(payload4))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"))
			.andExpect(jsonPath("$.lostMf").value(0))
			.andExpect(jsonPath("$.lossWaived").value(true))
			.andExpect(jsonPath("$.recordBonusMf").value(0))
			.andExpect(jsonPath("$.bestScore").value(800));
		assertThat(coins.walletSnapshot(playerA.userId(), "exp_comp_a", 10).balance())
			.isEqualTo(balanceA + 5000);
		Integer ownBonusEntries = jdbc.queryForObject(
			"select count(*) from coin_entries where account_id = ? and ref_id = ?", Integer.class,
			playerA.userId(), "experiencias:gatos:recorde:" + playerA.userId() + ":" + run4);
		assertThat(ownBonusEntries).isZero();

		// Conta nova (não estabelecida) que bate o recorde global não recebe bônus nem prêmio.
		var newbie = auth.authenticate("exp_comp_new");
		String newbieRun = iniciarRodada(newbie, "gatos", 10_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", newbie.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("gatos", 900, 10_000L, 0, newbieRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("INELIGIBLE"))
			.andExpect(jsonPath("$.recordBonusMf").value(0));
		Integer newbieBonus = jdbc.queryForObject(
			"select count(*) from coin_entries where account_id = ? and ref_id = ?", Integer.class,
			newbie.userId(), "experiencias:gatos:recorde:" + newbie.userId() + ":" + newbieRun);
		assertThat(newbieBonus).isZero();
	}

	@Test
	void recusaErrosOuRodadaInvalidos() throws Exception {
		var session = auth.authenticate("exp_eco_validation");
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("eco", 600, 30_000L, 4, "eco-run-0004")))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ERROS_INVALIDOS"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("eco", 600, 30_000L, 1, null)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_RODADA_INVALIDA"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1200, 20_000L, 1, "mosca-run-1")))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ERROS_INVALIDOS"));
	}

	@Test
	void naoPagaAbaixoDaMetaNemParaContaNova() throws Exception {
		var below = auth.authenticate("exp_below");
		TestDatabase.setCreatedAt(below.userId(), LocalDate.now().minusDays(30));
		String belowRun = iniciarRodada(below, "na_mosca", 10_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", below.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 999, 10_000L, 0, belowRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"));

		var newbie = auth.authenticate("exp_newbie");
		String newbieRun = iniciarRodada(newbie, "na_mosca", 10_000);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", newbie.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1500, 10_000L, 0, newbieRun)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("INELIGIBLE"));
	}
	private void registrarDia(String userId, String game, LocalDate day, int score) {
		Instant at = day.atTime(12, 0).atZone(ZoneId.of("America/Sao_Paulo")).toInstant();
		jdbc.update("""
			insert into experiencia_runs (id, user_id, game, seed, started_at, submitted_at, status, score,
				duration_ms, mistakes, lost_mf)
			values (?, ?, ?, 1, ?, ?, 'SUBMITTED', ?, 10000, 0, 0)
			""", UUID.randomUUID().toString(), userId, game, Timestamp.from(at.minusSeconds(30)),
			Timestamp.from(at), score);
	}

	@Test
	void perfilExigeSessaoECalculaSequenciaDiaria() throws Exception {
		mockMvc.perform(get("/experiencias/perfil")).andExpect(status().isUnauthorized());
		var session = auth.authenticate("exp_streak");
		LocalDate today = LocalDate.now(ZoneId.of("America/Sao_Paulo"));

		mockMvc.perform(get("/experiencias/perfil").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.streakDays").value(0))
			.andExpect(jsonPath("$.longestStreak").value(0))
			.andExpect(jsonPath("$.playedToday").value(false))
			.andExpect(jsonPath("$.games[0].id").value("na_mosca"))
			.andExpect(jsonPath("$.games[0].bestScore").value(0))
			.andExpect(jsonPath("$.games[0].rank").value(0))
			.andExpect(jsonPath("$.games[1].id").value("eco"));

		registrarDia(session.userId(), "na_mosca", today.minusDays(1), 1200);
		registrarDia(session.userId(), "eco", today.minusDays(2), 600);
		mockMvc.perform(get("/experiencias/perfil").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.streakDays").value(2))
			.andExpect(jsonPath("$.longestStreak").value(2))
			.andExpect(jsonPath("$.playedToday").value(false));

		registrarDia(session.userId(), "na_mosca", today, 1400);
		jdbc.update("""
			insert into experiencia_scores (user_id, game, best_score, achieved_at, updated_at)
			values (?, 'na_mosca', 1400, ?, ?)
			""", session.userId(), Timestamp.from(Instant.now()), Timestamp.from(Instant.now()));
		var other = auth.authenticate("exp_streak_other");
		jdbc.update("""
			insert into experiencia_scores (user_id, game, best_score, achieved_at, updated_at)
			values (?, 'na_mosca', 2000, ?, ?)
			""", other.userId(), Timestamp.from(Instant.now()), Timestamp.from(Instant.now()));
		mockMvc.perform(get("/experiencias/perfil").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.streakDays").value(3))
			.andExpect(jsonPath("$.longestStreak").value(3))
			.andExpect(jsonPath("$.playedToday").value(true))
			.andExpect(jsonPath("$.games[0].bestScore").value(1400))
			.andExpect(jsonPath("$.games[0].rank").value(2));
	}
	@Test
	void conquistasSaoAvaliadasNoResultadoComEndpointAutenticadoEIdempotente() throws Exception {
		var session = auth.authenticate("exp_conquistas");
		mockMvc.perform(get("/experiencias/conquistas")).andExpect(status().isUnauthorized());
		mockMvc.perform(get("/experiencias/conquistas").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.unlocked").value(0))
			.andExpect(jsonPath("$.total").value(5))
			.andExpect(jsonPath("$.items.length()").value(5))
			.andExpect(jsonPath("$.items[0].code").value("PRIMEIRA_PARTIDA"))
			.andExpect(jsonPath("$.items[0].unlocked").value(false))
			.andExpect(jsonPath("$.items[4].code").value("DEZ_PARTIDAS"));

		String firstRun = iniciarRodada(session, "na_mosca", 10_000);
		String firstPayload = body("na_mosca", 100, 10_000L, 0, firstRun);
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(firstPayload))
			.andExpect(status().isOk());
		mockMvc.perform(get("/experiencias/conquistas").header("X-Session-Token", session.token()))
			.andExpect(jsonPath("$.unlocked").value(1))
			.andExpect(jsonPath("$.items[0].unlocked").value(true))
			.andExpect(jsonPath("$.items[0].achievedAt").isNumber())
			.andExpect(jsonPath("$.items[1].unlocked").value(false));

		submit(session, "eco", 600, 30_000, 0, iniciarRodada(session, "eco", 30_000));
		submit(session, "pares", 600, 10_000, 0, iniciarRodada(session, "pares", 10_000));
		submit(session, "empilha", 800, 10_000, 0, iniciarRodada(session, "empilha", 10_000));
		submit(session, "gatos", 0, 5_000, 0, iniciarRodada(session, "gatos", 5_000));
		for (int index = 0; index < 5; index++) {
			submit(session, "na_mosca", 100, 10_000, 0, iniciarRodada(session, "na_mosca", 10_000));
		}

		mockMvc.perform(get("/experiencias/conquistas").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.unlocked").value(5))
			.andExpect(jsonPath("$.total").value(5))
			.andExpect(jsonPath("$.items[0].unlocked").value(true))
			.andExpect(jsonPath("$.items[1].unlocked").value(true))
			.andExpect(jsonPath("$.items[2].unlocked").value(true))
			.andExpect(jsonPath("$.items[3].unlocked").value(true))
			.andExpect(jsonPath("$.items[4].unlocked").value(true));
		Integer rows = jdbc.queryForObject(
			"select count(*) from experiencia_achievements where user_id = ?", Integer.class, session.userId());
		assertThat(rows).isEqualTo(5);

		// Retry do mesmo resultado não duplica conquistas nem linhas.
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(firstPayload))
			.andExpect(status().isOk());
		Integer rowsAfterRetry = jdbc.queryForObject(
			"select count(*) from experiencia_achievements where user_id = ?", Integer.class, session.userId());
		assertThat(rowsAfterRetry).isEqualTo(5);

		var other = auth.authenticate("exp_conquistas_outra");
		mockMvc.perform(get("/experiencias/conquistas").header("X-Session-Token", other.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.unlocked").value(0))
			.andExpect(jsonPath("$.items[0].unlocked").value(false));
	}

}
