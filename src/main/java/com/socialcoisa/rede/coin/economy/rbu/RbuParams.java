package com.socialcoisa.rede.coin.economy.rbu;

/**
 * Os limites do cálculo DINÂMICO do valor diário do RBU (configuração, não história).
 *
 * <p>Mudar a fórmula é revisão de código; estes parâmetros só apertam/soltam a faixa em que o
 * valor pode andar. O ajuste MANUAL do admin continua por cima do dinâmico: enquanto uma revisão
 * manual estiver em vigor, o distribuidor usa o valor dela e não recalcula.</p>
 *
 * @param enabled recalcula o valor antes de planejar cada dia
 * @param minDailyMf piso do valor diário (o direito nunca vira zero nem negativo)
 * @param maxDailyMf teto do valor diário
 * @param runwayDays horizonte de cofre que o valor deve cobrir com a base de hoje
 * @param reservePct reserva operacional dos cofres (cofre + reserva do RBU) que NÃO entra no cálculo
 * @param maxChangePct maior mudança de um dia para o outro (suaviza; o valor não pula)
 */
public record RbuParams(boolean enabled, long minDailyMf, long maxDailyMf, int runwayDays, int reservePct,
		int maxChangePct) {

	public static final RbuParams DEFAULTS = new RbuParams(true, 1_000L, 100_000_000L, 365, 10, 50);

	public RbuParams {
		if (minDailyMf <= 0 || maxDailyMf < minDailyMf) {
			throw new IllegalArgumentException("Faixa do valor diário do RBU inválida: " + minDailyMf + ".." + maxDailyMf);
		}
		if (runwayDays < 1) {
			throw new IllegalArgumentException("Horizonte do RBU precisa ser de pelo menos um dia.");
		}
		if (reservePct < 0 || reservePct > 90) {
			throw new IllegalArgumentException("Reserva operacional do RBU fora da faixa 0..90%.");
		}
		if (maxChangePct < 1 || maxChangePct > 100) {
			throw new IllegalArgumentException("Variação máxima do valor diário fora da faixa 1..100%.");
		}
	}

	/** A chave de configuração do valor vigente (a que guarda o resultado do cálculo). */
	public static final String AUTO_KEY = "auto";

	/** O que nasce quando o cálculo dinâmico está desligado: o valor de referência de 3 faíscas. */
	public RbuPolicy initialValue(java.time.Instant from, long monthlyBudgetMf) {
		return RbuPolicy.initial(from, monthlyBudgetMf);
	}
}