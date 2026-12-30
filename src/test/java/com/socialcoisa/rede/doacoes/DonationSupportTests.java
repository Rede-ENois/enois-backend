package com.socialcoisa.rede.doacoes;

import static org.assertj.core.api.Assertions.assertThat;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.shared.web.TestAuthHelper;
import com.socialcoisa.rede.shared.web.TestDatabase;

import tools.jackson.databind.ObjectMapper;

/**
 * Comprovante de doação pelo suporte: print anexado, chamado na categoria DONATION, aviso direto
 * ao time no app e aprovação humana liberando o selo de apoiador.
 */
@Tag("critico")
@SpringBootTest
@AutoConfigureMockMvc
class DonationSupportTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	void printDaDoacaoVaiAoSuporteEAprovacaoDoTimeLiberaOSelo() throws Exception {
		String nome = "doacao_suporte_" + System.nanoTime();
		var doador = auth(nome);
		var admin = auth("admin_doacao_suporte_" + System.nanoTime());
		TestDatabase.setAdmin(admin.userId());

		MvcResult aberto = mockMvc.perform(post("/doacoes/pix")
				.header("X-Session-Token", doador.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("amountCents", 2500))))
			.andExpect(status().isOk())
			.andReturn();
		String doacaoId = objectMapper.readTree(aberto.getResponse().getContentAsString()).get("id").asString();

		// Sem print não abre o chamado.
		mockMvc.perform(post("/doacoes/" + doacaoId + "/suporte")
				.header("X-Session-Token", doador.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("proof", "Pix de R$ 25,00"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("DONATION_PROOF_REQUIRED"));

		String imageUrl = "https://cdn.enois.ia.br/print-doacao.png";
		MvcResult ticket = mockMvc.perform(post("/doacoes/" + doacaoId + "/suporte")
				.header("X-Session-Token", doador.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"proof", "Pix enviado pelo Banco Exemplo às 12:40.",
					"imageUrl", imageUrl))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.alreadyOpened").value(false))
			.andExpect(jsonPath("$.donationId").value(doacaoId))
			.andReturn();
		String ticketId = objectMapper.readTree(ticket.getResponse().getContentAsString()).get("ticketId").asString();

		assertThat(jdbc.queryForObject("select category from support_requests where id=?", String.class, ticketId))
			.isEqualTo("DONATION");
		assertThat(jdbc.queryForObject("select image_url from support_requests where id=?", String.class, ticketId))
			.isEqualTo(imageUrl);
		assertThat(jdbc.queryForObject("select message from support_requests where id=?", String.class, ticketId))
			.contains(doacaoId).contains("Print do comprovante").contains("Banco Exemplo");
		assertThat(jdbc.queryForObject("select support_ticket_id from doacoes where id=?", String.class, doacaoId))
			.isEqualTo(ticketId);

		// O admin recebe aviso no app com link direto para o chamado.
		mockMvc.perform(get("/notifications").header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[?(@.href == '/moderador?tab=support&ticket=" + ticketId
				+ "')].ctaLabel").value(org.hamcrest.Matchers.hasItem("Aprovar doação")));

		// Repetir o envio devolve o mesmo chamado.
		mockMvc.perform(post("/doacoes/" + doacaoId + "/suporte")
				.header("X-Session-Token", doador.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("imageUrl", imageUrl))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.ticketId").value(ticketId))
			.andExpect(jsonPath("$.alreadyOpened").value(true));

		// Ainda não é apoiador até alguém do time aprovar.
		mockMvc.perform(get("/users/{username}/apoiador", nome.replace('_', '-')))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.apoiador").value(false));

		var regular = auth("doacao_nao_mod_" + System.nanoTime());
		mockMvc.perform(post("/admin/support/" + ticketId + "/approve-donation")
				.header("X-Session-Token", regular.token()))
			.andExpect(status().isForbidden());

		mockMvc.perform(post("/admin/support/" + ticketId + "/approve-donation")
				.header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("APPROVED"))
			.andExpect(jsonPath("$.donationStatus").value("CONFIRMADA"))
			.andExpect(jsonPath("$.amountCents").value(2500))
			.andExpect(jsonPath("$.supporter").value(true));

		mockMvc.perform(get("/doacoes/minhas").header("X-Session-Token", doador.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.selo.apoiador").value(true));
		mockMvc.perform(get("/users/{username}/apoiador", nome.replace('_', '-')))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.apoiador").value(true));
		assertThat(jdbc.queryForObject("select status from doacoes where id=?", String.class, doacaoId))
			.isEqualTo("CONFIRMADA");
		assertThat(jdbc.queryForObject("select origem from doacoes where id=?", String.class, doacaoId))
			.isEqualTo("SUPORTE");

		// Aviso ao doador de que o selo saiu.
		mockMvc.perform(get("/notifications").header("X-Session-Token", doador.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[?(@.title == 'Selo de apoiador liberado')].href")
				.value(org.hamcrest.Matchers.hasItem("/perfil/" + nome.replace('_', '-'))));

		// Aprovar de novo é idempotente.
		mockMvc.perform(post("/admin/support/" + ticketId + "/approve-donation")
				.header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("ALREADY_APPROVED"));
	}

	private TestAuthHelper.AuthSession auth(String name) throws Exception {
		return new TestAuthHelper(mockMvc, objectMapper).authenticate(name);
	}
}
