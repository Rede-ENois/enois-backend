package com.socialcoisa.rede.network.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import com.socialcoisa.rede.network.domain.DataClass;
import com.socialcoisa.rede.network.domain.NetworkTask;
import com.socialcoisa.rede.network.domain.TaskType;

/**
 * O despacho distribui pela carga medida de verdade: CPU, memória, disco e saúde entram na nota do
 * candidato, com peso conforme o tipo de tarefa, e disco livre zero só exclui quem grava disco.
 */
@SpringBootTest
class NetworkSchedulerLoadDistributionTests {

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private NetworkTaskService tasks;

	@BeforeEach
	void setUp() {
		jdbc.update("delete from network_tasks");
		jdbc.update("delete from network_state");
		jdbc.update("delete from network_node_keys");
		jdbc.update("delete from network_provision_tokens");
		jdbc.update("delete from network_nodes");
	}

	@Test
	void noComCpuMaisAltaPerdeMesmoLongeDoSaturado() {
		insertNode("nd_cpu_alta", "NODE_WORKER", 80.0, 1024, 25600L, 51200L, 500, 0);
		insertNode("nd_cpu_baixa", "NODE_WORKER", 20.0, 1024, 25600L, 51200L, 500, 0);

		NetworkTask task = job("load-cpu", TaskType.ASYNC_JOB);
		assertThat(tasks.dispatchPending()).isEqualTo(1);
		assertThat(assignedNode(task.id())).isEqualTo("nd_cpu_baixa");
	}

	@Test
	void noComMemoriaMaisOcupadaPerdeAntesDeChegarAoTeto() {
		insertNode("nd_mem_cheia", "NODE_WORKER", 20.0, 7600, 25600L, 51200L, 500, 0);
		insertNode("nd_mem_folga", "NODE_WORKER", 20.0, 1024, 25600L, 51200L, 500, 0);

		NetworkTask task = job("load-mem", TaskType.ASYNC_JOB);
		assertThat(tasks.dispatchPending()).isEqualTo(1);
		assertThat(assignedNode(task.id())).isEqualTo("nd_mem_folga");
	}

	@Test
	void pesoDoDiscoEscolheNoDiferenteParaArmazenamentoEDiferenteParaTarefaGenerica() {
		insertNode("nd_disco", "NODE_WORKER,NODE_STORAGE", 80.0, 1024, 9000L, 10000L, 500, 0);
		insertNode("nd_cpu", "NODE_WORKER,NODE_STORAGE", 10.0, 1024, 1000L, 10000L, 500, 0);

		NetworkTask generica = job("load-generica", TaskType.ASYNC_JOB);
		NetworkTask armazenamento = job("load-storage", TaskType.OBJECT_PUT);
		assertThat(tasks.dispatchPending()).isEqualTo(2);

		assertThat(assignedNode(generica.id())).isEqualTo("nd_cpu");
		assertThat(assignedNode(armazenamento.id())).isEqualTo("nd_disco");
	}

	@Test
	void falhasERecentLatenciaAltaReduzemPrioridadeDoNoSaudavel() {
		insertNode("nd_quase", "NODE_WORKER", 20.0, 1024, 25600L, 51200L, 20_000, 2);
		insertNode("nd_saudavel", "NODE_WORKER", 20.0, 1024, 25600L, 51200L, 500, 0);

		NetworkTask task = job("load-health", TaskType.ASYNC_JOB);
		assertThat(tasks.dispatchPending()).isEqualTo(1);
		assertThat(assignedNode(task.id())).isEqualTo("nd_saudavel");
	}

	@Test
	void discoCheioBarraTarefaQueGravaDiscoMasNaoTarefaGenerica() {
		insertNode("nd_sem_espaco", "NODE_WORKER,NODE_STORAGE", 10.0, 1024, 0L, 51200L, 500, 0);
		insertNode("nd_com_espaco", "NODE_WORKER,NODE_STORAGE", 80.0, 1024, 1024L, 51200L, 500, 0);

		NetworkTask armazenamento = job("load-disk", TaskType.OBJECT_PUT);
		assertThat(tasks.dispatchPending()).isEqualTo(1);
		assertThat(assignedNode(armazenamento.id())).isEqualTo("nd_com_espaco");

		NetworkTask generica = job("load-generica-2", TaskType.ASYNC_JOB);
		assertThat(tasks.dispatchPending()).isEqualTo(1);
		assertThat(assignedNode(generica.id())).isEqualTo("nd_sem_espaco");
	}

	@Test
	void rodadaSeguidaSemHeartbeatNaoMultiplicaAVagaJaDesignada() throws Exception {
		insertNode("nd_claims", "NODE_WORKER", 20.0, 1024, 25600L, 51200L, 500, 0);
		// Nó vivo (heartbeat antigo, mas dentro da janela): o último contato aconteceu antes das
		// designações que vamos fazer agora.
		jdbc.update("update network_nodes set last_seen_at = ? where id = ?",
			Timestamp.from(Instant.now().minusSeconds(10)), "nd_claims");
		for (int i = 0; i < 12; i++) {
			job("load-claims-" + i, TaskType.ASYNC_JOB);
		}

		assertThat(tasks.dispatchPending()).isEqualTo(4);
		// Sem heartbeat novo, o nó continua devendo as 4 primeiras entregas: a rodada seguinte não
		// pode ler "zero rodando" do heartbeat velho e abrir outras 4.
		assertThat(tasks.dispatchPending()).isZero();
		assertThat(jdbc.queryForObject("select count(*) from network_tasks where assigned_node_id = ?",
			Integer.class, "nd_claims")).isEqualTo(4);

		// Heartbeat chega depois das designações: informa 3 em execução (um slot livre) e passa a
		// representar os claims antigos; a próxima rodada só pode usar esse 1 slot.
		jdbc.update("update network_tasks set dispatched_at = ? where assigned_node_id = ?",
			Timestamp.from(Instant.now().minusSeconds(5)), "nd_claims");
		jdbc.update("update network_nodes set last_seen_at = ?, observed_running_tasks = 3 where id = ?",
			Timestamp.from(Instant.now()), "nd_claims");
		Thread.sleep(10);
		assertThat(tasks.dispatchPending()).isEqualTo(1);
		// Esse novo claim nasceu depois do heartbeat: sem outro heartbeat, ocupa o slot remanescente.
		assertThat(tasks.dispatchPending()).isZero();
		assertThat(jdbc.queryForObject("select count(*) from network_tasks where assigned_node_id = ?",
			Integer.class, "nd_claims")).isEqualTo(5);
	}

	@Test
	void bandaDeclaradaMaiorGanhaTarefaDeRede() {
		insertNode("nd_bw_lento", "NODE_WORKER", 20.0, 1024, 25600L, 51200L, 500, 0);
		insertNode("nd_bw_rapido", "NODE_WORKER", 20.0, 1024, 25600L, 51200L, 500, 0);
		jdbc.update("update network_nodes set declared_bandwidth_mbps = 100 where id = ?", "nd_bw_lento");
		jdbc.update("update network_nodes set declared_bandwidth_mbps = 1000 where id = ?", "nd_bw_rapido");

		NetworkTask task = job("load-bw", TaskType.ASYNC_JOB);
		assertThat(tasks.dispatchPending()).isEqualTo(1);
		assertThat(assignedNode(task.id())).isEqualTo("nd_bw_rapido");
	}

	@Test
	void discoMaisRapidoGanhaTarefaDeArmazenamento() {
		insertNode("nd_disk_lento", "NODE_STORAGE", 20.0, 1024, 25600L, 51200L, 500, 0);
		insertNode("nd_disk_rapido", "NODE_STORAGE", 20.0, 1024, 25600L, 51200L, 500, 0);
		jdbc.update("update network_nodes set observed_disk_latency_ms = 50, observed_disk_iops = 100 "
			+ "where id = ?", "nd_disk_lento");
		jdbc.update("update network_nodes set observed_disk_latency_ms = 2, observed_disk_iops = 1000 "
			+ "where id = ?", "nd_disk_rapido");

		NetworkTask task = job("load-disk-speed", TaskType.OBJECT_PUT);
		assertThat(tasks.dispatchPending()).isEqualTo(1);
		assertThat(assignedNode(task.id())).isEqualTo("nd_disk_rapido");
	}

	@Test
	void tarefaDeDiscoFicaNaFilaSeONoUnicoEstaComDiscoCheio() {
		insertNode("nd_unico_cheio", "NODE_STORAGE", 10.0, 1024, 0L, 51200L, 500, 0);

		NetworkTask task = job("load-only-full", TaskType.OBJECT_PUT);
		assertThat(tasks.dispatchPending()).isZero();
		assertThat(assignedNode(task.id())).isNull();
		assertThat(jdbc.queryForObject("select status from network_tasks where id = ?", String.class, task.id()))
			.isEqualTo("PENDING");
	}

	private NetworkTask job(String key, TaskType type) {
		return tasks.enqueue(new NetworkTaskService.EnqueueCommand(type, key, "{}", DataClass.PUBLIC, null));
	}

	private void insertNode(String id, String profiles, double cpuPercent, int memoryMb, Long diskFreeMb,
			Long diskTotalMb, Integer latencyMs, int failures) {
		Instant now = Instant.now();
		jdbc.update("insert into network_nodes (id, display_name, owner_user_id, status, profiles, "
			+ "declared_cpu_cores, declared_memory_mb, declared_disk_mb, declared_bandwidth_mbps, "
			+ "observed_cpu_percent, observed_memory_mb, observed_running_tasks, observed_disk_free_mb, "
			+ "observed_disk_total_mb, observed_latency_ms, consecutive_failures, created_at, last_seen_at) "
			+ "values (?, ?, ?, 'ACTIVE', ?, 4, 8192, 51200, 100, ?, ?, 0, ?, ?, ?, ?, ?, ?)",
			id, "no-" + id, "owner-" + id, profiles, cpuPercent, memoryMb, diskFreeMb, diskTotalMb, latencyMs,
			failures, Timestamp.from(now), Timestamp.from(now));
	}

	private String assignedNode(String taskId) {
		return jdbc.queryForObject("select assigned_node_id from network_tasks where id = ?", String.class, taskId);
	}
}
