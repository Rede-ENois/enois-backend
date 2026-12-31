package com.socialcoisa.rede.games.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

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
	}

	private String body(String game, Integer score, Long durationMs) throws Exception {
		Map<String, Object> payload = new java.util.HashMap<>();
		payload.put("game", game);
		payload.put("score", score);
		payload.put("durationMs", durationMs);
		return objectMapper.writeValueAsString(payload);
	}

	@Test
	void regrasExpoemNaMoscaComMetaETeto() throws Exception {
		mockMvc.perform(get("/experiencias/regras"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.games[0].id").value("na_mosca"))
			.andExpect(jsonPath("$.games[0].goal").value(1000))
			.andExpect(jsonPath("$.games[0].rewardMf").isNumber())
			.andExpect(jsonPath("$.games[0].minDurationMs").value(3000))
			.andExpect(jsonPath("$.games[0].maxScore").value(50000))
			.andExpect(jsonPath("$.games[0].rewardMf").value(5000))
			.andExpect(jsonPath("$.games[0].lossPerMistakeMf").value(0))
			.andExpect(jsonPath("$.games[1].id").value("eco"))
			.andExpect(jsonPath("$.games[1].goal").value(600))
			.andExpect(jsonPath("$.games[1].rewardMf").isNumber())
			.andExpect(jsonPath("$.games[1].minDurationMs").value(2000))
			.andExpect(jsonPath("$.games[1].maxScore").value(10000))
			.andExpect(jsonPath("$.games[1].rewardMf").value(5000))
			.andExpect(jsonPath("$.games[1].lossPerMistakeMf").value(2000));
	}

	@Test
	void resultadoDoEcoValidaFaixaEDuracaoProprias() throws Exception {
		var session = auth.authenticate("exp_eco_invalid");
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("eco", 10001, 30000L)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("eco", 600, 1999L)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_DURACAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("eco", 600, 30000L)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("eco"))
			.andExpect(jsonPath("$.score").value(600))
			.andExpect(jsonPath("$.goal").value(600))
			.andExpect(jsonPath("$.rewardMf").isNumber());
	}

	@Test
	void resultadoExigeSessaoEValidaJogoPontuacaoEDuracao() throws Exception {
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
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1200, 20000L)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("na_mosca"))
			.andExpect(jsonPath("$.lostMf").value(0))
			.andExpect(jsonPath("$.score").value(1200))
			.andExpect(jsonPath("$.goal").value(1000))
			.andExpect(jsonPath("$.rewardMf").isNumber());
	}

	@Test
	void pagaUmaVezPorJogoAoDiaEPoeReferenciaNoLedger() throws Exception {
		var session = auth.authenticate("exp_reward");
		TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
		jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());

		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1200, 20000L)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"));

		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1500, 20000L)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("ALREADY_CLAIMED"));

		Integer grants = jdbc.queryForObject(
			"select count(*) from coin_entries where account_id = ? and kind = 'REWARD' and ref_id like ?",
			Integer.class, session.userId(), "experiencias:na_mosca:%:" + session.userId());
		assertThat(grants).isEqualTo(1);
	}

	@Test
	void pagaEcoSeparadoDoNaMoscaNoMesmoDia() throws Exception {
		var session = auth.authenticate("exp_eco_reward");
		TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
		jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());

		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1200, 20000L)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("eco", 600, 30000L)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("eco", 900, 30000L)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("ALREADY_CLAIMED"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("eco", 599, 30000L)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"));

		Integer eco = jdbc.queryForObject(
			"select count(*) from coin_entries where account_id = ? and kind = 'REWARD' and ref_id like ?",
			Integer.class, session.userId(), "experiencias:eco:%:" + session.userId());
		Integer mosca = jdbc.queryForObject(
			"select count(*) from coin_entries where account_id = ? and kind = 'REWARD' and ref_id like ?",
			Integer.class, session.userId(), "experiencias:na_mosca:%:" + session.userId());
		assertThat(eco).isEqualTo(1);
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

		String body = objectMapper.writeValueAsString(Map.of("game", "eco", "score", 600, "durationMs", 30000L,
			"mistakes", 2, "runId", "eco-run-0001"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("GRANTED"))
			.andExpect(jsonPath("$.rewardMf").value(5000))
			.andExpect(jsonPath("$.lostMf").value(4000));
		long afterFirst = coins.walletSnapshot(session.userId(), "exp_eco_loss", 10).balance();
		assertThat(afterFirst).isEqualTo(before - 4000 + 5000);

		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("ALREADY_CLAIMED"))
			.andExpect(jsonPath("$.lostMf").value(4000));
		assertThat(coins.walletSnapshot(session.userId(), "exp_eco_loss", 10).balance()).isEqualTo(afterFirst);

		String secondRun = objectMapper.writeValueAsString(Map.of("game", "eco", "score", 0, "durationMs", 20000L,
			"mistakes", 1, "runId", "eco-run-0002"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(secondRun))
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
		String body = objectMapper.writeValueAsString(Map.of("game", "eco", "score", 0, "durationMs", 20000L,
			"mistakes", 3, "runId", "eco-run-0003"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"))
			.andExpect(jsonPath("$.lostMf").value(0));
		assertThat(coins.walletSnapshot(session.userId(), "exp_eco_nobalance", 10).balance()).isZero();
	}

	@Test
	void recusaErrosOuRodadaInvalidos() throws Exception {
		var session = auth.authenticate("exp_eco_validation");
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
					"game", "eco", "score", 600, "durationMs", 20000L, "mistakes", 4, "runId", "eco-run-0004"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ERROS_INVALIDOS"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
					"game", "eco", "score", 600, "durationMs", 20000L, "mistakes", 1))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_RODADA_INVALIDA"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
					"game", "na_mosca", "score", 1200, "durationMs", 20000L, "mistakes", 1, "runId", "mosca-run-1"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ERROS_INVALIDOS"));
	}

	@Test
	void naoPagaAbaixoDaMetaNemParaContaNova() throws Exception {
		var below = auth.authenticate("exp_below");
		TestDatabase.setCreatedAt(below.userId(), LocalDate.now().minusDays(30));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", below.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 999, 20000L)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("BELOW_GOAL"));

		var newbie = auth.authenticate("exp_newbie");
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", newbie.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1500, 20000L)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("INELIGIBLE"));
	}
}
