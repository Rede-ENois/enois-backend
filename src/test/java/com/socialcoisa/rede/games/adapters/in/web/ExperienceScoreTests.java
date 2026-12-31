package com.socialcoisa.rede.games.adapters.in.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.Map;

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
class ExperienceScoreTests {

	@Autowired private MockMvc mockMvc;
	@Autowired private ObjectMapper objectMapper;
	@Autowired private JdbcTemplate jdbc;

	@Test
	void guardaOMelhorScoreEOrdenaORanking() throws Exception {
		jdbc.update("delete from experience_scores where game = 'mistureba'");
		var helper = new TestAuthHelper(mockMvc, objectMapper);
		var a = helper.authenticate("score_a");
		var b = helper.authenticate("score_b");

		mockMvc.perform(post("/experiences/scores").header("X-Session-Token", a.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("game", "mistureba", "score", 300))))
			.andExpect(status().isOk()).andExpect(jsonPath("$.bestScore").value(300));
		mockMvc.perform(post("/experiences/scores").header("X-Session-Token", a.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("game", "mistureba", "score", 100))))
			.andExpect(status().isOk()).andExpect(jsonPath("$.bestScore").value(300));
		mockMvc.perform(post("/experiences/scores").header("X-Session-Token", b.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("game", "mistureba", "score", 500))))
			.andExpect(status().isOk());

		mockMvc.perform(get("/experiences/leaderboard").param("game", "mistureba"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[0].score").value(500))
			.andExpect(jsonPath("$.items[1].score").value(300));
	}

	@Test
	void recusaPontuacaoForaDaFaixaEJogoDesconhecido() throws Exception {
		var session = new TestAuthHelper(mockMvc, objectMapper).authenticate("score_invalid");
		mockMvc.perform(post("/experiences/scores").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("game", "senha", "score", 801))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_EXPERIENCE_SCORE"));
		mockMvc.perform(post("/experiences/scores").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("game", "nao-existe", "score", 100))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_EXPERIENCE_GAME"));
		mockMvc.perform(post("/experiences/scores").contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("game", "senha", "score", 100))))
			.andExpect(status().isUnauthorized());
	}

	@Test
	void pagaUmaVezPorJogoAoDiaParaContaEstabelecida() throws Exception {
		var helper = new TestAuthHelper(mockMvc, objectMapper);
		var session = helper.authenticate("score_reward");
		TestDatabase.setCreatedAt(session.userId(), LocalDate.now().minusDays(30));
		jdbc.update("delete from coin_entries where ref_id like ?", "experiencias:%:" + session.userId());
		jdbc.update("delete from experience_scores where user_id = ?", session.userId());

		mockMvc.perform(post("/experiences/scores").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("game", "senha", "score", 400))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.reward.granted").value(true))
			.andExpect(jsonPath("$.reward.status").value("GRANTED"))
			.andExpect(jsonPath("$.reward.amount").isNumber());

		mockMvc.perform(post("/experiences/scores").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("game", "senha", "score", 500))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.reward.granted").value(false))
			.andExpect(jsonPath("$.reward.status").value("ALREADY_CLAIMED"));

		mockMvc.perform(post("/experiences/scores").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("game", "ritmo", "score", 400))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.reward.granted").value(true));

		mockMvc.perform(post("/experiences/scores").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("game", "quente", "score", 50))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.reward.granted").value(false))
			.andExpect(jsonPath("$.reward.status").value("BELOW_GOAL"));

		Integer grants = jdbc.queryForObject(
			"select count(*) from coin_entries where account_id = ? and kind = 'REWARD' and ref_id like ?",
			Integer.class, session.userId(), "experiencias:%:" + session.userId());
		org.junit.jupiter.api.Assertions.assertEquals(2, grants);
	}

	@Test
	void naoPagaParaContaNova() throws Exception {
		var session = new TestAuthHelper(mockMvc, objectMapper).authenticate("score_newbie");
		mockMvc.perform(post("/experiences/scores").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("game", "senha", "score", 500))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.reward.granted").value(false))
			.andExpect(jsonPath("$.reward.status").value("INELIGIBLE"));
	}

	@Test
	void expoeTabelaDePremiacaoPelaCotacao() throws Exception {
		mockMvc.perform(get("/experiences/rewards"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.tiers[0].amount").isNumber())
			.andExpect(jsonPath("$.rule").isString());
	}
}
