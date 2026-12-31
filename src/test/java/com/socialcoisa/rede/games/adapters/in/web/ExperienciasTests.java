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
			.andExpect(jsonPath("$.games[0].minDurationMs").value(15000))
			.andExpect(jsonPath("$.games[0].maxScore").value(20000));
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
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 20001, 20000L)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PONTUACAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1200, 14999L)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_DURACAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/resultado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(body("na_mosca", 1200, 20000L)))
			.andExpect(status().isOk())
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
