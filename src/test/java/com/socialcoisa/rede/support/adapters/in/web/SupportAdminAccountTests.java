package com.socialcoisa.rede.support.adapters.in.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.ObjectMapper;

/**
 * O painel de suporte identifica a CONTA que abriu o ticket: o e-mail continua mascarado
 * ("***"), mas a fila traz o @ e o nome da conta para a triagem abrir o perfil e o histórico.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SupportAdminAccountTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbc;

	@DynamicPropertySource
	static void admin(DynamicPropertyRegistry registry) {
		registry.add("rede.admin.emails", () -> "sa_admin@test.com");
	}

	private String openTicket(String token, String contactEmail) throws Exception {
		MvcResult created = mockMvc.perform(post("/support/requests")
				.header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"subject", "Não consigo trocar o e-mail",
					"message", "Quando salvo, o app volta para a tela de login.",
					"contactEmail", contactEmail,
					"category", "ACCOUNT"))))
			.andExpect(status().isCreated())
			.andReturn();
		return objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText();
	}

	@Test
	void painelTrazOHandleENomeDaContaComOEmailAindaMascarado() throws Exception {
		var user = new TestAuthHelper(mockMvc, objectMapper).authenticate("sa_owner_" + System.nanoTime());
		var admin = new TestAuthHelper(mockMvc, objectMapper).authenticate("sa_admin");
		String username = jdbc.queryForObject("select username from users where id = ?", String.class, user.userId());
		String ticketId = openTicket(user.token(), "pessoa@example.com");

		mockMvc.perform(get("/admin/support").header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == '" + ticketId + "')].accountUsername").value(username))
			.andExpect(jsonPath("$[?(@.id == '" + ticketId + "')].accountName").isNotEmpty())
			.andExpect(jsonPath("$[?(@.id == '" + ticketId + "')].contactEmail").value("***"));

		// A resposta de triagem devolve o ticket já com a conta.
		mockMvc.perform(patch("/admin/support/" + ticketId)
				.header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("status", "IN_PROGRESS"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.accountUsername").value(username))
			.andExpect(jsonPath("$.contactEmail").value("***"));

		mockMvc.perform(post("/admin/support/" + ticketId + "/reply")
				.header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("message", "Pode testar de novo, por favor?"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.accountUsername").value(username))
			.andExpect(jsonPath("$.contactEmail").value("***"));
	}

	@Test
	void contaRemovidaNaoViraLinkNoPainel() throws Exception {
		var user = new TestAuthHelper(mockMvc, objectMapper).authenticate("sa_removed_" + System.nanoTime());
		var admin = new TestAuthHelper(mockMvc, objectMapper).authenticate("sa_admin");
		String ticketId = openTicket(user.token(), "removida@example.com");
		jdbc.update("update users set username = ? where id = ?", "removed-" + user.userId(), user.userId());

		mockMvc.perform(get("/admin/support").header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == '" + ticketId + "')].accountUsername").value(org.hamcrest.Matchers.hasItem(org.hamcrest.Matchers.nullValue())))
			.andExpect(jsonPath("$[?(@.id == '" + ticketId + "')].accountName").value(org.hamcrest.Matchers.hasItem(org.hamcrest.Matchers.nullValue())))
			.andExpect(jsonPath("$[?(@.id == '" + ticketId + "')].contactEmail").value("***"));
	}
}
