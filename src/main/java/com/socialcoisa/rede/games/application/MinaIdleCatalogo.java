package com.socialcoisa.rede.games.application;

import java.util.Optional;

/**
 * Catálogo e curvas da Mina Infinita (jogo persistente 17). O servidor e o cliente (DS/frontend)
 * compartilham estes números; minério e cristais são recursos internos do jogo, não convertíveis em
 * Faíscas — só os marcos de profundidade emitem Faíscas pelo orçamento oficial.
 */
public final class MinaIdleCatalogo {

	public static final int SCHEMA = 1;
	public static final long MS_PER_HOUR = 3_600_000L;
	public static final long MAX_OFFLINE_MS = 8L * MS_PER_HOUR;
	public static final long MAX_MINERIO = 1_000_000_000L;
	public static final long MAX_CRISTAIS = 1_000_000L;
	public static final int MAX_CLIQUES = 25;
	public static final int MAX_PROFUNDIDADE = 50;
	public static final int INTERVALO_CHEFE = 5;
	public static final int MAX_RELIQUIAS = MAX_PROFUNDIDADE / INTERVALO_CHEFE;

	private MinaIdleCatalogo() {
	}

	public enum Melhoria {
		PICARETA("picareta", 1, 20, 15, 1.55, 0, 0),
		APRENDIZ("aprendiz", 0, 25, 30, 1.55, 180, 0),
		DUENDE("duende", 0, 15, 300, 1.65, 720, 5),
		FORJA("forja", 0, 10, 1, 1.0, 0, 0);

		final String id;
		final int inicial;
		final int maximo;
		final long custoBase;
		final double crescimento;
		final long producaoPorNivel;
		final int requisitoProfundidade;

		Melhoria(String id, int inicial, int maximo, long custoBase, double crescimento,
				long producaoPorNivel, int requisitoProfundidade) {
			this.id = id;
			this.inicial = inicial;
			this.maximo = maximo;
			this.custoBase = custoBase;
			this.crescimento = crescimento;
			this.producaoPorNivel = producaoPorNivel;
			this.requisitoProfundidade = requisitoProfundidade;
		}

		public String id() {
			return id;
		}

		boolean usaCristais() {
			return this == FORJA;
		}

		long custo(int nivel) {
			if (usaCristais()) {
				return nivel + 1L;
			}
			return Math.round(custoBase * Math.pow(crescimento, nivel - inicial));
		}

		long producao(int nivel) {
			return producaoPorNivel * nivel;
		}

		static Optional<Melhoria> porId(String id) {
			if (id == null) {
				return Optional.empty();
			}
			for (Melhoria melhoria : values()) {
				if (melhoria.id.equals(id.trim())) {
					return Optional.of(melhoria);
				}
			}
			return Optional.empty();
		}
	}

	public enum Marco {
		PROFUNDIDADE_5("profundidade_5", 5, 2_000L),
		PROFUNDIDADE_10("profundidade_10", 10, 3_000L),
		PROFUNDIDADE_20("profundidade_20", 20, 5_000L);

		final String id;
		final int profundidade;
		final long recompensaMf;

		Marco(String id, int profundidade, long recompensaMf) {
			this.id = id;
			this.profundidade = profundidade;
			this.recompensaMf = recompensaMf;
		}

		public String id() {
			return id;
		}

		static Optional<Marco> porId(String id) {
			if (id == null) {
				return Optional.empty();
			}
			for (Marco marco : values()) {
				if (marco.id.equals(id.trim())) {
					return Optional.of(marco);
				}
			}
			return Optional.empty();
		}
	}

	/** Custo em minério para abrir a profundidade seguinte (1..50). */
	static long custoProfundidade(int proxima) {
		return Math.round(20.0 * Math.pow(1.32, proxima - 1));
	}

	static long chefeMaxHp(int profundidade) {
		return 25L * profundidade;
	}

	static long cristaisChefe(int profundidade) {
		return 1L + profundidade / 10L;
	}

	static String reliquiaId(int profundidade) {
		return "reliquia_" + profundidade;
	}

	static boolean ehChefe(int profundidade) {
		return profundidade > 0 && profundidade % INTERVALO_CHEFE == 0;
	}

	/** Percentual de produção/poder: 100% + 25% por nível de forja + 5% por relíquia. */
	static int percentual(int forjaNivel, int reliquias) {
		return 100 + 25 * forjaNivel + 5 * reliquias;
	}

	static long poderPorClique(int picaretaNivel, int percentual) {
		return Math.max(1L, (picaretaNivel * (long) percentual) / 100L);
	}
}
