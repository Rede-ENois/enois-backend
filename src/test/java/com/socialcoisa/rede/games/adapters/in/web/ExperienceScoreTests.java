package com.socialcoisa.rede.games.adapters.in.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.socialcoisa.rede.shared.web.TestAuthHelper;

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
}
