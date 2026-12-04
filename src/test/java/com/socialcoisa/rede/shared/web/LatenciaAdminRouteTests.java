package com.socialcoisa.rede.shared.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.ObjectMapper;

/**
 * O diagnóstico de latência segue a regra de admin das métricas do serviço.
 *
 * <p>{@code /admin/monitoring/*} é a superfície de operação, não de moderação: moderador abre o
 * painel, mas o número de latência por rota é do admin — a mesma regra de
 * {@code AdminNetworkStorageMetricsController}.</p>
 */
@Tag("critico")
@SpringBootTest
@AutoConfigureMockMvc
class LatenciaAdminRouteTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbc;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
	}

	private String sessao(boolean admin) throws Exception {
		var session = auth.authenticate("lat_route_" + System.nanoTime() + "_" + UUID.randomUUID());
		if (admin) {
			TestDatabase.setAdmin(session.userId());
		}
		return session.token();
	}

	@Test
	void sem_sessao_a_rota_de_latencia_nao_e_publica() throws Exception {
		mockMvc.perform(get("/admin/monitoring/latency")).andExpect(status().isUnauthorized());
	}

	@Test
	void conta_comum_recebe_403_e_nao_o_relatorio() throws Exception {
		String token = sessao(false);
		mockMvc.perform(get("/admin/monitoring/latency").header("X-Session-Token", token))
			.andExpect(status().isForbidden());
	}

	@Test
	void moderador_abre_o_painel_mas_nao_o_numero_de_latencia() throws Exception {
		String adminToken = sessao(true);
		String moderador = "lat_mod_" + System.nanoTime();
		var sessaoMod = auth.authenticate(moderador);
		String username = jdbc.queryForObject("select username from users where id = ?", String.class,
			sessaoMod.userId());
		mockMvc
			.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/admin/moderators")
				.header("X-Session-Token", adminToken)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("username", username, "note", "Teste de rota."))))
			.andExpect(status().isOk());
		try {
			// O painel de monitoramento em si é do moderador; a latência por rota, do admin.
			mockMvc.perform(get("/admin/monitoring/events").param("limit", "1")
					.header("X-Session-Token", sessaoMod.token()))
				.andExpect(status().isOk());
			mockMvc.perform(get("/admin/monitoring/latency").header("X-Session-Token", sessaoMod.token()))
				.andExpect(status().isForbidden());
		}
		finally {
			mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
					.post("/admin/moderators/" + sessaoMod.userId() + "/revoke")
					.header("X-Session-Token", adminToken));
		}
	}

	@Test
	void admin_abre() throws Exception {
		String token = sessao(true);
		mockMvc.perform(get("/admin/monitoring/latency").header("X-Session-Token", token)).andExpect(status().isOk());
	}

	@Test
	void o_relatorio_nao_existe_em_rota_publica() throws Exception {
		// Fora da superfície, a resposta é 200 vazio (anti-enumeração): o relatório nunca é servido
		// por caminho público — o corpo fica em branco, não com os números.
		for (String caminho : new String[] { "/monitoring/latency", "/latency", "/admin/latency" }) {
			String corpo = mockMvc.perform(get(caminho)).andReturn().getResponse().getContentAsString();
			org.assertj.core.api.Assertions.assertThat(corpo).doesNotContain("p50Ms").doesNotContain("janelaMinutos");
		}
	}
}