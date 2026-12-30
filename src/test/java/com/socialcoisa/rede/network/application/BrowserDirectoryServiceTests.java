package com.socialcoisa.rede.network.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import com.socialcoisa.rede.network.application.BrowserDirectoryService.BrowserDirectoryEntry;
import com.socialcoisa.rede.network.application.port.out.NetworkNodeRepository;
import com.socialcoisa.rede.network.domain.NodeStatus;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Etapa E da rede cooperativa: diretório e disponibilidade de nós BROWSER.
 *
 * <p>O que está travado aqui: o diretório lista navegadores com disponibilidade classificada
 * (ativa/background/offline/revogada) separada da capacidade declarada; o admin pode suspender,
 * retomar e colocar em quarentena; e o endpoint de descoberta devolve só quem está ativo.</p>
 *
 * <p>Todos os IDs de teste usam um prefixo único ({@code PREFIX}) para não contaminar o banco H2
 * compartilhado entre classes de teste (regra do AGENTS.md: nunca afirmar contagem global).</p>
 */
@SpringBootTest
class BrowserDirectoryServiceTests {

	private static final String PREFIX = "dir_browser_" + UUID.randomUUID().toString().substring(0, 8) + "_";
	private static final String OWNER = "user_dir_e";

	@Autowired
	private BrowserDirectoryService directory;

	@Autowired
	private NetworkNodeRepository nodeRepository;

	@Autowired
	private JdbcTemplate jdbc;

	@BeforeEach
	void setUp() {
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

	@Test
	void listaNavegadoresComDisponibilidadeClassificada() {
		var ativo = inserirBrowser("ativo", NodeStatus.ACTIVE, Instant.now(), "dono_a");
		var background = inserirBrowser("background", NodeStatus.ACTIVE,
			Instant.now().minusSeconds(300), "dono_b");
		var suspenso = inserirBrowser("suspenso", NodeStatus.SUSPENDED, Instant.now(), OWNER);
		var revogado = inserirBrowser("revogado", NodeStatus.REVOKED, Instant.now(), OWNER);

		var lista = directory.list(10);

		assertThat(lista).extracting(BrowserDirectoryEntry::nodeId)
			.containsExactlyInAnyOrder(ativo, background, suspenso, revogado);

		assertThat(lista.stream().filter(e -> e.nodeId().equals(ativo)).findFirst()
			.get().availability()).isEqualTo("ACTIVE");
		assertThat(lista.stream().filter(e -> e.nodeId().equals(background)).findFirst()
			.get().availability()).isEqualTo("BACKGROUND");
		assertThat(lista.stream().filter(e -> e.nodeId().equals(suspenso)).findFirst()
			.get().availability()).isEqualTo("OFFLINE");
		assertThat(lista.stream().filter(e -> e.nodeId().equals(revogado)).findFirst()
			.get().availability()).isEqualTo("REVOKED");
	}

	@Test
	void descricaoDevolveSomenteNavegadoresAtivos() {
		var ativo = inserirBrowser("ativo", NodeStatus.ACTIVE, Instant.now(), "dono_a");
		var background = inserirBrowser("background", NodeStatus.ACTIVE,
			Instant.now().minusSeconds(300), "dono_b");
		var suspenso = inserirBrowser("suspenso", NodeStatus.SUSPENDED, Instant.now(), OWNER);
		var outroDono = inserirBrowser("outro", NodeStatus.ACTIVE, Instant.now(), "outro");

		var ativos = directory.discoverable();

		assertThat(ativos).extracting(BrowserDirectoryEntry::nodeId)
			.containsExactlyInAnyOrder(ativo, outroDono);
		assertThat(ativos).extracting(BrowserDirectoryEntry::nodeId)
			.doesNotContain(background, suspenso);
	}

	@Test
	void adminSuspendeERetornaNavegador() {
		var id = inserirBrowser("susp", NodeStatus.ACTIVE, Instant.now(), OWNER);

		var resultado = directory.suspend(id, OWNER);

		assertThat(resultado.nodeId()).isEqualTo(id);
		assertThat(resultado.status()).isEqualTo("SUSPENDED");
		assertThat(resultado.availability()).isEqualTo("OFFLINE");

		var atualizado = nodeRepository.findById(id).orElseThrow();
		assertThat(atualizado.status()).isEqualTo(NodeStatus.SUSPENDED);
	}

	@Test
	void adminRetornaNavegadorSuspenso() {
		var id = inserirBrowser("ret", NodeStatus.SUSPENDED, Instant.now(), OWNER);

		var resultado = directory.resume(id, OWNER);

		assertThat(resultado.status()).isEqualTo("ACTIVE");
		assertThat(resultado.availability()).isEqualTo("ACTIVE");
	}

	@Test
	void adminColocaNavegadorEmQuarentena() {
		var id = inserirBrowser("quar", NodeStatus.ACTIVE, Instant.now(), OWNER);
		var futuro = Instant.now().plusSeconds(3600);

		var resultado = directory.quarantine(id, "anomalia detectada", futuro, OWNER);

		assertThat(resultado.status()).isEqualTo("QUARANTINED");
		assertThat(resultado.availability()).isEqualTo("OFFLINE");
		assertThat(resultado.nodeId()).isEqualTo(id);
	}

	@Test
	void naoSuspendeNavegadorRevogado() {
		var id = inserirBrowser("rev", NodeStatus.REVOKED, Instant.now(), OWNER);

		var ex = assertThrows(ApiException.class, () -> {
			directory.suspend(id, OWNER);
		});
		assertThat(ex.status()).isEqualTo(409);
		assertThat(ex.code()).isEqualTo("BROWSER_NODE_REVOKED");
	}

	@Test
	void naoRetornaNavegadorQueNaoEstaSuspenso() {
		var id = inserirBrowser("ativo", NodeStatus.ACTIVE, Instant.now(), OWNER);

		var ex = assertThrows(ApiException.class, () -> {
			directory.resume(id, OWNER);
		});
		assertThat(ex.status()).isEqualTo(409);
		assertThat(ex.code()).isEqualTo("BROWSER_NOT_SUSPENDED");
	}

	@Test
	void paginaRespeitaTeto() {
		inserirBrowser("1", NodeStatus.ACTIVE, Instant.now(), OWNER);
		inserirBrowser("2", NodeStatus.ACTIVE, Instant.now(), OWNER);
		inserirBrowser("3", NodeStatus.ACTIVE, Instant.now(), OWNER);

		var lista = directory.list(2);

		assertThat(lista).hasSize(2);
	}

	@Test
	void navegadorDeOutroDonoApareceNaListagemDoAdmin() {
		var id = inserirBrowser("outro", NodeStatus.ACTIVE, Instant.now(), "outro_dono");

		var lista = directory.list(10);

		assertThat(lista).extracting(BrowserDirectoryEntry::nodeId).contains(id);
		assertThat(lista).extracting(BrowserDirectoryEntry::ownerUserId)
			.contains("outro_dono");
	}
}
