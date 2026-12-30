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
