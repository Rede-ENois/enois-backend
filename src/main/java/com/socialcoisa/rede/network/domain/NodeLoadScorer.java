package com.socialcoisa.rede.network.domain;

import java.util.Map;

/**
 * Nota de carga de um nó para uma tarefa, usada como desempate depois dos grupos de prioridade
 * (saúde, origem, região) do despacho.
 *
 * <p>Antes, só a folga de vagas (núcleos livres sobre declarados) diferenciava dois nós do mesmo
 * grupo; CPU e memória observadas só entravam como corte duro (85% e teto declarado) e disco,
 * latência e falhas recentes não pesavam na escolha. Agora cada dimensão medida vira uma folga
 * normalizada entre 0 e 1 e o peso de cada dimensão depende do tipo de tarefa: armazenamento
 * valoriza disco livre, mídia valoriza CPU/memória, borda valoriza disco e saúde, API/leitura
 * valoriza saúde e vagas, e a tarefa genérica distribui entre vagas, CPU e memória.</p>
 *
 * <p>Sem medida, a dimensão vale 1 (neutra): um runtime antigo que não reporta CPU, memória ou
 * disco não é penalizado por informação que nunca mandou. Com todas as medidas nulas, a nota é
 * estritamente crescente na folga de vagas — o comportamento anterior preservado.</p>
 */
public final class NodeLoadScorer {

	private NodeLoadScorer() {
	}

	private record Weights(double slots, double cpu, double memory, double disk, double health) {

		double apply(double slotsValue, double cpuValue, double memoryValue, double diskValue,
				double healthValue) {
			return slots * slotsValue + cpu * cpuValue + memory * memoryValue + disk * diskValue
				+ health * healthValue;
		}
	}

	private static final Weights STORAGE = new Weights(0.30, 0.05, 0.10, 0.40, 0.15);
	private static final Weights EDGE = new Weights(0.30, 0.10, 0.10, 0.30, 0.20);
	private static final Weights MEDIA = new Weights(0.30, 0.30, 0.20, 0.10, 0.10);
	private static final Weights API_READ = new Weights(0.35, 0.20, 0.15, 0.05, 0.25);
	private static final Weights GENERIC = new Weights(0.40, 0.25, 0.20, 0.05, 0.10);

	/**
	 * Nota entre 0 e 1: quanto maior, mais folga o nó tem para esta tarefa. {@code reserved} é o
	 * que a rodada corrente já designou ao nó mais os claims ainda não observados pelo último
	 * heartbeat — precisa entrar para a fila não empilhar no mesmo candidato antes do próximo
	 * contato.
	 */
	public static double score(NetworkTask task, NetworkNode node, Map<String, Integer> reserved) {
		Weights weights = weightsFor(task.taskType());
		return weights.apply(slots(node, reserved), cpuHeadroom(node), memoryHeadroom(node),
			diskHeadroom(node), healthHeadroom(node));
	}

	private static Weights weightsFor(TaskType type) {
		return switch (type) {
			case OBJECT_PUT, OBJECT_GET -> STORAGE;
			case EDGE_CACHE, EDGE_DELIVER -> EDGE;
			case MEDIA_TRANSCODE, MEDIA_THUMBNAIL -> MEDIA;
			case API_REQUEST, READ_QUERY -> API_READ;
			case ASYNC_JOB -> GENERIC;
		};
	}

	private static double slots(NetworkNode node, Map<String, Integer> reserved) {
		int limit = node.concurrencyLimit();
		int free = limit - node.runningTasks() - reserved.getOrDefault(node.id(), 0);
		return clamp((double) Math.max(0, free) / limit);
	}

	private static double cpuHeadroom(NetworkNode node) {
		Double cpu = node.observedCpuPercent();
		if (cpu == null) {
			return 1.0;
		}
		return clamp(1.0 - cpu / 100.0);
	}

	private static double memoryHeadroom(NetworkNode node) {
		int declared = node.declaredMemoryMb();
		Integer used = node.observedMemoryMb();
		if (declared <= 0 || used == null) {
			return 1.0;
		}
		return clamp(1.0 - (double) used / declared);
	}

	private static double diskHeadroom(NetworkNode node) {
		Long free = node.observedDiskFreeMb();
		Long total = node.observedDiskTotalMb();
		if (free == null || total == null || total <= 0) {
			return 1.0;
		}
		return clamp((double) free / total);
	}

	private static double healthHeadroom(NetworkNode node) {
		double failure = 1.0 - clamp((double) Math.max(0, node.consecutiveFailures())
			/ NetworkNode.FAILURE_STREAK_LIMIT);
		Integer latency = node.observedLatencyMs();
		double latencyHeadroom = latency == null ? 1.0
			: clamp(1.0 - (double) Math.max(0, latency) / NetworkNode.SLOW_LATENCY_MS);
		return (failure + latencyHeadroom) / 2.0;
	}

	private static double clamp(double value) {
		if (Double.isNaN(value)) {
			return 0.0;
		}
		return Math.max(0.0, Math.min(1.0, value));
	}
}
