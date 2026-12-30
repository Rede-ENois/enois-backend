package com.socialcoisa.rede.network.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.socialcoisa.rede.network.application.port.out.NetworkNodeRepository;
import com.socialcoisa.rede.network.domain.DataClass;
import com.socialcoisa.rede.network.domain.NetworkTask;
import com.socialcoisa.rede.network.domain.TaskType;

/**
 * Duas instâncias do Control Plane não podem enxergar o mesmo nó como vazio e reservar a mesma
 * vaga: o despacho trava as linhas dos candidatos até o commit.
 */
@SpringBootTest
class NetworkSchedulerConcurrencyTests {

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private NetworkTaskService tasks;

	@Autowired
	private NetworkNodeRepository nodes;

	@Autowired
	private PlatformTransactionManager transactions;

	@BeforeEach
	void setUp() {
		jdbc.update("delete from network_tasks");
		jdbc.update("delete from network_state");
		jdbc.update("delete from network_node_keys");
		jdbc.update("delete from network_provision_tokens");
		jdbc.update("delete from network_nodes");
	}

	@Test
	void despachoEsperaATravaDoNoAteOCommitDaOutraRodada() throws Exception {
		insertNode("nd_lock");
		for (int i = 0; i < 4; i++) {
			enqueue("lock-" + i);
		}
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<?> holder = pool.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
				nodes.findCandidatesForUpdate(Instant.now().minusSeconds(180), 200);
				locked.countDown();
				try {
					release.await(10, TimeUnit.SECONDS);
				}
				catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
				}
			}));
			assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();

			Future<Integer> dispatcher = pool.submit(() -> tasks.dispatchPending());
			Thread.sleep(150);
			assertThat(dispatcher.isDone())
				.as("a segunda rodada tem de esperar a linha do nó ser liberada, não ler vaga antiga")
				.isFalse();

			release.countDown();
			assertThat(dispatcher.get(5, TimeUnit.SECONDS)).isEqualTo(4);
			assertThat(holder.get(5, TimeUnit.SECONDS)).isNull();
		}
		finally {
			release.countDown();
			pool.shutdownNow();
		}
		assertThat(assignedCount("nd_lock")).isEqualTo(4);
	}

	@Test
	void duasRodadasConcorrentesNaoDesignamAlemDaCapacidade() throws Exception {
		insertNode("nd_concurrent");
		for (int i = 0; i < 12; i++) {
			enqueue("concurrent-" + i);
		}
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			CountDownLatch start = new CountDownLatch(1);
			Future<Integer> first = pool.submit(() -> {
				start.await(5, TimeUnit.SECONDS);
				return tasks.dispatchPending();
			});
			Future<Integer> second = pool.submit(() -> {
				start.await(5, TimeUnit.SECONDS);
				return tasks.dispatchPending();
			});
			start.countDown();
			int total = first.get(10, TimeUnit.SECONDS) + second.get(10, TimeUnit.SECONDS);
			assertThat(total).isEqualTo(4);
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(assignedCount("nd_concurrent")).isEqualTo(4);
		assertThat(jdbc.queryForObject("select count(*) from network_tasks where status = 'PENDING'",
			Integer.class)).isEqualTo(8);
	}

	private void enqueue(String key) {
		tasks.enqueue(new NetworkTaskService.EnqueueCommand(TaskType.ASYNC_JOB, key, "{}", DataClass.PUBLIC, null));
	}

	private int assignedCount(String nodeId) {
		return jdbc.queryForObject("select count(*) from network_tasks where assigned_node_id = ?", Integer.class,
			nodeId);
	}

	private void insertNode(String id) {
		Instant now = Instant.now();
		jdbc.update("insert into network_nodes (id, display_name, owner_user_id, status, profiles, "
			+ "declared_cpu_cores, declared_memory_mb, declared_disk_mb, declared_bandwidth_mbps, "
			+ "observed_cpu_percent, observed_memory_mb, observed_running_tasks, "
			+ "created_at, last_seen_at) values (?, ?, ?, 'ACTIVE', 'NODE_WORKER', 4, 8192, 51200, 100, "
			+ "20.0, 1024, 0, ?, ?)", id, "no-" + id, "owner-" + id, Timestamp.from(now), Timestamp.from(now));
	}
}
