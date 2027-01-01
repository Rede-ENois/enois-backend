package com.socialcoisa.rede.calls;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.calls.application.CallSignalService;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Sinalização P2P e troca de host lógico.
 *
 * <p>O que este teste tranca: oferta/resposta/ICE só vai de quem está na sala para o destinatário
 * certo; ninguém lê a caixa de entrada alheia; payload inválido/grande demais é recusado; sinal
 * vence e é purgado; o SSE avisa sem carregar o SDP; e quando o host lógico sai, o próximo
 * participante presente assume sem encerrar a chamada.
 */
@SpringBootTest(properties = "spring.task.scheduling.enabled=false")
@AutoConfigureMockMvc
@Import(CallFlowTests.MovableClock.class)
class CallP2PTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private Clock clock;

	@Autowired
	private CallSignalService signalService;

	private TestAuthHelper.AuthSession auth(String name) throws Exception {
		return new TestAuthHelper(mockMvc, objectMapper).authenticate(name);
	}

	@Test
	void offerAnswerAndIceGoOnlyToTheirRecipient() throws Exception {
		var a = auth("p2p-sig-a");
		var b = auth("p2p-sig-b");
		var outsider = auth("p2p-sig-out");
		String conversation = directConversation(a, b, "p2p-sig");
		String callId = startCall(a, conversation);
		answer(b, callId);
		// Atender deixa b na sala; a ainda não entrou, então não há sinal para trocar.
		signal(a, callId, b.userId(), "OFFER", "{\"sdp\":\"early\"}")
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("CALL_PARTICIPANT_NOT_IN_ROOM"));

		join(a, callId);
		join(b, callId);

		String offer = "{\"type\":\"offer\",\"sdp\":\"v=0-secret-offer\"}";
		MvcResult sent = signal(a, callId, b.userId(), "OFFER", offer)
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").isNotEmpty())
			.andExpect(jsonPath("$.createdAt").isNotEmpty())
			.andReturn();
		long firstId = body(sent).get("id").asLong();

		// O destinatário lê o payload opaco; quem enviou não vê o próprio sinal.
		JsonNode inbox = inbox(b, callId, 0);
		assertThat(inbox.size()).isEqualTo(1);
		assertThat(inbox.get(0).get("id").asLong()).isEqualTo(firstId);
		assertThat(inbox.get(0).get("fromUserId").asText()).isEqualTo(a.userId());
		assertThat(inbox.get(0).get("kind").asText()).isEqualTo("OFFER");
		assertThat(inbox.get(0).get("payload").asText()).isEqualTo(offer);
		assertThat(inbox.get(0).get("createdAt").asText()).isNotBlank();
		assertThat(inbox(a, callId, 0).size()).isZero();

		// Resposta volta para o outro lado e o cursor `after` não repete o que já foi lido.
		signal(b, callId, a.userId(), "ANSWER", "{\"sdp\":\"v=0-answer\"}").andExpect(status().isOk());
		JsonNode forA = inbox(a, callId, 0);
		assertThat(forA.size()).isEqualTo(1);
		assertThat(forA.get(0).get("kind").asText()).isEqualTo("ANSWER");
		assertThat(inbox(a, callId, firstId).size()).isEqualTo(1);

		// Terceiro fora da conversa não envia nem lê.
		signal(outsider, callId, b.userId(), "ICE", "{}")
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("NOT_PARTICIPANT"));
		mockMvc.perform(get("/calls/" + callId + "/signals").header("X-Session-Token", outsider.token()))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("NOT_PARTICIPANT"));

		// Validação do envelope: sem destinatário, para si, tipo desconhecido, payload vazio/enorme.
		signal(a, callId, a.userId(), "ICE", "{}")
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("SIGNAL_SELF"));
		signal(a, callId, "", "ICE", "{}")
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("SIGNAL_RECIPIENT_REQUIRED"));
		signal(a, callId, b.userId(), "BOGUS", "{}")
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_SIGNAL_KIND"));
		signal(a, callId, b.userId(), "ICE", "  ")
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("SIGNAL_PAYLOAD_REQUIRED"));
		signal(a, callId, b.userId(), "ICE", "x".repeat(32_769))
			.andExpect(status().isPayloadTooLarge()).andExpect(jsonPath("$.code").value("SIGNAL_TOO_LARGE"));

		// O SSE avisa o destinatário com ids e tipo, nunca com o SDP.
		MvcResult stream = mockMvc.perform(get("/conversations/stream")
				.header("X-Session-Token", b.token())
				.accept(MediaType.TEXT_EVENT_STREAM))
			.andExpect(request().asyncStarted())
			.andReturn();
		signal(a, callId, b.userId(), "ICE", "{\"candidate\":\"candidate-secret\"}")
			.andExpect(status().isOk());
		String events = stream.getResponse().getContentAsString();
		assertThat(events).contains("event:call-signal").contains(callId).contains(a.userId()).contains("ICE");
		assertThat(events).doesNotContain("candidate-secret");

		// Depois do TTL o sinal some da caixa de entrada e a varredura purga as linhas.
		((CallFlowTests.Clock) clock).advance(Duration.ofSeconds(181));
		assertThat(inbox(b, callId, 0).size()).isZero();
		assertThat(signalService.purgeExpired()).isGreaterThanOrEqualTo(3);
	}

	@Test
	void whenTheHostLeavesTheNextPresentParticipantTakesOver() throws Exception {
		var owner = auth("p2p-host-owner");
		var member = auth("p2p-host-member");
		var other = auth("p2p-host-other");
		String groupId = createGroup(owner, "Host Failover", "p2p-host");
		joinGroup(member, groupId, "p2p-host-member");
		joinGroup(other, groupId, "p2p-host-other");

		String callId = startGroupCall(owner, groupId);
		// Quem abre o "Tamo junto" já entra; o host lógico é o primeiro presente.
		((CallFlowTests.Clock) clock).advance(Duration.ofSeconds(1));
		JsonNode second = join(member, callId);
		assertThat(second.get("hostUserId").asText()).isEqualTo(owner.userId());
		((CallFlowTests.Clock) clock).advance(Duration.ofSeconds(1));
		JsonNode third = join(other, callId);
		assertThat(third.get("hostUserId").asText()).isEqualTo(owner.userId());
		assertThat(third.get("roster").size()).isEqualTo(3);
		assertThat(third.at("/roster/0/userId").asText()).isEqualTo(owner.userId());
		assertThat(third.at("/roster/0/host").asBoolean()).isTrue();
		assertThat(third.at("/roster/0/initiator").asBoolean()).isTrue();

		// O host sai: a chamada continua viva e o próximo presente assume o posto.
		mockMvc.perform(post("/calls/" + callId + "/leave").header("X-Session-Token", owner.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.state").value("ACTIVE"))
			.andExpect(jsonPath("$.hostUserId").value(member.userId()));

		JsonNode roster = body(mockMvc.perform(get("/calls/" + callId + "/roster")
				.header("X-Session-Token", other.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.callId").value(callId))
			.andExpect(jsonPath("$.hostUserId").value(member.userId()))
			.andExpect(jsonPath("$.participants.length()").value(2))
			.andReturn());
		assertThat(roster.at("/participants/0/userId").asText()).isEqualTo(member.userId());
		assertThat(roster.at("/participants/0/host").asBoolean()).isTrue();
		assertThat(roster.at("/participants/1/userId").asText()).isEqualTo(other.userId());
		assertThat(roster.at("/participants/1/host").asBoolean()).isFalse();

		// Segunda queda: o próximo da fila assume de novo, sem erro e sem encerrar a sala.
		mockMvc.perform(post("/calls/" + callId + "/leave").header("X-Session-Token", member.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.state").value("ACTIVE"))
			.andExpect(jsonPath("$.hostUserId").value(other.userId()));
		mockMvc.perform(get("/calls/" + callId + "/roster").header("X-Session-Token", other.token()))
			.andExpect(jsonPath("$.hostUserId").value(other.userId()))
			.andExpect(jsonPath("$.participants.length()").value(1))
			.andExpect(jsonPath("$.participants[0].host").value(true));

		// Quem não é membro do grupo não consulta o roster.
		var stranger = auth("p2p-host-stranger");
		mockMvc.perform(get("/calls/" + callId + "/roster").header("X-Session-Token", stranger.token()))
			.andExpect(status().isForbidden());
	}

	// ------------------------------------------------------------------ helpers

	private org.springframework.test.web.servlet.ResultActions signal(TestAuthHelper.AuthSession from,
			String callId, String toUserId, String kind, String payload) throws Exception {
		return mockMvc.perform(post("/calls/" + callId + "/signals")
			.header("X-Session-Token", from.token())
			.contentType(MediaType.APPLICATION_JSON)
			.content(objectMapper.writeValueAsString(Map.of("toUserId", toUserId, "kind", kind, "payload", payload))));
	}

	private JsonNode inbox(TestAuthHelper.AuthSession who, String callId, long after) throws Exception {
		MvcResult result = mockMvc.perform(get("/calls/" + callId + "/signals?after=" + after)
				.header("X-Session-Token", who.token()))
			.andExpect(status().isOk())
			.andReturn();
		return body(result);
	}

	private String startCall(TestAuthHelper.AuthSession initiator, String conversation) throws Exception {
		MvcResult result = mockMvc.perform(post("/conversations/" + conversation + "/calls")
				.header("X-Session-Token", initiator.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"kind\":\"AUDIO\"}"))
			.andExpect(status().isOk())
			.andReturn();
		return body(result).get("id").asText();
	}

	private void answer(TestAuthHelper.AuthSession who, String callId) throws Exception {
		mockMvc.perform(post("/calls/" + callId + "/answer").header("X-Session-Token", who.token()))
			.andExpect(status().isOk());
	}

	private JsonNode join(TestAuthHelper.AuthSession who, String callId) throws Exception {
		MvcResult result = mockMvc.perform(post("/calls/" + callId + "/join")
				.header("X-Session-Token", who.token()))
			.andExpect(status().isOk())
			.andReturn();
		return body(result);
	}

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

	private String createGroup(TestAuthHelper.AuthSession owner, String name, String key) throws Exception {
		MvcResult result = mockMvc.perform(post("/groups")
				.header("X-Session-Token", owner.token())
				.header("Idempotency-Key", key)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("name", name, "description", "tamo junto",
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
