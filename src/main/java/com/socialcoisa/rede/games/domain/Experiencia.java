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

	NA_MOSCA("na_mosca", 50_000, 1_000, 3_000L, 86_400_000L, 5, 0, 0),
	ECO("eco", 10_000, 600, 2_000L, 600_000L, 5, 2, 3),
	EMPILHA("empilha", 20_000, 800, 1_000L, 1_800_000L, 5, 1, 3),
	RITMO("ritmo", 10_000, 800, 3_000L, 60_000L, 5, 1, 3),
	ANZOL("anzol", 10_000, 800, 2_000L, 1_800_000L, 5, 1, 3),
	DESVIA("desvia", 10_000, 800, 2_000L, 120_000L, 5, 1, 3),
	PARES("pares", 5_000, 600, 1_000L, 600_000L, 5, 1, 3),
	GATOS("gatos", 10_000, 600, 3_000L, 300_000L, 5, 1, 3),
	LABIRINTO("labirinto", 10_000, 800, 2_000L, 120_000L, 5, 1, 3),
	CIRCUITO("circuito", 10_000, 800, 2_000L, 120_000L, 5, 1, 3),
	CESTA("cesta", 10_000, 800, 2_000L, 120_000L, 5, 1, 3),
	PULA("pula", 10_000, 800, 2_000L, 120_000L, 5, 1, 3),
	BALANCA("balanca", 10_000, 800, 2_000L, 120_000L, 5, 1, 3),
	TRACO("traco", 10_000, 800, 2_000L, 120_000L, 5, 1, 3),
	QUEBRA_CABECA("quebra_cabeca", 10_000, 800, 2_000L, 120_000L, 5, 1, 3);

	private final String id;
	private final int maxScore;
	private final int goal;
	private final long minDurationMs;
	private final long maxDurationMs;
	private final int rewardFais;
	private final int lossPerMistakeFais;
	private final int maxMistakes;

	Experiencia(String id, int maxScore, int goal, long minDurationMs, long maxDurationMs, int rewardFais,
			int lossPerMistakeFais, int maxMistakes) {
		this.id = id;
		this.maxScore = maxScore;
		this.goal = goal;
		this.minDurationMs = minDurationMs;
		this.maxDurationMs = maxDurationMs;
		this.rewardFais = rewardFais;
		this.lossPerMistakeFais = lossPerMistakeFais;
		this.maxMistakes = maxMistakes;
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

	/** Prêmio diário fixo em faíscas (5 = R$ 0,05 pela cotação inicial), bem abaixo dos jogos diários. */
	public int rewardFais() {
		return rewardFais;
	}

	/** Faíscas devolvidas ao cofre por erro; 0 nos jogos sem perda. */
	public int lossPerMistakeFais() {
		return lossPerMistakeFais;
	}

	public int maxMistakes() {
		return maxMistakes;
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
