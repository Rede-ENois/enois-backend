package com.socialcoisa.rede.network.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.socialcoisa.rede.network.application.port.out.NetworkNodeRepository;
import com.socialcoisa.rede.network.domain.NodeStatus;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.ObjectMapper;

/**
 * Etapa E da rede cooperativa: controller de moderação de navegador.
 *
 * <p>O que está travado aqui: o admin lista navegadores com disponibilidade classificada, descobre
 * quem está ativo, suspende, retorna e coloca em quarentena — sempre exigindo sessão de admin e
 * sem misturar com nós de servidor.</p>
 *
 * <p>Todos os IDs de teste usam um prefixo único ({@code PREFIX}) para não contaminar o banco H2
 * compartilhado entre classes de teste (regra do AGENTS.md: nunca afirmar contagem global).</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class AdminNetworkBrowserControllerTests {

	private static final String PREFIX = "admin_browser_" + UUID.randomUUID().toString().substring(0, 8) + "_";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private NetworkNodeRepository nodeRepository;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
		limpar();
	}

	@AfterEach
	void tearDown() {
		limpar();
	}

	private void limpar() {
		jdbc.update("delete from network_nodes where id like ?", PREFIX + "%");
	}

	private String inserirBrowser(String sufixo, NodeStatus status, Instant lastSeenAt,
			String ownerUserId) {
		String id = PREFIX + sufixo;
		jdbc.update(
			"insert into network_nodes (id, display_name, owner_user_id, status, node_kind, "
			+ "profiles, declared_cpu_cores, declared_memory_mb, declared_disk_mb, "
			+ "declared_bandwidth_mbps, config_version, config_issued_at, created_at, last_seen_at) "
			+ "values (?, ?, ?, ?, 'BROWSER', '', 0, 0, 0, 0, 1, ?, ?, ?)",
			id, "Navegador " + sufixo, ownerUserId, status.name(),
			Instant.now().toString(), Instant.now().toString(), lastSeenAt);
		return id;
	}

	private String sessaoAdmin() throws Exception {
		return auth.authenticate("group-admin").token();
	}

	@Test
	void listaNavegadoresComDisponibilidadeClassificada() throws Exception {
		var ativo = inserirBrowser("ativo", NodeStatus.ACTIVE, Instant.now(), "dono_a");
		var background = inserirBrowser("background", NodeStatus.ACTIVE,
			Instant.now().minusSeconds(300), "dono_b");
		var revogado = inserirBrowser("revogado", NodeStatus.REVOKED, Instant.now(), "dono_c");

		var token = sessaoAdmin();

		mockMvc.perform(get("/admin/network/browsers")
				.header("X-Session-Token", token)
				.accept(MediaType.APPLICATION_JSON))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(3))
			.andExpect(jsonPath("$[*].nodeId").value(
				org.hamcrest.Matchers.containsInAnyOrder(ativo, background, revogado)))
			.andExpect(jsonPath("$[?(@.nodeId == '" + ativo + "')].availability").value("ACTIVE"))
			.andExpect(jsonPath("$[?(@.nodeId == '" + background + "')].availability")
				.value("BACKGROUND"))
			.andExpect(jsonPath("$[?(@.nodeId == '" + revogado + "')].availability").value("REVOKED"));
	}

	@Test
	void descricaoDevolveSomenteAtivos() throws Exception {
		var ativo = inserirBrowser("ativo", NodeStatus.ACTIVE, Instant.now(), "dono_a");
		var background = inserirBrowser("background", NodeStatus.ACTIVE,
			Instant.now().minusSeconds(300), "dono_b");
		var suspenso = inserirBrowser("suspenso", NodeStatus.SUSPENDED, Instant.now(), "dono_c");

		var token = sessaoAdmin();

		mockMvc.perform(get("/admin/network/browsers/discoverable")
				.header("X-Session-Token", token)
				.accept(MediaType.APPLICATION_JSON))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(1))
			.andExpect(jsonPath("$[0].nodeId").value(ativo))
			.andExpect(jsonPath("$[0].availability").value("ACTIVE"));
	}

	@Test
	void semSessaoDeAdminRecusa() throws Exception {
		inserirBrowser("ativo", NodeStatus.ACTIVE, Instant.now(), "dono_a");

		mockMvc.perform(get("/admin/network/browsers")
				.accept(MediaType.APPLICATION_JSON))
			.andExpect(status().isUnauthorized());
	}

	@Test
	void naoMisturaNohServidorNaListagem() throws Exception {
		String servidorId = PREFIX + "servidor";
		jdbc.update(
			"insert into network_nodes (id, display_name, owner_user_id, status, node_kind, "
			+ "profiles, declared_cpu_cores, declared_memory_mb, declared_disk_mb, "
			+ "declared_bandwidth_mbps, config_version, config_issued_at, created_at) "
			+ "values (?, ?, ?, ?, 'SERVER', '', 4, 8192, 50000, 1000, 1, ?, ?)",
			servidorId, "Servidor", "dono_a", NodeStatus.ACTIVE.name(),
			Instant.now().toString(), Instant.now().toString());

		var token = sessaoAdmin();

		mockMvc.perform(get("/admin/network/browsers")
				.header("X-Session-Token", token)
				.accept(MediaType.APPLICATION_JSON))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(0));
	}

	@Test
	void suspendeERetorna() throws Exception {
		var id = inserirBrowser("susp", NodeStatus.ACTIVE, Instant.now(), "dono_a");
		var token = sessaoAdmin();

		mockMvc.perform(post("/admin/network/browsers/" + id + "/suspend")
				.header("X-Session-Token", token)
				.accept(MediaType.APPLICATION_JSON))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.nodeId").value(id))
			.andExpect(jsonPath("$.status").value("SUSPENDED"))
			.andExpect(jsonPath("$.availability").value("OFFLINE"));

		assertThat(nodeRepository.findById(id).orElseThrow().status()).isEqualTo(NodeStatus.SUSPENDED);

		mockMvc.perform(post("/admin/network/browsers/" + id + "/resume")
				.header("X-Session-Token", token)
				.accept(MediaType.APPLICATION_JSON))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("ACTIVE"))
			.andExpect(jsonPath("$.availability").value("ACTIVE"));
	}

	@Test
	void colocaEmQuarentena() throws Exception {
		var id = inserirBrowser("quar", NodeStatus.ACTIVE, Instant.now(), "dono_a");
		var token = sessaoAdmin();
		var futuro = Instant.now().plusSeconds(3600);

		var body = Map.of("reason", "anomalia", "until", futuro.toString());

		mockMvc.perform(post("/admin/network/browsers/" + id + "/quarantine")
				.header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(body)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("QUARANTINED"))
			.andExpect(jsonPath("$.availability").value("OFFLINE"));
	}

	@Test
	void naoSuspendeNohQueNaoEhBrowser() throws Exception {
		String servidorId = PREFIX + "servidor";
		jdbc.update(
			"insert into network_nodes (id, display_name, owner_user_id, status, node_kind, "
			+ "profiles, declared_cpu_cores, declared_memory_mb, declared_disk_mb, "
			+ "declared_bandwidth_mbps, config_version, config_issued_at, created_at) "
			+ "values (?, ?, ?, ?, 'SERVER', '', 4, 8192, 50000, 1000, 1, ?, ?)",
			servidorId, "Servidor", "dono_a", NodeStatus.ACTIVE.name(),
			Instant.now().toString(), Instant.now().toString());

		var token = sessaoAdmin();

		mockMvc.perform(post("/admin/network/browsers/" + servidorId + "/suspend")
				.header("X-Session-Token", token)
				.accept(MediaType.APPLICATION_JSON))
			.andExpect(status().isNotFound());
	}
}
