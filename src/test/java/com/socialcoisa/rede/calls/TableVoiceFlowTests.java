package com.socialcoisa.rede.calls;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * A voz da mesa pela chamada P2P nativa do Énóis.
 *
 * <p>O que este teste tranca: abrir a voz da mesa cria uma chamada com vínculo {@code tableId} e
 * quem abriu já está dentro; quem participa da campanha entra pelo join de sempre; quem não
 * participa não entra e não vê a sala "ao vivo"; a sala nasce uma vez (segundo clique devolve a
 * mesma); a sala de uma mesa não vaza para a outra; e o aviso "a mesa está ao vivo" chega só aos
 * participantes — sem tocar ninguém.</p>
 */
@SpringBootTest(properties = "spring.task.scheduling.enabled=false")
@AutoConfigureMockMvc
class TableVoiceFlowTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	private TestAuthHelper authHelper() {
		return new TestAuthHelper(mockMvc, objectMapper);
	}

	private String createCampaign(TestAuthHelper.AuthSession master, String name, String idemKey) throws Exception {
		MvcResult result = mockMvc.perform(post("/roleplay/campaigns")
				.header("X-Session-Token", master.token())
				.header("Idempotency-Key", idemKey)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"name", name,
					"description", "campanha de teste da voz da mesa",
					"gameSystem", "d20-generico",
					"systemFamily", "D20",
					"visibility", "PUBLIC"))))
			.andExpect(status().isCreated())
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
	}

	private String createTable(TestAuthHelper.AuthSession master, String campaignId, String idemKey) throws Exception {
		MvcResult result = mockMvc.perform(post("/roleplay/campaigns/" + campaignId + "/tables")
				.header("X-Session-Token", master.token())
				.header("Idempotency-Key", idemKey)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("name", "Mesa ao Vivo", "open", true))))
			.andExpect(status().isCreated())
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
	}

	private void join(TestAuthHelper.AuthSession user, String campaignId, String idemKey) throws Exception {
		mockMvc.perform(post("/roleplay/campaigns/" + campaignId + "/join")
				.header("X-Session-Token", user.token())
				.header("Idempotency-Key", idemKey))
			.andExpect(status().isOk());
	}

	private JsonNode openVoice(TestAuthHelper.AuthSession who, String campaignId, String tableId, String idemKey)
			throws Exception {
		MvcResult result = mockMvc.perform(
				post("/roleplay/campaigns/" + campaignId + "/tables/" + tableId + "/voice")
					.header("X-Session-Token", who.token())
					.header("Idempotency-Key", idemKey)
					.contentType(MediaType.APPLICATION_JSON)
					.content("{}"))
			.andExpect(status().isOk())
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString());
	}

	private JsonNode joinCall(TestAuthHelper.AuthSession who, String callId) throws Exception {
		MvcResult result = mockMvc.perform(post("/calls/" + callId + "/join")
				.header("X-Session-Token", who.token()))
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString());
	}

	private JsonNode openVoiceCall(TestAuthHelper.AuthSession who, String campaignId, String tableId) throws Exception {
		MvcResult result = mockMvc.perform(
				get("/roleplay/campaigns/" + campaignId + "/tables/" + tableId + "/voice/open")
					.header("X-Session-Token", who.token()))
			.andExpect(status().isOk())
			.andReturn();
		String body = result.getResponse().getContentAsString();
		return body.isBlank() ? null : objectMapper.readTree(body);
	}

	private java.util.List<JsonNode> notifications(TestAuthHelper.AuthSession who) throws Exception {
		MvcResult result = mockMvc.perform(get("/notifications").header("X-Session-Token", who.token()))
			.andExpect(status().isOk())
			.andReturn();
		JsonNode page = objectMapper.readTree(result.getResponse().getContentAsString());
		java.util.List<JsonNode> items = new java.util.ArrayList<>();
		page.get("items").forEach(items::add);
		return items;
	}

	@Test
	void vozDaMesaNasceComVinculoDaMesaEQuemAbreJaEstaDentro() throws Exception {
		var master = authHelper().authenticate("f6-voz-mestre1");
		String campaignId = createCampaign(master, "Voz Mesa 1", "f6-voz-create-1");
		String tableId = createTable(master, campaignId, "f6-voz-table-1");

		JsonNode call = openVoice(master, campaignId, tableId, "f6-voz-open-1");

		assertThat(call.get("id").asText()).isNotBlank();
		assertThat(call.get("tableId").asText()).isEqualTo(tableId);
		assertThat(call.get("modality").asText()).isEqualTo("GROUP");
		assertThat(call.get("participantCount").asInt()).isEqualTo(1);
		assertThat(call.get("isInitiator").asBoolean()).isTrue();
		JsonNode consulta = openVoiceCall(master, campaignId, tableId);
		assertThat(consulta.get("id").asText()).isEqualTo(call.get("id").asText());

		// A mesa guarda a referência da chamada — o front vai ao join de sempre com o id.
		MvcResult join = mockMvc.perform(post("/calls/" + call.get("id").asText() + "/join")
				.header("X-Session-Token", master.token()))
			.andExpect(status().isOk())
			.andReturn();
		JsonNode joinBody = objectMapper.readTree(join.getResponse().getContentAsString());
		assertThat(joinBody.get("roomId").asText()).hasSize(32);
		assertThat(joinBody.get("hostUserId").asText()).isNotBlank();
	}

	@Test
	void segundaAberturaDevolveAMesmaSala() throws Exception {
		var master = authHelper().authenticate("f6-voz-mestre2");
		String campaignId = createCampaign(master, "Voz Mesa 2", "f6-voz-create-2");
		String tableId = createTable(master, campaignId, "f6-voz-table-2");

		JsonNode primeira = openVoice(master, campaignId, tableId, "f6-voz-open-2a");
		String callId = primeira.get("id").asText();

		JsonNode segunda = openVoice(master, campaignId, tableId, "f6-voz-open-2b");

		assertThat(segunda.get("id").asText()).isEqualTo(callId);
		assertThat(openVoiceCall(master, campaignId, tableId).get("id").asText()).isEqualTo(callId);
	}

	@Test
	void chamadaEncerradaLiberaNovaVozEVinculoDaMesa() throws Exception {
		var master = authHelper().authenticate("f6-voz-mestre6");
		String campaignId = createCampaign(master, "Voz Mesa 6", "f6-voz-create-6");
		String tableId = createTable(master, campaignId, "f6-voz-table-6");

		JsonNode primeira = openVoice(master, campaignId, tableId, "f6-voz-open-6a");
		String primeiroId = primeira.get("id").asText();
		mockMvc.perform(post("/calls/" + primeiroId + "/end")
				.header("X-Session-Token", master.token()))
			.andExpect(status().isOk());
		assertThat(openVoiceCall(master, campaignId, tableId)).isNull();

		JsonNode segunda = openVoice(master, campaignId, tableId, "f6-voz-open-6b");
		String segundoId = segunda.get("id").asText();

		assertThat(segundoId).isNotEqualTo(primeiroId);
		assertThat(segunda.get("tableId").asText()).isEqualTo(tableId);
		assertThat(openVoiceCall(master, campaignId, tableId).get("id").asText()).isEqualTo(segundoId);
		MvcResult list = mockMvc.perform(get("/roleplay/campaigns/" + campaignId + "/tables")
				.header("X-Session-Token", master.token()))
			.andExpect(status().isOk())
			.andReturn();
		JsonNode tables = objectMapper.readTree(list.getResponse().getContentAsString());
		assertThat(tables.get("items").get(0).get("voiceRoomId").asText()).isEqualTo(segundoId);
	}

	@Test
	void participanteDaCampanhaEntraEVisitanteNao() throws Exception {
		var master = authHelper().authenticate("f6-voz-mestre3");
		var player = authHelper().authenticate("f6-voz-jogador3");
		var visitante = authHelper().authenticate("f6-voz-visitante3");
		String campaignId = createCampaign(master, "Voz Mesa 3", "f6-voz-create-3");
		String tableId = createTable(master, campaignId, "f6-voz-table-3");
		join(player, campaignId, "f6-voz-join-3");

		JsonNode call = openVoice(master, campaignId, tableId, "f6-voz-open-3");
		String callId = call.get("id").asText();
		assertThat(call.get("tableId").asText()).isEqualTo(tableId);
		assertThat(openVoiceCall(master, campaignId, tableId).get("id").asText()).isEqualTo(callId);

		// Quem participa entra pelo join de sempre e a contagem sobe.
		JsonNode entrou = joinCall(player, callId);
		assertThat(entrou.get("roomId").asText()).hasSize(32);
		assertThat(entrou.at("/call/participantCount").asInt()).isEqualTo(2);

		// Quem não participa não vê a sala ao vivo nem entra nela.
		mockMvc.perform(get("/roleplay/campaigns/" + campaignId + "/tables/" + tableId + "/voice/open")
				.header("X-Session-Token", visitante.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$").doesNotExist());
		MvcResult negado = mockMvc.perform(post("/calls/" + callId + "/join")
				.header("X-Session-Token", visitante.token()))
			.andReturn();
		assertThat(negado.getResponse().getStatus()).isEqualTo(403);
	}

	@Test
	void salaDeUmaMesaNaoVaziaParaAOutra() throws Exception {
		var master = authHelper().authenticate("f6-voz-mestre4");
		String campaignId = createCampaign(master, "Voz Mesa 4", "f6-voz-create-4");
		String tableA = createTable(master, campaignId, "f6-voz-table-4a");
		String tableB = createTable(master, campaignId, "f6-voz-table-4b");

		openVoice(master, campaignId, tableA, "f6-voz-open-4a");

		// A mesa B não tem sala: a leitura não devolve nada (nem a sala da A).
		mockMvc.perform(get("/roleplay/campaigns/" + campaignId + "/tables/" + tableB + "/voice/open")
				.header("X-Session-Token", master.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$").doesNotExist());
	}

	@Test
	void avisoDeMesaAoVivoChegaAosParticipantesENaoTocaNinguem() throws Exception {
		var master = authHelper().authenticate("f6-voz-mestre5");
		var player = authHelper().authenticate("f6-voz-jogador5");
		var estranho = authHelper().authenticate("f6-voz-estranho5");
		String campaignId = createCampaign(master, "Voz Mesa 5", "f6-voz-create-5");
		String tableId = createTable(master, campaignId, "f6-voz-table-5");
		join(player, campaignId, "f6-voz-join-5");

		openVoice(master, campaignId, tableId, "f6-voz-open-5");

		assertThat(notifications(player)).anyMatch(item -> "CALL_TABLE_LIVE".equals(item.get("kind").asText()));
		// Sem vínculo com a campanha, sem aviso: não é broadcast.
		assertThat(notifications(estranho)).noneMatch(item -> "CALL_TABLE_LIVE".equals(item.get("kind").asText()));
		assertThat(notifications(master))
			.noneMatch(item -> "CALL_INCOMING".equals(item.get("kind").asText()));
	}
}
