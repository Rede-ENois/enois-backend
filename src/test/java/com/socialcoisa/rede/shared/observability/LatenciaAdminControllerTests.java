package com.socialcoisa.rede.shared.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import com.socialcoisa.rede.shared.web.TestAuthHelper;
import com.socialcoisa.rede.shared.web.TestDatabase;

import tools.jackson.databind.ObjectMapper;

/**
 * O gate de diagnóstico de latência, pela rota HTTP real.
 *
 * <p>O que estes testes fixam:</p>
 * <ul>
 * <li>sem sessão não abre; sessão de quem não é admin também não abre;</li>
 * <li>admin recebe o relatório com a janela REAL do processo, não a pedida;</li>
 * <li>o relatório nunca carrega id nem nome de perfil no rótulo de rota;</li>
 * <li>janela e limite fora de faixa são recusados (400), não truncados.</li>
 * </ul>
 */
@Tag("critico")
@SpringBootTest
@AutoConfigureMockMvc
class LatenciaAdminControllerTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
	}

	private String sessao(boolean admin) throws Exception {
		var session = auth.authenticate("lat_admin_" + System.nanoTime() + "_" + UUID.randomUUID());
		if (admin) {
			TestDatabase.setAdmin(session.userId());
		}
		return session.token();
	}

	@Test
	void sem_sessao_nao_abre() throws Exception {
		mockMvc.perform(get("/admin/monitoring/latency")).andExpect(status().isUnauthorized());
	}

	@Test
	void sessao_que_nao_e_admin_nao_abre() throws Exception {
		String token = sessao(false);
		mockMvc.perform(get("/admin/monitoring/latency").header("X-Session-Token", token))
			.andExpect(status().isForbidden());
	}

	@Test
	void admin_recebe_as_rotas_sem_id_nem_nome_de_perfil() throws Exception {
		String token = sessao(true);
		// Duas leituras que passam pelo registry real: uma com id de post, outra com nome de perfil.
		mockMvc.perform(get("/feed/posts/post_latencia0001"));
		mockMvc.perform(get("/users/" + "lat" + UUID.randomUUID().toString().replace("-", "").substring(0, 8)));

		String corpo = mockMvc
			.perform(get("/admin/monitoring/latency").param("limite", "40")
				.header("X-Session-Token", token))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.janelaMinutos").isNumber())
			.andReturn()
			.getResponse()
			.getContentAsString();

		// O rótulo pode ser o template do handler (`{postId}`, que o MVC já resolveu) ou o nosso
		// (`{id}` quando a recusa acontece antes do MVC). O que não pode aparecer é o id ou o nome.
		assertThat(corpo).containsPattern("/feed/posts/\\{(id|postId)}");
		assertThat(corpo).contains("/users/{username}");
		assertThat(corpo).doesNotContain("post_latencia0001");
	}

	@Test
	void janela_e_limite_fora_de_faixa_sao_recusados() throws Exception {
		String token = sessao(true);
		mockMvc.perform(get("/admin/monitoring/latency").param("minutos", "0").header("X-Session-Token", token))
			.andExpect(status().isBadRequest());
		mockMvc.perform(get("/admin/monitoring/latency").param("minutos", "100000").header("X-Session-Token", token))
			.andExpect(status().isBadRequest());
		mockMvc.perform(get("/admin/monitoring/latency").param("limite", "0").header("X-Session-Token", token))
			.andExpect(status().isBadRequest());
		mockMvc.perform(get("/admin/monitoring/latency").param("limite", "500").header("X-Session-Token", token))
			.andExpect(status().isBadRequest());
	}

	@Test
	void janela_pedida_maior_que_a_idade_do_processo_e_marcada_como_curta() throws Exception {
		String token = sessao(true);
		mockMvc.perform(get("/admin/monitoring/latency").param("minutos", "1440").header("X-Session-Token", token))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.janelaCurta").value(true));
	}
}