package com.socialcoisa.rede.network.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.socialcoisa.rede.network.application.NetworkModeService;
import com.socialcoisa.rede.network.application.NetworkTaskService;
import com.socialcoisa.rede.network.domain.DataClass;
import com.socialcoisa.rede.network.domain.NetworkMode;
import com.socialcoisa.rede.network.domain.NetworkTask;
import com.socialcoisa.rede.network.domain.TaskType;
import com.socialcoisa.rede.shared.web.TestAuthHelper;
import com.socialcoisa.rede.shared.web.TestDatabase;

import tools.jackson.databind.ObjectMapper;

/**
 * Fase 4, modos operacionais: o modo deixou de ser um enum sem leitor.
 *
 * <p>Cada teste fixa um jeito de errar que a contingência do doc 06 promete evitar:</p>
 * <ul>
 * <li>{@code DEGRADED}/{@code EMERGENCY} só existiam no enum — nenhuma rota os acionava;</li>
 * <li>o nó não sabia o modo, então executaria no escuro durante um incidente;</li>
 * <li>o modo não mudava nada no despacho, então "tarefas adiadas" era narrativa;</li>
 * <li>{@code RECOVERY} sem fim viraria modo esquecido, com a fila pela metade para sempre;</li>
 * <li>a automação não pode desfazer a decisão humana de um incidente.</li>
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
class NetworkModesTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbc;
	@Autowired
	private com.socialcoisa.rede.network.application.NetworkAlertHistoryService history;

	@Autowired
	private NetworkTaskService tasks;

	@Autowired
	private NetworkModeService modes;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
		jdbc.update("delete from network_tasks");
		// A divergência de OUTRA classe do mesmo H2 deixaria a rede DEGRADED aqui: modo e painel
		// passariam a medir o cenário alheio, na ordem em que a suíte rodou.
		jdbc.update("delete from network_content_snapshots where divergence_reason is not null");
		jdbc.update("delete from network_state");
		// O histórico de alertas é estado GLOBAL medido por varredura: deixado por outro caso desta
		// classe, ele apareceria nos abertos do caso do histórico (o `open` é da rede, não do nó).
		jdbc.update("delete from network_alert_history");
		jdbc.update("delete from network_alert_scan");
		jdbc.update("delete from network_node_keys");
		jdbc.update("delete from network_provision_tokens");
		jdbc.update("delete from network_nodes");
		// Só as linhas de modo: outras classes também auditam, e estas são as únicas com este alvo.
		jdbc.update("delete from audit_logs where target_id = 'global' and action like 'NETWORK_MODE_%'");
		// A divergência de conteúdo de outro teste desta classe (mesma base H2) degradaria a rede
		// aqui: com causa comum, o relógio de vida e a capacidade não são o que está em prova.
		jdbc.update("delete from network_content_snapshots where content_id = 'div-1'");
	}

	// ---------------------------------------------------------------- acionamento humano

	@Test
	void adminDeclaraEmergencyEAuditoriaGuardaOMotivoEOModoAnterior() throws Exception {
		var admin = adminSession();

		mockMvc
			.perform(post("/admin/network/mode").header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(
					Map.of("mode", "EMERGENCY", "reason", "banco principal fora as 14h"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.mode").value("EMERGENCY"))
			.andExpect(jsonPath("$.acceptsNewTasks").value(false));

		assertThat(modes.current()).isEqualTo(NetworkMode.EMERGENCY);
		String metadata = jdbc.queryForObject(
			"select metadata from audit_logs where action = 'NETWORK_MODE_EMERGENCY' and target_id = 'global'",
			String.class);
		assertThat(metadata).contains("\"from\":\"NORMAL\"").contains("banco principal fora");
	}

	/**
	 * Divergência de conteúdo medida deixa a rede {@code DEGRADED} pelo cálculo automático — sem o
	 * humano declarar, sem adivinhar.
	 *
	 * <p><b>Antes:</b> o painel mostrava a divergência, a captura parada, e o modo continuava
	 * {@code NORMAL}: as duas causas que o Control Plane <b>mede</b> do brief §12 não chegavam ao
	 * modo (ciclo 156). O dado plantado é o mínimo que a contagem de divergentes lê
	 * ({@code divergence_reason} não nulo num snapshot).</p>
	 */
	@Test
	void divergenciaDeConteudoDeixaARedeDegradadaSemDecisaoHumana() {
		jdbc.update("""
			insert into network_content_snapshots (node_id, content_type, content_id, source_version,
				content_hash, synced_at, checked_at, divergence_reason, divergence_at)
			values (?, 'USER_PROFILE', 'div-1', 4, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP,
				'CONTENT_STALE', CURRENT_TIMESTAMP)
			""", snapshotNodeId(), "a".repeat(64));

		assertThat(modes.evaluate()).isEqualTo(NetworkMode.DEGRADED);
		// A transição tem de DURAR: devolvê-la só no retorno deixaria a próxima leitura (o despacho,
		// o nó, o painel) em NORMAL com a divergência ainda no banco.
		assertThat(modes.current()).isEqualTo(NetworkMode.DEGRADED);
		assertThat(NetworkMode.DEGRADED.dispatchAllowed()).isFalse();
		// E o motivo gravado é a evidência medida, registrado na auditoria como as outras transições.
		assertThat(jdbc.queryForObject("select reason from network_state", String.class))
			.isEqualTo("evidencia=DATA_DIVERGENCE");
		assertThat(jdbc.queryForObject(
			"select count(*) from audit_logs where action = 'NETWORK_MODE_DEGRADED' and target_id = 'global'",
			Long.class)).isPositive();
	}

	/**
	 * Carga e evidência no MESMO passo: a rede entra em {@code HIGH_LOAD} pela fila e a divergência
	 * medida tem de ser gravada, não só devolvida. Era o cruzamento que escapava — a guarda antiga
	 * gravava o {@code DEGRADED} só quando {@code next == current}, então a transição por carga
	 * deixava o modo em {@code HIGH_LOAD} e a próxima leitura não via a degradação.
	 */
	@Test
	void cargaEEvidenciaNoMesmoPassoGravamODegradado() throws Exception {
		jdbc.update("insert into network_content_snapshots (node_id, content_type, content_id, source_version, "
			+ "content_hash, synced_at, checked_at, divergence_reason, divergence_at) "
			+ "values (?, 'USER_PROFILE', 'div-carga', 2, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, "
			+ "'CONTENT_STALE', CURRENT_TIMESTAMP)", snapshotNodeId(), "b".repeat(64));
		// Nó com uma vaga e fila acima do limiar de entrada: parte de NORMAL e cruza para HIGH_LOAD
		// neste mesmo evaluate, com a divergência já contada.
		var admin = adminSession();
		Node node = activeNode(admin.token(), "no-carga", List.of("NODE_LOCAL"), 1);
		mockMvc
			.perform(post("/network/nodes/heartbeat").header("X-Node-Id", node.id())
				.header("X-Node-Key", node.key()).contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("runtimeVersion", "0.1.0", "observed",
					Map.of("cpuPercent", 5.0, "memoryMb", 1024, "runningTasks", 0)))))
			.andExpect(status().isOk());
		enqueue("carga", 5);

		// O retorno e o que ficou gravado têm de concordar: DEGRADED nos dois.
		assertThat(modes.evaluate()).isEqualTo(NetworkMode.DEGRADED);
		assertThat(modes.current()).isEqualTo(NetworkMode.DEGRADED);
		assertThat(jdbc.queryForObject("select reason from network_state", String.class))
			.isEqualTo("evidencia=DATA_DIVERGENCE");
		jdbc.update("delete from network_content_snapshots where content_id = 'div-carga'");
		jdbc.update("delete from network_tasks where id like 'carga-%'");
	}

	/**
	 * Sem divergência e sem captura exigida, a automação não inventa degradação: o modo medido
	 * (aqui {@code NORMAL}) continua, e a rede não fica degradada pela suíte inteira.
	 */
	@Test
	void semEvidenciaARedeContinuaNoModoMedido() {
		jdbc.update("delete from network_content_snapshots where content_id = 'div-1'");
		assertThat(modes.evaluate()).isEqualTo(NetworkMode.NORMAL);
		assertThat(modes.current()).isEqualTo(NetworkMode.NORMAL);
	}

	private String snapshotNodeId() {
		jdbc.update("insert into network_nodes (id, display_name, owner_user_id, status, profiles, "
			+ "declared_cpu_cores, declared_memory_mb, declared_disk_mb, declared_bandwidth_mbps, "
			+ "created_at) values ('nd_divmod', 'divergente', 'owner-divmod', 'ACTIVE', 'WORKER', "
			+ "4, 8192, 51200, 100, CURRENT_TIMESTAMP)");
		return "nd_divmod";
	}

	@Test
	void motivoComAspasNaoQuebraOMetadataDaAuditoria() throws Exception {
		var admin = adminSession();

		mockMvc
			.perform(post("/admin/network/mode").header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(
					Map.of("mode", "DEGRADED", "reason", "S3 responde \"503\" intermitente"))))
			.andExpect(status().isOk());

		String metadata = jdbc.queryForObject(
			"select metadata from audit_logs where action = 'NETWORK_MODE_DEGRADED' and target_id = 'global'",
			String.class);
		// O metadata é JSON: se as aspas não fossem escapadas, isto não seria parseável.
		assertThat(objectMapper.readTree(metadata).get("reason").asString()).contains("503");
	}

	@Test
	void transicaoManualSemMotivoERecusada() throws Exception {
		var admin = adminSession();

		mockMvc
			.perform(post("/admin/network/mode").header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("mode", "EMERGENCY", "reason", "   "))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("NETWORK_MODE_REASON_REQUIRED"));

		assertThat(modes.current()).isEqualTo(NetworkMode.NORMAL);
	}

	@Test
	void normalEHighLoadNaoSaoAcionaveisAMao() throws Exception {
		var admin = adminSession();

		mockMvc
			.perform(post("/admin/network/mode").header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("mode", "NORMAL", "reason", "porque sim"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("NETWORK_MODE_NOT_MANUAL"));
	}

	@Test
	void modoDesconhecidoERecusado() throws Exception {
		var admin = adminSession();

		mockMvc
			.perform(post("/admin/network/mode").header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("mode", "PANICO", "reason", "teste"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("NETWORK_MODE_UNKNOWN"));
	}

	@Test
	void membroComumNaoDeclaraModo() throws Exception {
		var member = auth.authenticate("net_mode_member");

		mockMvc
			.perform(post("/admin/network/mode").header("X-Session-Token", member.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("mode", "EMERGENCY", "reason", "teste"))))
			.andExpect(status().isForbidden());

		mockMvc.perform(get("/admin/network/mode").header("X-Session-Token", member.token()))
			.andExpect(status().isForbidden());
		assertThat(modes.current()).isEqualTo(NetworkMode.NORMAL);
	}

	// ---------------------------------------------------------------- efeito no despacho

	@Test
	void emergencyParaODespachoMasNaoDerrubaOTrabalhoEmAndamento() throws Exception {
		var admin = adminSession();
		Node node = activeNode(admin.token(), "no-a", List.of("NODE_WORKER"));
		NetworkTask running = tasks.enqueue(new NetworkTaskService.EnqueueCommand(TaskType.ASYNC_JOB,
			"job-em-curso", "{}", DataClass.PUBLIC, null));
		assertThat(tasks.dispatchPending()).isEqualTo(1);
		assertThat(assignedNode(running.id())).isEqualTo(node.id());

		modes.declare(admin.userId(), NetworkMode.EMERGENCY, "infra principal fora");

		NetworkTask queued = tasks.enqueue(new NetworkTaskService.EnqueueCommand(TaskType.ASYNC_JOB,
			"job-na-fila", "{}", DataClass.PUBLIC, null));
		assertThat(tasks.dispatchPending()).isZero();
		assertThat(statusOf(queued.id())).isEqualTo("PENDING");

		// A tarefa em curso continua sendo do nó: parar o despacho não é cancelar o que já roda.
		assertThat(statusOf(running.id())).isEqualTo("DISPATCHED");
		assertThat(assignedNode(running.id())).isEqualTo(node.id());
	}

	@Test
	void degradadoAdiaTarefaNova() throws Exception {
		var admin = adminSession();
		activeNode(admin.token(), "no-a", List.of("NODE_WORKER"));
		modes.declare(admin.userId(), NetworkMode.DEGRADED, "dependencia critica instavel");

		NetworkTask queued = tasks.enqueue(new NetworkTaskService.EnqueueCommand(TaskType.ASYNC_JOB,
			"job-degradado", "{}", DataClass.PUBLIC, null));
		assertThat(tasks.dispatchPending()).isZero();
		assertThat(statusOf(queued.id())).isEqualTo("PENDING");
	}

	@Test
	void recuperacaoDespachaPelaMetadeEDepoisONumeroDevolveNormal() throws Exception {
		var admin = adminSession();
		// Capacidade escolhida para o tema deste teste ser o freio do modo, e não a vaga do nó: com
		// quatro núcleos a fila esbarraria no limite de concorrência (quatro por rodada) e nunca se
		// mediria a metade do teto. Sessenta e quatro vagas ficam acima do teto de varredura e
		// mantêm a fila (35) acima do limiar de saída depois da primeira rodada de 25; os claims ainda
		// não observados pelo heartbeat descontam vaga, então a rodada NORMAL ganha um segundo nó para
		// medir o teto cheio de 50 sem esbarrar na capacidade do primeiro.
		Node node = activeNode(admin.token(), "no-local-1", List.of("NODE_LOCAL"), 64);
		enqueue("rec", 60);

		modes.declare(admin.userId(), NetworkMode.RECOVERY, "voltando do incidente");
		// RECOVERY despacha metade do teto: retomar com a fila inteira é repetir o pico.
		assertThat(tasks.dispatchPending()).isEqualTo(NetworkTaskService.SCAN_LIMIT / 2);

		// Com a fila ainda acima do limiar de saída (35 pendentes contra 39 vagas reais), a
		// recuperação continua: sair cedo seria repetir o pico no meio dele.
		assertThat(modes.evaluate()).isEqualTo(NetworkMode.RECOVERY);

		// Segunda rodada de RECOVERY, e aí o número fecha o ciclo sozinho — sem ninguém declarar
		// NORMAL, que aliás não é acionável à mão. O nó devolve o heartbeat com 10 em execução (os
		// 50 claims anteriores ficam representados por esse número e as 54 vagas restantes dão razão
		// 10/54 abaixo do limiar de saída).
		assertThat(tasks.dispatchPending()).isEqualTo(NetworkTaskService.SCAN_LIMIT / 2);
		jdbc.update("update network_nodes set last_seen_at = ?, observed_running_tasks = 10 where id = ?",
			Timestamp.from(Instant.now().plusSeconds(1)), node.id());
		assertThat(modes.evaluate()).isEqualTo(NetworkMode.NORMAL);

		// Em NORMAL a varredura volta ao teto cheio.
		enqueue("nrm", NetworkTaskService.SCAN_LIMIT);
		assertThat(tasks.dispatchPending()).isEqualTo(NetworkTaskService.SCAN_LIMIT);
	}

	@Test
	void highLoadQuandoAFilaTemTipoQueNenhumNoConsegueExecutar() throws Exception {
		var admin = adminSession();
		// Há 4 vagas no nó WORKER, mas nenhuma para MEDIA_TRANSCODE: 2 tarefas de mídia não podem
		// ser atendidas. Contar as vagas do worker daria razão 2/4 = 0.5 e deixaria NORMAL.
		activeNode(admin.token(), "no-worker", List.of("NODE_WORKER"), 4);
		for (int i = 0; i < 2; i++) {
			tasks.enqueue(new NetworkTaskService.EnqueueCommand(TaskType.MEDIA_TRANSCODE, "capacidade-midia-" + i,
				"{}", DataClass.PUBLIC, null));
		}

		assertThat(modes.evaluate()).isEqualTo(NetworkMode.HIGH_LOAD);
		String reason = jdbc.queryForObject("select reason from network_state where id = 'global'", String.class);
		assertThat(reason).contains("vagas=0");
	}

	@Test
	void capacidadeDoModoUsaSoNosCapazesParaOTipoPendente() throws Exception {
		var admin = adminSession();
		activeNode(admin.token(), "no-media-capaz", List.of("NODE_MEDIA"), 4);
		// Nó com perfil de mídia, mas que declarou não conseguir executar o tipo: não conta vaga.
		Node incapaz = activeNode(admin.token(), "no-media-incapaz", List.of("NODE_MEDIA"), 4);
		jdbc.update("update network_nodes set executor_task_types = '[]' where id = ?", incapaz.id());
		for (int i = 0; i < 6; i++) {
			tasks.enqueue(new NetworkTaskService.EnqueueCommand(TaskType.MEDIA_TRANSCODE, "capacidade-media-ok-" + i,
				"{}", DataClass.PUBLIC, null));
		}

		// 6 pendentes sobre as 4 vagas do único nó capaz => razão 1.5, HIGH_LOAD. Contar as 4 vagas do
		// nó incapaz daria 8 e deixaria a razão 0.75 em NORMAL.
		assertThat(modes.evaluate()).isEqualTo(NetworkMode.HIGH_LOAD);
		String reason = jdbc.queryForObject("select reason from network_state where id = 'global'", String.class);
		assertThat(reason).contains("vagas=4");
	}

	@Test
	void capacidadePorClasseDeDadoSoContaNosQueAceitamAClasse() throws Exception {
		var admin = adminSession();
		activeNode(admin.token(), "no-local-classe", List.of("NODE_LOCAL"), 4);
		activeNode(admin.token(), "no-worker-publico", List.of("NODE_WORKER"), 4);
		for (int i = 0; i < 6; i++) {
			tasks.enqueue(new NetworkTaskService.EnqueueCommand(TaskType.ASYNC_JOB, "capacidade-interna-" + i,
				"{}", DataClass.INTERNAL, null));
		}

		// INTERNAL só sai para NODE_LOCAL: as 4 vagas do worker público não podem atender a fila.
		// Contar as 8 vagas daria razão 6/8 = 0.75 e deixaria NORMAL indevidamente.
		assertThat(modes.evaluate()).isEqualTo(NetworkMode.HIGH_LOAD);
		String reason = jdbc.queryForObject("select reason from network_state where id = 'global'", String.class);
		assertThat(reason).contains("vagas=4");

		mockMvc.perform(get("/admin/network/mode/capacity").header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.freeSlots").value(8))
			.andExpect(jsonPath("$.effective").value(4))
			.andExpect(jsonPath("$.pending").value(6))
			.andExpect(jsonPath("$.byDataClass[2].dataClass").value("INTERNAL"))
			.andExpect(jsonPath("$.byDataClass[2].capableNodes").value(1))
			.andExpect(jsonPath("$.byDataClass[2].freeSlots").value(4))
			.andExpect(jsonPath("$.byDataClass[2].pending").value(6))
			.andExpect(jsonPath("$.byDataClass[2].effective").value(4))
			.andExpect(jsonPath("$.byDataClass[0].dataClass").value("PUBLIC"))
			.andExpect(jsonPath("$.byDataClass[0].freeSlots").value(8))
			.andExpect(jsonPath("$.demand[0].type").value("ASYNC_JOB"))
			.andExpect(jsonPath("$.demand[0].dataClass").value("INTERNAL"))
			.andExpect(jsonPath("$.demand[0].pending").value(6));
	}

	@Test
	void highLoadQuandoAClassePendenteNaoTemNoElegivel() throws Exception {
		var admin = adminSession();
		activeNode(admin.token(), "no-worker-publico", List.of("NODE_WORKER"), 4);
		tasks.enqueue(new NetworkTaskService.EnqueueCommand(TaskType.ASYNC_JOB, "capacidade-pessoal", "{}",
			DataClass.PERSONAL, null));

		// Há 4 vagas no worker, mas PERSONAL não pode sair da infraestrutura própria: nenhum nó
		// aceita a classe, então a capacidade efetiva é zero e a rede entra em HIGH_LOAD.
		assertThat(modes.evaluate()).isEqualTo(NetworkMode.HIGH_LOAD);
		String reason = jdbc.queryForObject("select reason from network_state where id = 'global'", String.class);
		assertThat(reason).contains("vagas=0");

		mockMvc.perform(get("/admin/network/mode/capacity").header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.freeSlots").value(4))
			.andExpect(jsonPath("$.effective").value(0))
			.andExpect(jsonPath("$.byDataClass[3].dataClass").value("PERSONAL"))
			.andExpect(jsonPath("$.byDataClass[3].freeSlots").value(0))
			.andExpect(jsonPath("$.byDataClass[3].effective").value(0))
			.andExpect(jsonPath("$.byDataClass[3].pending").value(1));
	}

	@Test
	void painelExpoeCapacidadeEfetivaPorClasse() throws Exception {
		var admin = adminSession();
		activeNode(admin.token(), "no-local-painel", List.of("NODE_LOCAL"), 4);
		activeNode(admin.token(), "no-worker-painel", List.of("NODE_WORKER"), 4);

		// Sem fila, a capacidade efetiva é a soma das vagas (8); a classe que não pode sair da
		// infraestrutura própria só enxerga as 4 vagas do nó local.
		var body = dashboard(admin.token());
		assertThat(body.get("effectiveCapacity").get("freeSlots").asLong()).isEqualTo(8);
		assertThat(body.get("effectiveCapacity").get("effective").asLong()).isEqualTo(8);
		assertThat(body.get("effectiveCapacity").get("byDataClass").get(2).get("dataClass").asString())
			.isEqualTo("INTERNAL");
		assertThat(body.get("effectiveCapacity").get("byDataClass").get(2).get("freeSlots").asLong()).isEqualTo(4);
		assertThat(body.get("effectiveCapacity").get("byDataClass").get(2).get("effective").asLong()).isEqualTo(4);

		var member = auth.authenticate("net_mode_member");
		mockMvc.perform(get("/admin/network/mode/capacity").header("X-Session-Token", member.token()))
			.andExpect(status().isForbidden());
	}

	@Test
	void highLoadConsideraVagasComprometidasPorClaimsAindaNaoReportados() throws Exception {
		var admin = adminSession();
		activeNode(admin.token(), "no-claims", List.of("NODE_LOCAL"), 4);
		enqueue("claims", 6);
		assertThat(tasks.dispatchPending()).isEqualTo(4);

		// 4 claims vivos consumiram as 4 vagas; sobram 2 pendentes e nenhuma vaga real. O heartbeat
		// ainda diz zero em execução (os claims são posteriores a ele), então contar só o heartbeat
		// veria razão 2/4 e deixaria a rede em NORMAL.
		assertThat(modes.evaluate()).isEqualTo(NetworkMode.HIGH_LOAD);
		String reason = jdbc.queryForObject("select reason from network_state where id = 'global'", String.class);
		assertThat(reason).contains("vagas=0");
	}

	@Test
	void normalDespachaOTetoInteiroDaVarredura() throws Exception {
		var admin = adminSession();
		activeNode(admin.token(), "no-normal", List.of("NODE_LOCAL"), NetworkTaskService.SCAN_LIMIT * 2);
		enqueue("nrm", NetworkTaskService.SCAN_LIMIT);
		// Sem linha de estado o modo é NORMAL: o freio só existe em RECOVERY/DEGRADED/EMERGENCY.
		assertThat(tasks.dispatchPending()).isEqualTo(NetworkTaskService.SCAN_LIMIT);
	}

	@Test
	void recuperacaoTerminaPorNumeroSemNinguemEncerrar() throws Exception {
		jdbc.update("delete from network_tasks");
		jdbc.update("insert into network_state (id, mode, reason, since) values ('global', 'RECOVERY', ?, ?)",
			"manual", java.sql.Timestamp.from(Instant.now()));

		// Fila vazia e capacidade > 0: a razão é 0, abaixo do limiar de saída.
		assertThat(modes.evaluate()).isEqualTo(NetworkMode.NORMAL);
	}

	@Test
	void automacaoNaoDesfazEmergencia() throws Exception {
		jdbc.update("insert into network_state (id, mode, reason, since) values ('global', 'EMERGENCY', ?, ?)",
			"manual", java.sql.Timestamp.from(Instant.now()));

		// Mesmo com a fila vazia (razão 0, que sairia de RECOVERY), o modo de incidente fica.
		assertThat(modes.evaluate()).isEqualTo(NetworkMode.EMERGENCY);
	}

	// ---------------------------------------------------------------- o nó sabe o modo

	/**
	 * O nó no teto de memória declarado não é só excluído do despacho: ele também não conta vaga. Se
	 * contasse, a razão fila/vagas pareceria folgada e a rede demoraria a entrar em {@code HIGH_LOAD}
	 * com metade da capacidade de fato indisponível.
	 */
	@Test
	void noNoTetoDeMemoriaNaoContaVagaNaCapacidade() throws Exception {
		var admin = adminSession();
		Node node = activeNode(admin.token(), "no-cheio", List.of("NODE_LOCAL"), 1);
		// Um núcleo, uma vaga. O nó reporta 8192 MB de 8192 MB declarados: a vaga não existe.
		mockMvc
			.perform(post("/network/nodes/heartbeat").header("X-Node-Id", node.id())
				.header("X-Node-Key", node.key()).contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("runtimeVersion", "0.1.0", "observed",
					Map.of("cpuPercent", 5.0, "memoryMb", 8192, "memoryAvailableMb", 0, "runningTasks", 0)))))
			.andExpect(status().isOk());

		enqueue("mem", 2);
		assertThat(tasks.dispatchPending()).isZero();
		assertThat(modes.evaluate()).isEqualTo(NetworkMode.HIGH_LOAD);
	}

	@Test
	void heartbeatDevolveOModoEOFreioDoDespacho() throws Exception {
		var admin = adminSession();
		Node node = activeNode(admin.token(), "no-a", List.of("NODE_WORKER"));

		mockMvc
			.perform(post("/network/nodes/heartbeat").header("X-Node-Id", node.id())
				.header("X-Node-Key", node.key()).contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("runtimeVersion", "0.1.0"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.mode").value("NORMAL"))
			.andExpect(jsonPath("$.acceptTasks").value(true));

		modes.declare(admin.userId(), NetworkMode.EMERGENCY, "infra principal fora");

		mockMvc
			.perform(post("/network/nodes/heartbeat").header("X-Node-Id", node.id())
				.header("X-Node-Key", node.key()).contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("runtimeVersion", "0.1.0"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.mode").value("EMERGENCY"))
			.andExpect(jsonPath("$.acceptTasks").value(false));
	}

	// ---------------------------------------------------------------- dispersão quando não há quem faça

	/**
	 * §2.2 / §8.8 do brief: "o Master não deve absorver o que a réplica poderia fazer". Quando nenhum
	 * nó pode receber um tipo de trabalho e o Control Plane enfileira dele, o fato não pode existir
	 * só na contabilidade: vira alerta nomeado no painel, com o operador sabendo que a causa é
	 * uma, não duas.
	 *
	 * <p>Mede o estado <b>depois</b> do enfileiramento: com a fila vazia e nenhum nó, nada a alertar.
	 */
	@Test
	void trabalhoSemQuemFacaViraAlertaDoPainelEOOperadorSabeQueEleFicouNoMaster() throws Exception {
		var admin = adminSession();
		activeNode(admin.token(), "no-so-media", List.of("NODE_MEDIA"));

		assertThat(tasks.dispatchPending()).isZero();

		var antes = dashboard(admin.token());
		assertThat(antes.get("health").get("alertsTotal").asInt()).isZero();

		enqueue("sem-quem", 2);
		assertThat(tasks.dispatchPending()).isZero();

		var depois = dashboard(admin.token());
		var alertas = depois.get("health").get("alerts");
		assertThat(alertas.size()).isEqualTo(1);
		assertThat(alertas.get(0).get("code").asString()).isEqualTo("WORK_NO_TARGET");
		assertThat(alertas.get(0).get("reason").asString()).contains("ASYNC_JOB").contains("2");
		// O alerta não é do nó: ele descreve a rede. O campo que liga o alerta a alguém fica nulo.
		assertThat(alertas.get(0).get("nodeId").isNull()).isTrue();

		// Um nó capaz chega: a fila é absorvida e o alerta desaparece (não é estado congelado).
		Node worker = activeNode(admin.token(), "no-worker", List.of("NODE_WORKER"));
		heartbeat(worker);
		assertThat(tasks.dispatchPending()).isEqualTo(2);
		assertThat(dashboard(admin.token()).get("health").get("alertsTotal").asInt()).isZero();
	}

	// ---------------------------------------------------------------- o alerta diz o mesmo que o modo

	/**
	 * §8.8 "divergência de dados" e "falha de captura": o modo medido já vai para {@code DEGRADED}
	 * quando há divergência ou captura exigida e quebrada ({@code NetworkModeService#healthSignal}).
	 * O painel dizia o modo e NÃO dizia a causa — o operador via "DEGRADED" e ia procurar no lado
	 * da carga, que não tem nada a ver. O alerta `NETWORK_DEGRADED` carrega a evidência, e ele vem
	 * ANTES dos alertas de nó: a causa comum da rede não se esconde atrás de sintomas por nó.
	 */
	@Test
	void redeDegradadaPorEvidenciaViraAlertaComACausaEDepoisOsAlertasDeNo() throws Exception {
		var admin = adminSession();

		// Nenhuma divergência, nenhum nó: o painel não inventa alerta de degradação.
		assertThat(dashboard(admin.token()).get("health").get("alertsTotal").asInt()).isZero();

		// O cenário que o modo já mede: o nó reportou uma versão e a origem mostra outra — a
		// divergência que `ContentReconcileService#countDivergent` conta.
		Node mudo = activeNode(admin.token(), "no-mudo", List.of("NODE_LOCAL"));
		enqueue("fila", 1);
		jdbc.update("insert into network_content_snapshots "
			+ "(node_id, content_type, content_id, source_version, content_hash, synced_at, divergence_reason) "
			+ "values (?, 'POST', 'conteudo-xyz', 4, 'abc', current_timestamp, 'hash diverge')",
			mudo.id());
		assertThat(modes.evaluate()).isEqualTo(NetworkMode.DEGRADED);

		var alertas = dashboard(admin.token()).get("health").get("alerts");
		assertThat(alertas.get(0).get("code").asString()).isEqualTo("NETWORK_DIVERGED");
		assertThat(alertas.get(0).get("dimension").asString()).isEqualTo("APPLICATION");
		assertThat(alertas.get(0).get("reason").asString()).contains("1 agregado").contains("divergem");
		assertThat(alertas.get(0).get("nodeId").isNull()).isTrue();
		assertThat(alertas.get(0).get("severity").asInt()).isEqualTo(4);

		// O nó silencioso continua no quadro, atrás do alerta da rede: o painel não troca a causa
		// pelo sintoma. (Sem ele o teste acima não provaria a ordem.)
		mockMvc
			.perform(post("/network/nodes/heartbeat").header("X-Node-Id", mudo.id()).header("X-Node-Key", mudo.key())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("runtimeVersion", "0.1.0",
					"observed", Map.of("cpuPercent", 5.0, "runningTasks", 0)))))
			.andExpect(status().isOk());
		jdbc.update("update network_nodes set last_seen_at = timestampadd(second, -600, current_timestamp) "
			+ "where id = ?", mudo.id());
		// A tarefa da fila é limpa: com o nó silencioso ela não despacha, e o alerta dela
		// (`WORK_NO_TARGET`) é outro fato — este trecho mede a ordem entre a rede e o nó.
		jdbc.update("delete from network_tasks");
		alertas = dashboard(admin.token()).get("health").get("alerts");
		assertThat(alertas.get(0).get("code").asString()).isEqualTo("NETWORK_DIVERGED");
		assertThat(alertas.get(1).get("code").asString()).isEqualTo("NODE_SILENT");
	}

	// ---------------------------------------------------------------- o histórico pela rota

	/**
	 * §8.8, histórico de resolução pela rota real: duas varreduras do MESMO alerta viram uma linha no
	 * histórico (deduplicação), o admin fecha com motivo (auditado) e sem motivo é recusado, e a
	 * chave de um alerta que já não está aberto é 404 — "resolvi" um alerta inexistente é engano.
	 *
	 * <p>As regras de contagem e de resolução automática são do
	 * {@link com.socialcoisa.rede.network.application.NetworkAlertHistoryServiceTests}, que roda o
	 * banco de verdade; aqui se prova a porta HTTP.</p>
	 */
	@Test
	void historicoDedupPorVarreduraEResolucaoHumanaPelaRotaComMotivoObrigatorio() throws Exception {
		var admin = adminSession();
		// O nó sai do quadro de alertas por uma falta MEDIDA: quarentena nele, sem heartbeat. A
		// quarentena é decisão administrativa e o quadro diz isso — não é preciso quebrar o nó para
		// o histórico ter de onde fechar o alerta.
		Node no = activeNode(admin.token(), "no-no-historico", List.of("NODE_MEDIA"));
		jdbc.update("update network_nodes set quarantined_until = timestampadd(second, 600, current_timestamp), "
			+ "quarantine_reason = 'historico' where id = ?", no.id());
		jdbc.update("delete from network_tasks");
		history.runOnce();
		history.runOnce();

		var aberto = objectMapper.readTree(mockMvc
			.perform(get("/admin/network/nodes/alerts-history").header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString());
		assertThat(aberto.get("lastScanAt").isNull()).isFalse();
		// `open` é global: a lista pode trazer alertas deixados por outra classe de teste no mesmo
		// contexto (a suíte roda Java em classes que compartilham o H2). O que este caso prova é o
		// alerta DESTE nó — filtrar pelo sujeito é o mesmo que a tela faz por nó.
		tools.jackson.databind.JsonNode meu = null;
		for (var item : aberto.get("open")) {
			if (no.id().equals(item.get("subject").asString())) {
				meu = item;
			}
		}
		assertThat(meu).as("o alerta do nó no quadro").isNotNull();
		assertThat(meu.get("code").asString()).isEqualTo("NODE_QUARANTINED");
		assertThat(meu.get("occurrences").asInt()).isEqualTo(2);
		String chave = meu.get("key").asString();

		mockMvc
			.perform(post("/admin/network/nodes/alerts-history/" + chave + "/resolve").header("X-Session-Token",
				admin.token()).contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("ALERT_RESOLUTION_REASON_REQUIRED"));

		mockMvc
			.perform(post("/admin/network/nodes/alerts-history/" + chave + "/resolve").header("X-Session-Token",
				admin.token()).contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("note", "liberado do balanceamento com causa"))))
			.andExpect(status().isOk());

		assertThat(jdbc.queryForObject(
			"select count(*) from audit_logs where action = 'NETWORK_ALERT_RESOLVED' and target_id = ?",
			Long.class, chave)).isEqualTo(1L);
		var depois = objectMapper.readTree(mockMvc
			.perform(get("/admin/network/nodes/alerts-history").header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString());
		// O alerta DESTE nó sumiu dos abertos (a lista global pode ter os de outra classe, noutro nó).
		assertThat(depois.get("open").toString()).doesNotContain(chave);
		// O histórico do sujeito, pela rota: deduplicado por sujeito, com quem fechou e por quê.
		var doNo = objectMapper.readTree(mockMvc
			.perform(get("/admin/network/nodes/alerts-history").header("X-Session-Token", admin.token())
				.param("subject", no.id()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString());
		assertThat(doNo.get("entries").size()).isEqualTo(1);
		assertThat(doNo.get("entries").get(0).get("resolutionNote").asString())
			.isEqualTo("liberado do balanceamento com causa");
		assertThat(doNo.get("entries").get(0).get("resolvedBy").asString()).isNotEqualTo("auto: sem reaparecer");

		mockMvc
			.perform(post("/admin/network/nodes/alerts-history/" + chave + "/resolve").header("X-Session-Token",
				admin.token()).contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("note", "de novo"))))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("ALERT_NOT_OPEN"));
	}

	// ---------------------------------------------------------------- helpers

	private Node activeNode(String admin, String name, List<String> profiles) throws Exception {
		return activeNode(admin, name, profiles, 4);
	}

	private Node activeNode(String admin, String name, List<String> profiles, int cpuCores) throws Exception {
		var tokenResult = mockMvc
			.perform(post("/admin/network/nodes/provision-token").header("X-Session-Token", admin)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(
					Map.of("displayName", name, "ownerUserId", "owner-" + name, "profiles", profiles))))
			.andExpect(status().isOk())
			.andReturn();
		String provisionToken = objectMapper.readTree(tokenResult.getResponse().getContentAsString())
			.get("token")
			.asString();

		var enrollResult = mockMvc
			.perform(post("/network/nodes/enroll").contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("provisionToken", provisionToken, "declared",
					Map.of("cpuCores", cpuCores, "memoryMb", 8192, "diskMb", 51200, "bandwidthMbps", 100)))))
			.andExpect(status().isOk())
			.andReturn();
		String nodeId = objectMapper.readTree(enrollResult.getResponse().getContentAsString()).get("nodeId")
			.asString();

		mockMvc.perform(post("/admin/network/nodes/" + nodeId + "/approve").header("X-Session-Token", admin))
			.andExpect(status().isOk());

		var keyResult = mockMvc
			.perform(post("/admin/network/nodes/" + nodeId + "/keys").header("X-Session-Token", admin))
			.andExpect(status().isOk())
			.andReturn();
		String key = objectMapper.readTree(keyResult.getResponse().getContentAsString()).get("apiKey").asString();

		Node node = new Node(nodeId, key);
		mockMvc
			.perform(post("/network/nodes/heartbeat").header("X-Node-Id", node.id())
				.header("X-Node-Key", node.key()).contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("runtimeVersion", "0.1.0", "observed",
					Map.of("cpuPercent", 5.0, "memoryMb", 1024, "memoryAvailableMb", 7168, "runningTasks", 0)))))
			.andExpect(status().isOk());
		return node;
	}

	private Session adminSession() throws Exception {
		var session = auth.authenticate("net_mode_admin");
		TestDatabase.setAdmin(session.userId());
		return new Session(session.token(), session.userId());
	}

	private tools.jackson.databind.JsonNode dashboard(String token) throws Exception {
		return objectMapper.readTree(mockMvc.perform(get("/admin/network/nodes/dashboard").header("X-Session-Token", token))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString());
	}

	private void heartbeat(Node node) throws Exception {
		mockMvc
			.perform(post("/network/nodes/heartbeat").header("X-Node-Id", node.id()).header("X-Node-Key", node.key())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("runtimeVersion", "0.1.0", "observed",
					Map.of("cpuPercent", 5.0, "runningTasks", 0)))))
			.andExpect(status().isOk());
	}

	private record Node(String id, String key) {
	}

	private record Session(String token, String userId) {
	}

	private void enqueue(String prefix, int count) {
		for (int i = 0; i < count; i++) {
			tasks.enqueue(new NetworkTaskService.EnqueueCommand(TaskType.ASYNC_JOB, prefix + "-" + i, "{}",
				DataClass.PUBLIC, null));
		}
	}

	private String assignedNode(String taskId) {
		return jdbc.queryForObject("select assigned_node_id from network_tasks where id = ?", String.class, taskId);
	}

	private String statusOf(String taskId) {
		return jdbc.queryForObject("select status from network_tasks where id = ?", String.class, taskId);
	}
}
