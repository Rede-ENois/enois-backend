package com.socialcoisa.rede.network.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** Nota de carga usada pelo despacho para desempatar nós do mesmo grupo de prioridade. */
class NodeLoadScorerTests {

	private static final Instant NOW = Instant.parse("2026-12-30T12:00:00Z");

	@Test
	void semMedidasANotaEOTempoDeFolgaDeVagasComoAntes() {
		NetworkTask task = task(TaskType.ASYNC_JOB);
		NetworkNode idle = node("nd_idle", null, null, null, null, 0, null, 0);
		NetworkNode half = node("nd_half", null, null, null, null, 2, null, 0);

		assertThat(NodeLoadScorer.score(task, idle, Map.of())).isCloseTo(1.0, within(1e-9));
		// 2 de 4 núcleos livres => folga 0.5; o resto das dimensões é neutro (1).
		double expected = 0.35 * 0.5 + 0.65;
		assertThat(NodeLoadScorer.score(task, half, Map.of())).isCloseTo(expected, within(1e-9));
	}

	@Test
	void reservaDaRodadaDescontaVagasDoMesmoJeitoQueOTempoDeFolgaAnterior() {
		NetworkTask task = task(TaskType.ASYNC_JOB);
		NetworkNode node = node("nd_reserved", null, null, null, null, 0, null, 0);

		double semReserva = NodeLoadScorer.score(task, node, Map.of());
		double comDuas = NodeLoadScorer.score(task, node, Map.of("nd_reserved", 2));
		double esperado = 0.35 * 0.5 + 0.65;

		assertThat(semReserva).isCloseTo(1.0, within(1e-9));
		assertThat(comDuas).isCloseTo(esperado, within(1e-9));
	}

	@Test
	void cpuEMemoriaMaisOcupadasReduzemANotaSemPrecisarDoCorteDuro() {
		NetworkTask task = task(TaskType.ASYNC_JOB);
		NetworkNode folgado = node("nd_folgado", 20.0, 1024, 1024L, 51200L, 0, 500, 0);
		NetworkNode apertado = node("nd_apertado", 80.0, 7600, 5120L, 51200L, 0, 500, 0);

		assertThat(NodeLoadScorer.score(task, folgado, Map.of()))
			.isGreaterThan(NodeLoadScorer.score(task, apertado, Map.of()));
	}

	@Test
	void pesoDependeDoTipoDeTarefa() {
		NetworkNode muitoDiscoPoucaCpu = node("nd_disco", 80.0, 1024, 9000L, 10000L, 0, 500, 0);
		NetworkNode poucaDiscoMuitaCpu = node("nd_cpu", 10.0, 1024, 1000L, 10000L, 0, 500, 0);

		double asyncNoDisco = NodeLoadScorer.score(task(TaskType.ASYNC_JOB), muitoDiscoPoucaCpu, Map.of());
		double asyncNaCpu = NodeLoadScorer.score(task(TaskType.ASYNC_JOB), poucaDiscoMuitaCpu, Map.of());
		assertThat(asyncNaCpu).isGreaterThan(asyncNoDisco);

		double storageNoDisco = NodeLoadScorer.score(task(TaskType.OBJECT_PUT), muitoDiscoPoucaCpu, Map.of());
		double storageNaCpu = NodeLoadScorer.score(task(TaskType.OBJECT_PUT), poucaDiscoMuitaCpu, Map.of());
		assertThat(storageNoDisco).isGreaterThan(storageNaCpu);
	}

	@Test
	void falhasRecentesELatenciaAltaReduzemASaudeContinuamente() {
		NetworkTask task = task(TaskType.ASYNC_JOB);
		NetworkNode saudavel = node("nd_saudavel", 20.0, 1024, 5120L, 51200L, 0, 500, 0);
		NetworkNode quaseQuarentena = node("nd_quase", 20.0, 1024, 5120L, 51200L, 0, 20_000, 2);

		assertThat(NodeLoadScorer.score(task, saudavel, Map.of()))
			.isGreaterThan(NodeLoadScorer.score(task, quaseQuarentena, Map.of()));
	}

	@Test
	void bandaDeclaradaMaiorAumentaANotaEmTarefaDeRede() {
		NetworkNode lento = nodeWith("nd_lento", 20.0, 1024, 5120L, 51200L, 0, 500, 0, 100, null, null);
		NetworkNode rapido = nodeWith("nd_rapido", 20.0, 1024, 5120L, 51200L, 0, 500, 0, 1000, null, null);
		NodeLoadScorer.Context context = NodeLoadScorer.Context.of(List.of(lento, rapido));

		assertThat(NodeLoadScorer.score(task(TaskType.EDGE_DELIVER), rapido, Map.of(), context))
			.isGreaterThan(NodeLoadScorer.score(task(TaskType.EDGE_DELIVER), lento, Map.of(), context));
		assertThat(NodeLoadScorer.score(task(TaskType.EDGE_DELIVER), rapido, Map.of()))
			.isCloseTo(NodeLoadScorer.score(task(TaskType.EDGE_DELIVER), lento, Map.of()), within(1e-9));
	}

	@Test
	void discoMaisRapidoAumentaANotaEmTarefaDeArmazenamento() {
		NetworkNode rapido = nodeWith("nd_disco_rapido", 20.0, 1024, 5120L, 51200L, 0, 500, 0, 100, 2.0,
			1000.0);
		NetworkNode lento = nodeWith("nd_disco_lento", 20.0, 1024, 5120L, 51200L, 0, 500, 0, 100, 50.0, 100.0);
		NodeLoadScorer.Context context = NodeLoadScorer.Context.of(List.of(rapido, lento));

		assertThat(NodeLoadScorer.score(task(TaskType.OBJECT_PUT), rapido, Map.of(), context))
			.isGreaterThan(NodeLoadScorer.score(task(TaskType.OBJECT_PUT), lento, Map.of(), context));
	}

	@Test
	void discoCheioSoBarraTarefaQueGravaDisco() {
		NetworkNode semEspaco = node("nd_cheio", 10.0, 1024, 0L, 51200L, 0, 100, 0);
		assertThat(semEspaco.diskExhausted()).isTrue();
		assertThat(node("nd_sem_medida", 10.0, 1024, null, null, 0, null, 0).diskExhausted()).isFalse();
		assertThat(node("nd_com_espaco", 10.0, 1024, 1L, 51200L, 0, 100, 0).diskExhausted()).isFalse();

		for (TaskType type : TaskType.values()) {
			boolean grava = switch (type) {
				case EDGE_CACHE, EDGE_DELIVER, MEDIA_TRANSCODE, MEDIA_THUMBNAIL, OBJECT_PUT -> true;
				case ASYNC_JOB, READ_QUERY, API_REQUEST, OBJECT_GET -> false;
			};
			assertThat(type.needsDisk()).as(type.name()).isEqualTo(grava);
		}
	}

	private static NetworkTask task(TaskType type) {
		return new NetworkTask("tk_load", type, TaskStatus.PENDING, 0, "idem", "{}", DataClass.PUBLIC, null, null,
			NOW.plusSeconds(600), null, null, null, null, null, null, NOW, NOW, null);
	}

	private static NetworkNode node(String id, Double cpuPercent, Integer memoryMb, Long diskFreeMb,
			Long diskTotalMb, int runningTasks, Integer latencyMs, int failures) {
		return nodeWith(id, cpuPercent, memoryMb, diskFreeMb, diskTotalMb, runningTasks, latencyMs, failures, 100,
			null, null);
	}

	private static NetworkNode nodeWith(String id, Double cpuPercent, Integer memoryMb, Long diskFreeMb,
			Long diskTotalMb, int runningTasks, Integer latencyMs, int failures, int bandwidthMbps,
			Double diskLatencyMs, Double diskIops) {
		return new NetworkNode(id, id, "owner-" + id, NodeStatus.ACTIVE, Set.of(NodeProfile.NODE_WORKER), null, null,
			"0.1.0", NOW, 4, 8192, 51200, bandwidthMbps, cpuPercent, memoryMb, null, runningTasks, latencyMs,
			diskFreeMb, diskTotalMb, diskIops, diskLatencyMs, null, null, null, failures, null, null, BigDecimal.ZERO,
			List.of());
	}
}
