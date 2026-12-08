package com.socialcoisa.rede.shared.observability;

/**
 * Quantil de uma régua de buckets do Prometheus, estimado no pod.
 *
 * <p>É a mesma conta do {@code histogram_quantile} do Prometheus: achado o bucket onde o quantil
 * cai, interpola linearmente entre a fronteira anterior e a do bucket. Feita aqui para o gate de
 * diagnóstico não precisar de servidor Prometheus.</p>
 *
 * <p>O valor é uma <b>estimativa</b> — tão boa quanto a resolução do histograma. Por isso a leitura
 * de longo prazo continua no Prometheus; aqui o número é o do pod, agora.</p>
 */
final class QuantilDoHistograma {

	private QuantilDoHistograma() {
	}

	/**
	 * @param total requisições observadas na série
	 * @param regua acumulado por fronteira, em segundos; a última fronteira é +Inf
	 * @param quantil 0.5, 0.95, 0.99...
	 * @return segundos; -1 quando não há observação
	 */
	static double de(long total, LatenciaPorRota.Regua regua, double quantil) {
		if (total <= 0 || regua == null || regua.limites().length == 0) {
			return -1;
		}
		double[] limites = regua.limites();
		long[] acumulados = regua.acumulados();
		long alvo = Math.max(1L, Math.round(quantil * total));
		long antes = 0;
		double fronteiraAnterior = 0;
		for (int i = 0; i < limites.length; i++) {
			double fronteira = limites[i];
			long acumulado = acumulados[i];
			if (acumulado >= alvo) {
				long noBucket = acumulado - antes;
				if (!Double.isFinite(fronteira) || noBucket <= 0) {
					// Último bucket (+Inf) ou série que salta: devolve o piso conhecido, nunca um
					// número acima do observado.
					return fronteiraAnterior;
				}
				long posicao = alvo - antes;
				return fronteiraAnterior + (fronteira - fronteiraAnterior) * ((posicao - 0.5) / noBucket);
			}
			antes = acumulado;
			fronteiraAnterior = fronteira;
		}
		return -1;
	}
}