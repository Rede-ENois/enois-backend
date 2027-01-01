package com.socialcoisa.rede.mentoring.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Sala da sessão de mentoria: o padrão é uma chamada P2P nativa do próprio Énóis criada por sessão,
 * o mentor pode escolher uma sala permanente nativa (reaproveitada entre sessões) ou um link
 * externo ({@code CUSTOM}). O endereço externo é congelado no agendamento e só quem participa vê;
 * a entrada nas salas nativas devolve a configuração P2P da chamada.
 */
@SpringBootTest
@AutoConfigureMockMvc
class MentorRoomTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Test
	void defaultIsANativeEnóisRoomCreatedPerSession() throws Exception {
		var owner = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_default_owner");
		String mentorId = createMentor(owner, Map.of("expertise", List.of("Java"), "price", "Gratuito"));
		String firstSlot = slot(owner, mentorId);
		String secondSlot = slot(owner, mentorId);

		var menteeA = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_default_a");
		var menteeB = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_default_b");
		book(menteeA, mentorId, firstSlot).andExpect(status().isCreated());
		book(menteeB, mentorId, secondSlot).andExpect(status().isCreated());

		JsonNode mineA = mySessions(menteeA);
		JsonNode mineB = mySessions(menteeB);
		assertThat(mineA.get(0).get("roomMode").asText()).isEqualTo("ENOIS_SESSION");
		assertThat(mineB.get(0).get("roomMode").asText()).isEqualTo("ENOIS_SESSION");
		assertThat(mineA.get(0).get("roomUrl").isNull()).isTrue();
		assertThat(mineB.get(0).get("roomUrl").isNull()).isTrue();

		// O mentor vê o mesmo modo que o mentorado.
		String sessionA = mineA.get(0).get("id").asText();
		assertThat(sessionOf(mentorSessions(owner, mentorId), sessionA).get("roomMode").asText())
			.isEqualTo("ENOIS_SESSION");

		// Uma sala P2P por sessão: dois mentorados nunca caem na mesma chamada.
		JsonNode joinA = join(menteeA, mentorId, sessionA);
		JsonNode joinB = join(menteeB, mentorId, mineB.get(0).get("id").asText());
		assertThat(joinA.get("roomMode").asText()).isEqualTo("ENOIS_SESSION");
		assertThat(joinA.get("roomUrl").isNull()).isTrue();
		assertThat(joinA.at("/call/roomId").asText()).hasSize(32);
		assertThat(joinA.at("/call/hostUserId").asText()).isEqualTo(menteeA.userId());
		assertThat(joinA.at("/call/iceServers").size()).isGreaterThanOrEqualTo(1);
		assertThat(joinA.at("/call/callId").asText())
			.isNotEqualTo(joinB.at("/call/callId").asText());
	}

	@Test
	void ownRoomIsARequirementOfThatMode() throws Exception {
		var owner = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_custom_owner");
		mockMvc.perform(post("/mentors")
				.header("X-Session-Token", owner.token())
				.header("Idempotency-Key", "mentor-room-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"expertise", List.of("Java"), "price", "Gratuito", "roomMode", "CUSTOM"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MEETING_URL_REQUIRED"));
	}

	@Test
	void ownRoomIsALinkAndJoinReturnsNoNativeCall() throws Exception {
		var owner = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_link_owner");
		String mentorId = createMentor(owner, Map.of(
			"expertise", List.of("Java"),
			"price", "Gratuito",
			"roomMode", "CUSTOM",
			"meetingUrl", "https://meet.google.com/abc-defg-hij"));

		var mentee = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_link_mentee");
		book(mentee, mentorId, slot(owner, mentorId)).andExpect(status().isCreated());

		JsonNode mine = mySessions(mentee);
		String sessionId = mine.get(0).get("id").asText();
		assertThat(mine.get(0).get("roomUrl").asText()).isEqualTo("https://meet.google.com/abc-defg-hij");
		assertThat(mine.get(0).get("roomMode").asText()).isEqualTo("CUSTOM");

		JsonNode access = join(mentee, mentorId, sessionId);
		assertThat(access.get("roomMode").asText()).isEqualTo("CUSTOM");
		assertThat(access.get("roomUrl").asText()).isEqualTo("https://meet.google.com/abc-defg-hij");
		assertThat(access.get("call").isNull()).isTrue();
	}

	@Test
	void permanentRoomIsTheSameNativeCallForEverySessionAndOnlyTheOwnerSeesIt() throws Exception {
		var owner = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_perm_owner");
		String mentorId = createMentor(owner, Map.of(
			"expertise", List.of("Java"),
			"price", "Gratuito",
			"roomMode", "ENOIS_PERMANENT"));

		panel(owner, mentorId)
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.roomMode").value("ENOIS_PERMANENT"))
			.andExpect(jsonPath("$.roomSlug").value(Matchers.startsWith("rede-mentor-")))
			.andExpect(jsonPath("$.roomUrl").doesNotExist());

		var menteeA = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_perm_a");
		var menteeB = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_perm_b");
		book(menteeA, mentorId, slot(owner, mentorId)).andExpect(status().isCreated());
		book(menteeB, mentorId, slot(owner, mentorId)).andExpect(status().isCreated());

		String sessionA = mySessions(menteeA).get(0).get("id").asText();
		String sessionB = mySessions(menteeB).get(0).get("id").asText();
		JsonNode joinA = join(menteeA, mentorId, sessionA);
		JsonNode joinB = join(menteeB, mentorId, sessionB);
		// Sessões diferentes da sala permanente caem na MESMA chamada nativa.
		assertThat(joinA.at("/call/callId").asText()).isEqualTo(joinB.at("/call/callId").asText());
		assertThat(joinB.at("/call/roster").size()).isEqualTo(2);
		assertThat(joinA.get("roomMode").asText()).isEqualTo("ENOIS_PERMANENT");

		// O link permanente não vai para a vitrine pública nem para quem não é dono.
		mockMvc.perform(get("/mentors/" + mentorId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.roomMode").value("ENOIS_PERMANENT"))
			.andExpect(jsonPath("$.roomUrl").doesNotExist());
		panel(menteeA, mentorId).andExpect(status().isForbidden());
		mockMvc.perform(get("/mentors/" + mentorId + "/room"))
			.andExpect(status().isUnauthorized());
	}

	@Test
	void bookedSessionKeepsTheRoomItWasBookedWith() throws Exception {
		var owner = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_freeze_owner");
		String mentorId = createMentor(owner, Map.of("expertise", List.of("Java"), "price", "Gratuito"));
		var mentee = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_freeze_mentee");
		book(mentee, mentorId, slot(owner, mentorId)).andExpect(status().isCreated());
		JsonNode booked = mySessions(mentee).get(0);
		assertThat(booked.get("roomMode").asText()).isEqualTo("ENOIS_SESSION");
		assertThat(booked.get("roomUrl").isNull()).isTrue();

		// O mentor troca a sala do perfil depois do agendamento.
		updateMentor(owner, mentorId, Map.of(
			"expertise", List.of("Java"),
			"price", "Gratuito",
			"roomMode", "CUSTOM",
			"meetingUrl", "https://meet.google.com/nova-sala")).andExpect(status().isOk());

		// A sessão já marcada continua na sala nativa antiga; a próxima nasce no link novo.
		JsonNode stillBooked = mySessions(mentee).get(0);
		assertThat(stillBooked.get("roomMode").asText()).isEqualTo("ENOIS_SESSION");
		assertThat(stillBooked.get("roomUrl").isNull()).isTrue();

		var other = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_freeze_other");
		book(other, mentorId, slot(owner, mentorId)).andExpect(status().isCreated());
		JsonNode next = mySessions(other).get(0);
		assertThat(next.get("roomMode").asText()).isEqualTo("CUSTOM");
		assertThat(next.get("roomUrl").asText()).isEqualTo("https://meet.google.com/nova-sala");
	}

	@Test
	void switchingBackToNativeDropsTheExternalLink() throws Exception {
		var owner = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_switch_owner");
		String mentorId = createMentor(owner, Map.of(
			"expertise", List.of("Java"),
			"price", "Gratuito",
			"roomMode", "CUSTOM",
			"meetingUrl", "https://meet.google.com/velha-sala"));
		panel(owner, mentorId)
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.meetingUrl").value("https://meet.google.com/velha-sala"));

		// Volta para a sala nativa permanente com um nome escolhido: o Meet antigo some do perfil.
		updateMentor(owner, mentorId, Map.of(
			"expertise", List.of("Java"),
			"price", "Gratuito",
			"roomMode", "ENOIS_PERMANENT",
			"roomSlug", "Sala Da Mel")).andExpect(status().isOk());

		// O nome pedido é normalizado para o formato aceito pela sala nativa.
		panel(owner, mentorId)
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.roomMode").value("ENOIS_PERMANENT"))
			.andExpect(jsonPath("$.meetingUrl").doesNotExist())
			.andExpect(jsonPath("$.roomSlug").value("sala-da-mel"))
			.andExpect(jsonPath("$.roomUrl").doesNotExist());
	}

	@Test
	void joinIsOnlyForParticipantsAndComesWithANativeRoom() throws Exception {
		var owner = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_join_owner");
		String mentorId = createMentor(owner, Map.of("expertise", List.of("Java"), "price", "Gratuito"));
		var mentee = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_join_mentee");
		book(mentee, mentorId, slot(owner, mentorId)).andExpect(status().isCreated());
		String sessionId = mySessions(mentee).get(0).get("id").asText();
		String joinPath = "/mentors/" + mentorId + "/sessions/" + sessionId + "/join";

		var stranger = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_join_stranger");
		mockMvc.perform(post(joinPath).header("X-Session-Token", stranger.token()))
			.andExpect(status().isForbidden());
		mockMvc.perform(post(joinPath))
			.andExpect(status().isUnauthorized());

		mockMvc.perform(post(joinPath).header("X-Session-Token", mentee.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.sessionId").value(sessionId))
			.andExpect(jsonPath("$.roomMode").value("ENOIS_SESSION"))
			.andExpect(jsonPath("$.roomUrl").doesNotExist())
			.andExpect(jsonPath("$.call.callId").isNotEmpty())
			.andExpect(jsonPath("$.call.roomId").isNotEmpty())
			.andExpect(jsonPath("$.call.hostUserId").value(mentee.userId()))
			.andExpect(jsonPath("$.call.iceServers").isArray())
			.andExpect(jsonPath("$.call.signalPollIntervalMs").value(Matchers.greaterThan(0)));

		// O mentor entra na mesma chamada criada pelo mentorado.
		JsonNode mentorJoin = join(owner, mentorId, sessionId);
		assertThat(mentorJoin.at("/call/call/state").asText()).isEqualTo("ACTIVE");
		assertThat(mentorJoin.at("/call/roster").size()).isEqualTo(2);
	}

	@Test
	void cancelledSessionDoesNotOpenTheNativeRoom() throws Exception {
		var owner = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_cancel_owner");
		String mentorId = createMentor(owner, Map.of("expertise", List.of("Java"), "price", "Gratuito"));
		var mentee = new TestAuthHelper(mockMvc, objectMapper).authenticate("mentor_room_cancel_mentee");
		book(mentee, mentorId, slot(owner, mentorId)).andExpect(status().isCreated());
		String sessionId = mySessions(mentee).get(0).get("id").asText();

		mockMvc.perform(post("/mentors/" + mentorId + "/sessions/" + sessionId + "/cancel")
				.header("X-Session-Token", mentee.token())
				.header("Idempotency-Key", "mentor-room-cancel-" + UUID.randomUUID()))
			.andExpect(status().isOk());

		mockMvc.perform(post("/mentors/" + mentorId + "/sessions/" + sessionId + "/join")
				.header("X-Session-Token", mentee.token()))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("SESSION_CANCELLED"));
	}

	private JsonNode join(TestAuthHelper.AuthSession who, String mentorId, String sessionId) throws Exception {
		MvcResult joined = mockMvc.perform(post("/mentors/" + mentorId + "/sessions/" + sessionId + "/join")
				.header("X-Session-Token", who.token()))
			.andExpect(status().isOk())
			.andReturn();
		return objectMapper.readTree(joined.getResponse().getContentAsString());
	}

	private String createMentor(TestAuthHelper.AuthSession owner, Map<String, Object> payload) throws Exception {
		MvcResult created = mockMvc.perform(post("/mentors")
				.header("X-Session-Token", owner.token())
				.header("Idempotency-Key", "mentor-room-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(payload)))
			.andExpect(status().isCreated())
			.andReturn();
		return objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText();
	}

	private ResultActions updateMentor(TestAuthHelper.AuthSession owner, String mentorId, Map<String, Object> payload)
			throws Exception {
		return mockMvc.perform(patch("/mentors/" + mentorId)
			.header("X-Session-Token", owner.token())
			.header("Idempotency-Key", "mentor-room-" + UUID.randomUUID())
			.contentType(MediaType.APPLICATION_JSON)
			.content(objectMapper.writeValueAsString(payload)));
	}

	private ResultActions panel(TestAuthHelper.AuthSession owner, String mentorId) throws Exception {
		return mockMvc.perform(get("/mentors/" + mentorId + "/room")
			.header("X-Session-Token", owner.token()));
	}

	private String slot(TestAuthHelper.AuthSession owner, String mentorId) throws Exception {
		MvcResult slot = mockMvc.perform(post("/mentors/" + mentorId + "/slots")
				.header("X-Session-Token", owner.token())
				.header("Idempotency-Key", "mentor-room-slot-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"startsAt", Instant.now().plusSeconds(86_400).toString(),
					"endsAt", Instant.now().plusSeconds(90_000).toString()))))
			.andExpect(status().isCreated())
			.andReturn();
		return objectMapper.readTree(slot.getResponse().getContentAsString()).get("id").asText();
	}

	private ResultActions book(TestAuthHelper.AuthSession mentee, String mentorId, String slotId) throws Exception {
		return mockMvc.perform(post("/mentors/" + mentorId + "/sessions")
			.header("X-Session-Token", mentee.token())
			.header("Idempotency-Key", "mentor-room-book-" + UUID.randomUUID())
			.contentType(MediaType.APPLICATION_JSON)
			.content(objectMapper.writeValueAsString(Map.of("slotId", slotId, "message", "oi"))));
	}

	private JsonNode mySessions(TestAuthHelper.AuthSession mentee) throws Exception {
		MvcResult result = mockMvc.perform(get("/mentors/sessions/mine")
				.header("X-Session-Token", mentee.token()))
			.andExpect(status().isOk())
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString());
	}

	private JsonNode mentorSessions(TestAuthHelper.AuthSession owner, String mentorId) throws Exception {
		MvcResult result = mockMvc.perform(get("/mentors/" + mentorId + "/sessions")
				.header("X-Session-Token", owner.token()))
			.andExpect(status().isOk())
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString());
	}

	private JsonNode sessionOf(JsonNode sessions, String sessionId) {
		for (JsonNode session : sessions) {
			if (sessionId.equals(session.get("id").asText())) {
				return session;
			}
		}
		throw new AssertionError("sessao " + sessionId + " nao apareceu na lista");
	}
}
