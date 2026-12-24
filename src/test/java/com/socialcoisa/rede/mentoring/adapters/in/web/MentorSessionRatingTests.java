package com.socialcoisa.rede.mentoring.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.mentoring.application.MentorService;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.ObjectMapper;

/**
 * Avaliação de sessão de mentoria (#1411): só quem agendou avalia, só depois de a sessão
 * terminar, uma vez só; a nota vira a média pública do mentor e o comentário volta na lista de
 * quem avaliou.
 */
@SpringBootTest
@AutoConfigureMockMvc
class MentorSessionRatingTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private MentorService mentorService;

	@Autowired
	private JdbcTemplate jdbc;

	private final String sufixo = UUID.randomUUID().toString().substring(0, 8);

	@Test
	void avaliarUmaSessaoConcluidaMudaAMediaDoMentorEUmaSegundaTentativaE409() throws Exception {
		var auth = new TestAuthHelper(mockMvc, objectMapper);
		var owner = auth.authenticate("rating_owner_" + sufixo);
		var mentee = auth.authenticate("rating_mentee_" + sufixo);
		String mentorId = createMentor(owner);
		String slotId = createSlot(owner, mentorId);
		String sessionId = book(mentee, mentorId, slotId);
		ageSlot(slotId, Instant.now().minusSeconds(7_200));
		// A leitura da agenda conclui a sessão pelo relógio (é o que a tela faz).
		mentorService.completeFinishedSessions();

		mockMvc.perform(post("/mentors/sessions/" + sessionId + "/rating")
				.header("X-Session-Token", mentee.token())
				.header("Idempotency-Key", "rating-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("score", 4, "comment", "Muito boa"))))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.sessionId").value(sessionId))
			.andExpect(jsonPath("$.score").value(4))
			.andExpect(jsonPath("$.comment").value("Muito boa"));

		// A lista de quem agendou traz a nota e o comentário.
		mockMvc.perform(get("/mentors/sessions/mine").header("X-Session-Token", mentee.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == '" + sessionId + "')].rating").value(4))
			.andExpect(jsonPath("$[?(@.id == '" + sessionId + "')].ratingComment").value("Muito boa"));

		// A vitrine pública do mentor mostra a média das avaliações.
		mockMvc.perform(get("/mentors/" + mentorId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.rating").value(4.0));

		// A segunda avaliação da mesma sessão é recusada e não sobrescreve a primeira.
		mockMvc.perform(post("/mentors/sessions/" + sessionId + "/rating")
				.header("X-Session-Token", mentee.token())
				.header("Idempotency-Key", "rating-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("score", 1))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("SESSION_ALREADY_RATED"));
	}

	@Test
	void oMentorNemOutraContaNaoAvaliamASessao() throws Exception {
		var auth = new TestAuthHelper(mockMvc, objectMapper);
		var owner = auth.authenticate("rating_forbid_owner_" + sufixo);
		var mentee = auth.authenticate("rating_forbid_mentee_" + sufixo);
		var outra = auth.authenticate("rating_forbid_outra_" + sufixo);
		String mentorId = createMentor(owner);
		String slotId = createSlot(owner, mentorId);
		String sessionId = book(mentee, mentorId, slotId);
		ageSlot(slotId, Instant.now().minusSeconds(7_200));
		mentorService.completeFinishedSessions();

		// O mentor não avalia a própria sessão.
		mockMvc.perform(post("/mentors/sessions/" + sessionId + "/rating")
				.header("X-Session-Token", owner.token())
				.header("Idempotency-Key", "rating-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("score", 5))))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("FORBIDDEN"));

		// Nem uma conta de fora.
		mockMvc.perform(post("/mentors/sessions/" + sessionId + "/rating")
				.header("X-Session-Token", outra.token())
				.header("Idempotency-Key", "rating-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("score", 5))))
			.andExpect(status().isForbidden());
	}

	@Test
	void sessaoAindaAgendadaNaoAceitaAvaliacaoENotaForaDaFaixaE400() throws Exception {
		var auth = new TestAuthHelper(mockMvc, objectMapper);
		var owner = auth.authenticate("rating_open_owner_" + sufixo);
		var mentee = auth.authenticate("rating_open_mentee_" + sufixo);
		String mentorId = createMentor(owner);
		String slotId = createSlot(owner, mentorId);
		String sessionId = book(mentee, mentorId, slotId);

		mockMvc.perform(post("/mentors/sessions/" + sessionId + "/rating")
				.header("X-Session-Token", mentee.token())
				.header("Idempotency-Key", "rating-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("score", 5))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("SESSION_NOT_COMPLETED"));

		// Concluída, mas com a nota fora de 1..5: recusa explícita, nada gravado.
		ageSlot(slotId, Instant.now().minusSeconds(7_200));
		mentorService.completeFinishedSessions();
		mockMvc.perform(post("/mentors/sessions/" + sessionId + "/rating")
				.header("X-Session-Token", mentee.token())
				.header("Idempotency-Key", "rating-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("score", 6))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_RATING_SCORE"));

		mockMvc.perform(get("/mentors/sessions/mine").header("X-Session-Token", mentee.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == '" + sessionId + "')].rating").value(contains(nullValue())));
	}

	@Test
	void oComentarioELimitadoACemMilCaracteres() throws Exception {
		var auth = new TestAuthHelper(mockMvc, objectMapper);
		var owner = auth.authenticate("rating_long_owner_" + sufixo);
		var mentee = auth.authenticate("rating_long_mentee_" + sufixo);
		String mentorId = createMentor(owner);
		String slotId = createSlot(owner, mentorId);
		String sessionId = book(mentee, mentorId, slotId);
		ageSlot(slotId, Instant.now().minusSeconds(7_200));
		mentorService.completeFinishedSessions();

		mockMvc.perform(post("/mentors/sessions/" + sessionId + "/rating")
				.header("X-Session-Token", mentee.token())
				.header("Idempotency-Key", "rating-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("score", 3, "comment", "a".repeat(1001)))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("RATING_COMMENT_TOO_LONG"));
	}

	private String createMentor(TestAuthHelper.AuthSession owner) throws Exception {
		Map<String, Object> body = new HashMap<>();
		body.put("expertise", List.of("Java"));
		body.put("price", "Gratuito");
		MvcResult created = mockMvc.perform(post("/mentors")
				.header("X-Session-Token", owner.token())
				.header("Idempotency-Key", "rating-mentor-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(body)))
			.andExpect(status().isCreated())
			.andReturn();
		return objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText();
	}

	private String createSlot(TestAuthHelper.AuthSession owner, String mentorId) throws Exception {
		Instant startsAt = Instant.now().plusSeconds(86_400);
		MvcResult slot = mockMvc.perform(post("/mentors/" + mentorId + "/slots")
				.header("X-Session-Token", owner.token())
				.header("Idempotency-Key", "rating-slot-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("startsAt", startsAt.toString(),
					"endsAt", startsAt.plusSeconds(3_600).toString()))))
			.andExpect(status().isCreated())
			.andReturn();
		return objectMapper.readTree(slot.getResponse().getContentAsString()).get("id").asText();
	}

	private String book(TestAuthHelper.AuthSession mentee, String mentorId, String slotId) throws Exception {
		MvcResult result = mockMvc.perform(post("/mentors/" + mentorId + "/sessions")
				.header("X-Session-Token", mentee.token())
				.header("Idempotency-Key", "rating-book-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("slotId", slotId, "message", "quero aprender"))))
			.andExpect(status().isCreated())
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
	}

	private void ageSlot(String slotId, Instant startsAt) {
		jdbc.update("update mentor_slots set starts_at = ?, ends_at = ? where id = ?",
			Timestamp.from(startsAt), Timestamp.from(startsAt.plusSeconds(3_600)), slotId);
	}

}
