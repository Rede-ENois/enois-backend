package com.socialcoisa.rede.coin.dispute;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * A investigação da contestação: a view de detalhe (só leitura, fatos objetivos), o "deixar em
 * investigação" (não decide, não sai da fila, registra quem pegou), a nota OBRIGATÓRIA na decisão
 * e o aviso ao remetente de que a contestação foi registrada.
 */
@Tag("critico")
@SpringBootTest
@AutoConfigureMockMvc
class CoinDisputeInvestigationTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@org.springframework.test.context.DynamicPropertySource
	static void adminAllowlist(org.springframework.test.context.DynamicPropertyRegistry registry) {
		registry.add("rede.admin.emails", () -> "disp_admin@test.com");
	}

	@Test
	void investigacaoMostraOsFatosSemMexerEmNada() throws Exception {
		// O admin primeiro: o 4º signup na mesma JVM bate o rate-limiter de auth.
		String adminToken = adminToken();
		var victim = auth("inv_victim");
		var receiver = auth("inv_receiver");
		openWallet(victim.token());
		openWallet(receiver.token());
		String ref = transfer(victim.token(), "inv-receiver", 5_000, "paguei o aluguel");
		String disputeId = contest(victim.token(), ref);

		// O remetente recebeu o aviso de que a contestação foi REGISTRADA (sem promessa de devolução).
		mockMvc.perform(get("/notifications").header("X-Session-Token", victim.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[?(@.title == 'Contestação registrada')]").isNotEmpty());

		// A view de detalhe: quem, quanto, a transferência no ledger, a denúncia, o que a reversão exige.
		MvcResult detail = mockMvc.perform(get("/admin/carteira/disputas/" + disputeId)
				.header("X-Session-Token", adminToken))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(disputeId))
			.andExpect(jsonPath("$.state").value("OPEN"))
			.andExpect(jsonPath("$.amount").value(5_000))
			.andExpect(jsonPath("$.sender.id").value(victim.userId()))
			.andExpect(jsonPath("$.receiver.id").value(receiver.userId()))
			.andExpect(jsonPath("$.receiver.contestationsReceived").value(1))
			.andExpect(jsonPath("$.sender.contestationsOpened").value(1))
			.andExpect(jsonPath("$.transfer.senderAmount").value(5_000))
			.andExpect(jsonPath("$.transfer.receiverAmount").value(5_000))
			.andExpect(jsonPath("$.transfer.alreadyReversed").value(false))
			.andExpect(jsonPath("$.report.reason").value("SCAM"))
			.andExpect(jsonPath("$.reversal.possible").value(true))
			.andExpect(jsonPath("$.inconsistencies").isEmpty())
			.andReturn();
		JsonNode view = objectMapper.readTree(detail.getResponse().getContentAsString());
		org.assertj.core.api.Assertions.assertThat(view.get("receiver").get("username").asText())
			.isEqualTo("inv-receiver");

		// Só admin: um usuário comum não abre a investigação.
		mockMvc.perform(get("/admin/carteira/disputas/" + disputeId).header("X-Session-Token", victim.token()))
			.andExpect(status().isForbidden());

		// "Deixar em investigação" registra quem pegou, sem decidir nem mover saldo.
		mockMvc.perform(post("/admin/carteira/disputas/" + disputeId + "/investigar")
				.header("X-Session-Token", adminToken))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.state").value("INVESTIGATING"));
		balance(victim.token(), 98_000);
		balance(receiver.token(), 108_000);
		// Continua na fila (ninguém fica esquecido) e o detalhe diz quem investiga.
		mockMvc.perform(get("/admin/carteira/disputas?limit=30").header("X-Session-Token", adminToken))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == '" + disputeId + "')].state").value("INVESTIGATING"));
		mockMvc.perform(get("/admin/carteira/disputas/" + disputeId).header("X-Session-Token", adminToken))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.state").value("INVESTIGATING"))
			.andExpect(jsonPath("$.inconsistencies").isEmpty());

		// Só LER a view não mudou o saldo de ninguém.
		balance(victim.token(), 98_000);
		balance(receiver.token(), 108_000);

		// A decisão sem nota é recusada (o histórico tem que explicar o que pesou).
		mockMvc.perform(post("/admin/carteira/disputas/" + disputeId + "/deferir")
				.header("X-Session-Token", adminToken)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("DECISION_NOTE_REQUIRED"));
		mockMvc.perform(post("/admin/carteira/disputas/" + disputeId + "/rejeitar")
				.header("X-Session-Token", adminToken)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("note", "curto"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("DECISION_NOTE_REQUIRED"));

		// Com nota, o "procede" reverte mesmo a contestação em investigação e a view registra o espelho.
		mockMvc.perform(post("/admin/carteira/disputas/" + disputeId + "/deferir")
				.header("X-Session-Token", adminToken)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"note", "Recebedor não entregou o serviço e o histórico confirma o relato."))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.state").value("UPHELD"));
		balance(victim.token(), 103_000);
		balance(receiver.token(), 103_000);
		mockMvc.perform(get("/admin/carteira/disputas/" + disputeId).header("X-Session-Token", adminToken))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.state").value("UPHELD"))
			.andExpect(jsonPath("$.reviewNote").isNotEmpty())
			.andExpect(jsonPath("$.transfer.alreadyReversed").value(true))
			.andExpect(jsonPath("$.reversal.frozen").value(true))
			.andExpect(jsonPath("$.inconsistencies").isEmpty());
	}

	@Test
	void investigacaoDeContestacaoInexistenteDa404() throws Exception {
		String adminToken = adminToken();
		mockMvc.perform(get("/admin/carteira/disputas/cdisp_nao_existe").header("X-Session-Token", adminToken))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("DISPUTE_NOT_FOUND"));
		mockMvc.perform(post("/admin/carteira/disputas/cdisp_nao_existe/investigar")
				.header("X-Session-Token", adminToken))
			.andExpect(status().isNotFound());
	}

	private String transfer(String token, String toUsername, long amount, String message) throws Exception {
		MvcResult result = mockMvc.perform(post("/carteira/transferencias")
				.header("X-Session-Token", token)
				.header("Idempotency-Key", "inv-p2p-" + toUsername + "-" + amount)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"toUsername", toUsername, "amount", amount, "message", message))))
			.andExpect(status().isOk())
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString()).get("refId").asText();
	}

	private String contest(String token, String ref) throws Exception {
		MvcResult result = mockMvc.perform(post("/carteira/transacoes/" + ref + "/contestar")
				.header("X-Session-Token", token)
				.header("Idempotency-Key", "inv-contest-" + ref)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"reason", "golpe", "description", "Paguei e não recebi o serviço combinado."))))
			.andExpect(status().isOk())
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
	}

	private void openWallet(String token) throws Exception {
		mockMvc.perform(get("/carteira").header("X-Session-Token", token)).andExpect(status().isOk());
	}

	private void balance(String token, long expected) throws Exception {
		MvcResult wallet = mockMvc.perform(get("/carteira").header("X-Session-Token", token))
			.andExpect(status().isOk())
			.andReturn();
		long balance = objectMapper.readTree(wallet.getResponse().getContentAsString()).get("balance").asLong();
		org.assertj.core.api.Assertions.assertThat(balance)
			.as("saldo: " + wallet.getResponse().getContentAsString()).isEqualTo(expected);
	}

	private String adminToken() throws Exception {
		return new TestAuthHelper(mockMvc, objectMapper).authenticate("disp_admin").token();
	}

	private TestAuthHelper.AuthSession auth(String name) throws Exception {
		return new TestAuthHelper(mockMvc, objectMapper).authenticate(name);
	}
}
