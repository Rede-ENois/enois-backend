package com.socialcoisa.rede.games.domain;

import java.util.Optional;

/**
 * Catálogo fechado das brincadeiras de /experiencias.
 *
 * <p>Cada jogo declara no servidor a própria faixa de pontuação e a duração mínima/máxima de uma
 * partida. O cliente não escolhe nem o teto nem a meta: enviar um resultado fora da faixa é 400,
 * e a recompensa diária só sai quando a pontuação e o tempo são plausíveis.</p>
 */
public enum Experiencia {

	NA_MOSCA("na_mosca", 20_000, 1_000, 15_000L, 60_000L);

	private final String id;
	private final int maxScore;
	private final int goal;
	private final long minDurationMs;
	private final long maxDurationMs;

	Experiencia(String id, int maxScore, int goal, long minDurationMs, long maxDurationMs) {
		this.id = id;
		this.maxScore = maxScore;
		this.goal = goal;
		this.minDurationMs = minDurationMs;
		this.maxDurationMs = maxDurationMs;
	}

	public String id() {
		return id;
	}

	public int maxScore() {
		return maxScore;
	}

	public int goal() {
		return goal;
	}

	public long minDurationMs() {
		return minDurationMs;
	}

	public long maxDurationMs() {
		return maxDurationMs;
	}

	public static Optional<Experiencia> from(String id) {
		if (id == null) {
			return Optional.empty();
		}
		for (Experiencia experiencia : values()) {
			if (experiencia.id.equals(id.trim())) {
				return Optional.of(experiencia);
			}
		}
		return Optional.empty();
	}
}
