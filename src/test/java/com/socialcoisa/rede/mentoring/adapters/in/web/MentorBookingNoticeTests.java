package com.socialcoisa.rede.mentoring.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.ObjectMapper;

/**
 * Chamado #1326: "não consigo verificar quem agendou uma mentoria com ela. Também não chegou e-mail
 * avisando". O agendamento passa a notificar o mentor (sino da mentoria + agenda dele com quem
 * marcou); a agenda do mentor continua listando quem marcou, quando e o recado.
 */
@SpringBootTest
@AutoConfigureMockMvc
class MentorBookingNoticeTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Test
	void quemAgendaAvisaOMentorENaAgendaDeleEntraQuemMarcou() throws Exception {
		var auth = new TestAuthHelper(mockMvc, objectMapper);
		var mentor = auth.authenticate("mentoria_aviso_mentor");
		var mentee = auth.authenticate("mentoria_aviso_mentee");
		String mentorId = createMentor(mentor);
		String slotId = createSlot(mentor, mentorId, Instant.now().plusSeconds(86_400));

		mockMvc.perform(post("/mentors/" + mentorId + "/sessions")
				.header("X-Session-Token", mentee.token())
				.header("Idempotency-Key", "aviso-marcar-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("slotId", slotId, "message", "quero revisar meu CV"))))
			.andExpect(status().isCreated());

		// O sino do mentor: a notificação de mentoria, com quem marcou e o recado.
		String notifications = mockMvc.perform(get("/notifications")
				.header("X-Session-Token", mentor.token())
				.param("limit", "20"))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		assertThat(notifications).contains("agendou uma mentoria").contains("MENTORING")
			.contains("quero revisar meu CV");

		// A agenda dele: a sessão está lá, com quem marcou.
		String agenda = mockMvc.perform(get("/mentors/" + mentorId + "/sessions")
				.header("X-Session-Token", mentor.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].menteeUsername").value("mentoria-aviso-mentee"))
			.andReturn().getResponse().getContentAsString();
		assertThat(agenda).contains("mentoria-aviso-mentee");
	}

	private String createMentor(TestAuthHelper.AuthSession owner) throws Exception {
		MvcResult created = mockMvc.perform(post("/mentors")
				.header("X-Session-Token", owner.token())
				.header("Idempotency-Key", "aviso-mentor-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("expertise", List.of("Java"), "price", "Gratuito"))))
			.andExpect(status().isCreated())
			.andReturn();
		return objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText();
	}

	private String createSlot(TestAuthHelper.AuthSession owner, String mentorId, Instant startsAt) throws Exception {
		MvcResult slot = mockMvc.perform(post("/mentors/" + mentorId + "/slots")
				.header("X-Session-Token", owner.token())
				.header("Idempotency-Key", "aviso-slot-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("startsAt", startsAt.toString(),
					"endsAt", startsAt.plusSeconds(3_600).toString()))))
			.andExpect(status().isCreated())
			.andReturn();
		return objectMapper.readTree(slot.getResponse().getContentAsString()).get("id").asText();
	}
}
