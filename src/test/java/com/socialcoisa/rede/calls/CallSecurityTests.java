package com.socialcoisa.rede.calls;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.calls.application.CallExpiryWorker;
import com.socialcoisa.rede.moderation.application.SanctionService;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Portas de entrada das chamadas: bloqueio, sanção, quem pode encerrar/sair, quem pode atender e
 * quem pode denunciar. O cliente não decide nada disso; cada teste ataca a rota diretamente.
 */
@SpringBootTest(properties = "spring.task.scheduling.enabled=false")
@AutoConfigureMockMvc
@Import(CallSecurityTests.MovableClock.class)
class CallSecurityTests {

	static final class Clock extends java.time.Clock {
		private volatile Instant now = Instant.parse("2027-01-01T12:00:00Z");

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}

		void advance(java.time.Duration amount) {
			now = now.plus(amount);
		}
	}

	@TestConfiguration
	static class MovableClock {
		@Bean
		@Primary
		Clock securityClock() {
			return new Clock();
		}
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private SanctionService sanctions;

	@Autowired
	private CallExpiryWorker expiryWorker;

	@Autowired
	private Clock clock;

	private TestAuthHelper auth() {
		return new TestAuthHelper(mockMvc, objectMapper);
	}

	@Test
	void membroForaDaSalaNaoEncerraNemEstendeAChamadaDeGrupo() throws Exception {
		var owner = auth().authenticate("sec-group-owner");
		var member = auth().authenticate("sec-group-member");
		String groupId = createGroup(owner, "Seguranca grupo");
		joinGroup(member, groupId, "sec-group-member-join");
		String callId = startGroupCall(owner, groupId);

		// Membro do grupo que não entrou na sala não pode derrubar a chamada para todos.
		mockMvc.perform(post("/calls/" + callId + "/end").header("X-Session-Token", member.token()))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("CALL_PARTICIPANT_NOT_IN_ROOM"));
		mockMvc.perform(get("/calls/" + callId).header("X-Session-Token", owner.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.state").value("ACTIVE"))
			.andExpect(jsonPath("$.participantCount").value(1));

		// Quem não estava na sala também não mexe no prazo de uma sala vazia.
		mockMvc.perform(post("/calls/" + callId + "/leave").header("X-Session-Token", owner.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.participantCount").value(0));
		clock.advance(java.time.Duration.ofSeconds(40));
		mockMvc.perform(post("/calls/" + callId + "/fail").header("X-Session-Token", member.token()))
			.andExpect(status().isOk());
		clock.advance(java.time.Duration.ofSeconds(25));
		expiryWorker.sweepOnce();
		mockMvc.perform(get("/calls/" + callId).header("X-Session-Token", owner.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.state").value("ENDED"));
	}

	@Test
	void bloqueioImpedeNovaChamadaDireta() throws Exception {
		var a = auth().authenticate("sec-block-a");
		var b = auth().authenticate("sec-block-b");
		String conversation = directConversation(a, b, "sec-block");

		mockMvc.perform(post("/network/blocks/" + b.userId())
				.header("X-Session-Token", a.token())
				.header("Idempotency-Key", "sec-block-ab"))
			.andExpect(status().isCreated());

		mockMvc.perform(post("/conversations/" + conversation + "/calls")
				.header("X-Session-Token", b.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"kind\":\"AUDIO\"}"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("USER_BLOCKED"));
	}

	@Test
	void bloqueioImpedeAtenderChamadaQueJaEstavaTocando() throws Exception {
		var a = auth().authenticate("sec-block-ring-a");
		var b = auth().authenticate("sec-block-ring-b");
		String conversation = directConversation(a, b, "sec-block-ring");
		String callId = startDirectCall(a, conversation);

		mockMvc.perform(post("/network/blocks/" + a.userId())
				.header("X-Session-Token", b.token())
				.header("Idempotency-Key", "sec-block-ring-ba"))
			.andExpect(status().isCreated());

		mockMvc.perform(post("/calls/" + callId + "/answer").header("X-Session-Token", b.token()))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("USER_BLOCKED"));
		mockMvc.perform(get("/calls/" + callId).header("X-Session-Token", a.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.state").value("RINGING"));
	}

	@Test
	void iniciadorNaoAtendeAPropriaChamada() throws Exception {
		var a = auth().authenticate("sec-self-answer-a");
		var b = auth().authenticate("sec-self-answer-b");
		String conversation = directConversation(a, b, "sec-self-answer");
		String callId = startDirectCall(a, conversation);

		mockMvc.perform(post("/calls/" + callId + "/answer").header("X-Session-Token", a.token()))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("NOT_CALL_RECEIVER"));
		mockMvc.perform(get("/calls/" + callId).header("X-Session-Token", b.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.state").value("RINGING"));
	}

	@Test
	void denunciarExigeTerEntradoNaSala() throws Exception {
		var a = auth().authenticate("sec-report-a");
		var b = auth().authenticate("sec-report-b");
		String conversation = directConversation(a, b, "sec-report");
		String callId = startDirectCall(a, conversation);
		// Só b entrou; a conhece a chamada (é o iniciador), mas não está na sala.
		mockMvc.perform(post("/calls/" + callId + "/answer").header("X-Session-Token", b.token()))
			.andExpect(status().isOk());

		mockMvc.perform(get("/calls/" + callId + "/reportable").header("X-Session-Token", a.token()))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("NOT_IN_CALL"));
		mockMvc.perform(post("/calls/" + callId + "/reports")
				.header("X-Session-Token", a.token())
				.header("Idempotency-Key", "sec-report-not-joined")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("reportedUserId", b.userId(),
					"reason", "SPAM", "description", "sem estar na sala"))))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("NOT_IN_CALL"));
	}

	@Test
	void contaRestritaNaoAbreChamadaNemEntraEmSala() throws Exception {
		var a = auth().authenticate("sec-sanction-a");
		var b = auth().authenticate("sec-sanction-b");
		String conversation = directConversation(a, b, "sec-sanction");
		sanctions.restrictUser(a.userId(), "sec-sanction-direct", "Teste de chamadas.");

		mockMvc.perform(post("/conversations/" + conversation + "/calls")
				.header("X-Session-Token", a.token()))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("ACCOUNT_RESTRICTED"));

		var owner = auth().authenticate("sec-sanction-owner");
		var member = auth().authenticate("sec-sanction-member");
		String groupId = createGroup(owner, "Seguranca sancao");
		joinGroup(member, groupId, "sec-sanction-member-join");
		String callId = startGroupCall(owner, groupId);
		sanctions.restrictUser(member.userId(), "sec-sanction-join", "Teste de chamadas.");

		mockMvc.perform(post("/calls/" + callId + "/join").header("X-Session-Token", member.token()))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("ACCOUNT_RESTRICTED"));
	}

	@Test
	void contaRestritaNaoSinalizaEmChamadaAtiva() throws Exception {
		var a = auth().authenticate("sec-sanction-sig-a");
		var b = auth().authenticate("sec-sanction-sig-b");
		String conversation = directConversation(a, b, "sec-sanction-sig");
		String callId = startDirectCall(a, conversation);
		mockMvc.perform(post("/calls/" + callId + "/answer").header("X-Session-Token", b.token()))
			.andExpect(status().isOk());
		mockMvc.perform(post("/calls/" + callId + "/join").header("X-Session-Token", a.token()))
			.andExpect(status().isOk());
		mockMvc.perform(post("/calls/" + callId + "/join").header("X-Session-Token", b.token()))
			.andExpect(status().isOk());
		sanctions.restrictUser(a.userId(), "sec-sanction-signal", "Teste de chamadas.");

		mockMvc.perform(post("/calls/" + callId + "/signals")
				.header("X-Session-Token", a.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("toUserId", b.userId(),
					"kind", "ICE", "payload", "{}"))))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("ACCOUNT_RESTRICTED"));
	}

	// ------------------------------------------------------------------ apoio

	private String directConversation(TestAuthHelper.AuthSession a, TestAuthHelper.AuthSession b, String key)
			throws Exception {
		MvcResult result = mockMvc.perform(post("/conversations/direct")
				.header("X-Session-Token", a.token())
				.header("Idempotency-Key", "dm-" + key)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("userId", b.userId()))))
			.andExpect(status().isOk())
			.andReturn();
		return body(result).get("id").asText();
	}

	private String createGroup(TestAuthHelper.AuthSession owner, String name) throws Exception {
		MvcResult result = mockMvc.perform(post("/groups")
				.header("X-Session-Token", owner.token())
				.header("Idempotency-Key", "sec-group-" + name)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("name", name, "description", "seguranca",
					"joinMode", "OPEN"))))
			.andExpect(status().isCreated())
			.andReturn();
		return body(result).get("id").asText();
	}

	private void joinGroup(TestAuthHelper.AuthSession who, String groupId, String key) throws Exception {
		mockMvc.perform(post("/groups/" + groupId + "/join")
				.header("X-Session-Token", who.token())
				.header("Idempotency-Key", key))
			.andExpect(status().isOk());
	}

	private String startDirectCall(TestAuthHelper.AuthSession initiator, String conversation) throws Exception {
		MvcResult result = mockMvc.perform(post("/conversations/" + conversation + "/calls")
				.header("X-Session-Token", initiator.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"kind\":\"AUDIO\"}"))
			.andExpect(status().isOk())
			.andReturn();
		return body(result).get("id").asText();
	}

	private String startGroupCall(TestAuthHelper.AuthSession initiator, String groupId) throws Exception {
		MvcResult result = mockMvc.perform(post("/groups/" + groupId + "/calls")
				.header("X-Session-Token", initiator.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"kind\":\"AUDIO\"}"))
			.andExpect(status().isOk())
			.andReturn();
		return body(result).get("id").asText();
	}

	private JsonNode body(MvcResult result) throws Exception {
		String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
		return content == null || content.isBlank() ? objectMapper.createObjectNode() : objectMapper.readTree(content);
	}
}
