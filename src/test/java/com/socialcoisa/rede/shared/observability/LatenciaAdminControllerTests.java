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
		// O registry do contexto é COMPARTILHADO por toda a base de teste e acumula muitas rotas: um
		// recorte de 40 linhas (mesmo o máximo) pode ser todo de cenários anteriores, e as duas
		// leituras deste caso não apareceriam. O painel aceita filtro de rota — é ele que prova o
		// que aqui importa (os rótulos normalizados) sem depender de quanto já rodou antes.
		mockMvc.perform(get("/feed/posts/post_latencia0001"));
		String nomeDePerfil = "lat" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
		mockMvc.perform(get("/users/" + nomeDePerfil));

		String corpo = mockMvc
			.perform(get("/admin/monitoring/latency")
				.param("rota", "/users/")
				.header("X-Session-Token", token))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.janelaMinutos").isNumber())
			.andReturn()
			.getResponse()
			.getContentAsString();

		// O rótulo pode ser o template do handler (`{username}`) ou o nosso (`{usuario}`): o que não
		// pode aparecer é o nome de perfil cru. Aceitar os dois é o contrato — um teste que exigisse
		// só um deles acusaria a normalização correta de errada.
		assertThat(corpo).containsPattern("/users/\\{(usuario|username)}");
		assertThat(corpo).doesNotContain(nomeDePerfil);

		// O post segue o mesmo contrato: template do handler (`{postId}`) ou o nosso (`{id}`), e
		// nunca o id cru. Filtrado pelo prefixo, o recorte não depende do resto da base.
		String doPost = mockMvc
			.perform(get("/admin/monitoring/latency").param("rota", "/feed/posts")
				.header("X-Session-Token", token))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
		assertThat(doPost).containsPattern("/feed/posts/\\{(id|postId)}");
		assertThat(doPost).doesNotContain("post_latencia0001");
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