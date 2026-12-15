package com.socialcoisa.rede.mentoring.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.shared.web.TestAuthHelper;

import jakarta.mail.internet.MimeMessage;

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

	@MockitoBean
	private JavaMailSender mailSender;

	@BeforeEach
	void prepararCorreio() {
		// O mock devolve MimeMessage de verdade: o envio monta o HTML com o MimeMessageHelper.
		when(mailSender.createMimeMessage()).thenAnswer(invocacao ->
			new MimeMessage((jakarta.mail.Session) null));
	}

	@Test
	void quemAgendaAvisaOMentorENaAgendaDeleEntraQuemMarcou() throws Exception {
		// Conta de mentor própria por rodada: o cenário re-aproveita o e-mail dela (o teste roda
		// várias vezes contra o mesmo banco) e precisa que o cadastro passe pelo envio de e-mail.
		String mentorUser = "mentoria_aviso_mentor_" + Integer.toUnsignedString(UUID.randomUUID().hashCode(), 36);
		var auth = new TestAuthHelper(mockMvc, objectMapper);
		var mentor = auth.authenticate(mentorUser);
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

		// O pedido literal do chamado: o e-mail ao mentor, com quem marcou, quando e o recado.
		List<MimeMessage> enviados = new ArrayList<>();
		org.mockito.Mockito.verify(mailSender, org.mockito.Mockito.atLeastOnce())
			.send(org.mockito.ArgumentMatchers.<MimeMessage>argThat(mensagem -> {
				enviados.add(mensagem);
				return true;
			}));
		MimeMessage aviso = enviados.stream()
			.filter(mensagem -> assunto(mensagem).contains("Nova mentoria agendada"))
			.findFirst().orElseThrow();
		assertThat(aviso.getAllRecipients()[0].toString()).isEqualTo(mentorUser + "@test.com");
		assertThat(corpo(aviso)).contains("quero revisar meu CV");
	}

	private static String assunto(MimeMessage mensagem) {
		try {
			return mensagem.getSubject();
		}
		catch (jakarta.mail.MessagingException e) {
			throw new IllegalStateException(e);
		}
	}

	private static String corpo(MimeMessage mensagem) {
		try {
			Object conteudo = mensagem.getContent();
			if (conteudo instanceof jakarta.mail.Multipart multipart) {
				StringBuilder texto = new StringBuilder();
				for (int parte = 0; parte < multipart.getCount(); parte++) {
					Object parteConteudo = multipart.getBodyPart(parte).getContent();
					// O HTML do MimeMessageHelper vem embrulhado num multipart aninhado.
					if (parteConteudo instanceof jakarta.mail.Multipart aninhado) {
						for (int interna = 0; interna < aninhado.getCount(); interna++) {
							texto.append(aninhado.getBodyPart(interna).getContent());
						}
					}
					else {
						texto.append(parteConteudo);
					}
				}
				return texto.toString();
			}
			return conteudo == null ? "" : conteudo.toString();
		}
		catch (Exception e) {
			throw new IllegalStateException(e);
		}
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
